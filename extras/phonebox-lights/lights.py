#!/usr/bin/env python3
"""Control Govee and TP-Link (Kasa/Tapo) lights from PhoneBox shortcut keys.

Usage:
  lights.py discover                      find your lights and print config entries
  lights.py <target> on|off|toggle
  lights.py <target> brightness <1-100>
  lights.py <target> color <#rrggbb>
  lights.py <target> temp <kelvin>
  lights.py <target> status
  lights.py scene <name>
  lights.py sync                          push every light's on/off state to PhoneBox
  lights.py find-ip <MAC> [<MAC> ...]     find the IP address of lights by MAC address

<target> is a light name, a group name from the config, or "all".

Config: ~/.config/phonebox-lights/config.json (see config.example.json).
Secrets can also come from the environment: GOVEE_API_KEY, KASA_USERNAME, KASA_PASSWORD.
Only Python's standard library is needed for Govee; TP-Link needs `pip install python-kasa`.
"""

from __future__ import annotations

import asyncio
import json
import os
import socket
import stat
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

CONFIG_PATH = Path(os.environ.get("PHONEBOX_LIGHTS_CONFIG", "~/.config/phonebox-lights/config.json")).expanduser()
CACHE_DIR = Path("~/Library/Caches/phonebox-lights").expanduser() if sys.platform == "darwin" else Path("~/.cache/phonebox-lights").expanduser()

GOVEE_BASE = "https://openapi.api.govee.com/router/api/v1"
GOVEE_LAN_CMD_PORT = 4003
GOVEE_LAN_REPLY_PORT = 4002
GOVEE_LAN_SCAN = ("239.255.255.250", 4001)

PHONEBOX_PUSH = "http://127.0.0.1:8765/api/push/"

SLIDER_SETTLE_SECONDS = 0.4  # wait this long for a newer slider value before sending


class LightsError(Exception):
    pass


# ---------------------------------------------------------------- config


def load_config() -> dict:
    if not CONFIG_PATH.exists():
        raise LightsError(f"No config at {CONFIG_PATH}. Copy config.example.json there and fill it in.")
    mode = CONFIG_PATH.stat().st_mode
    if mode & (stat.S_IRWXG | stat.S_IRWXO):
        print(f"warning: {CONFIG_PATH} is readable by other users; run: chmod 600 {CONFIG_PATH}", file=sys.stderr)
    cfg = json.loads(CONFIG_PATH.read_text())
    cfg.setdefault("lights", {})
    cfg.setdefault("groups", {})
    cfg.setdefault("scenes", {})
    return cfg


def slug(name: str) -> str:
    import re

    return re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-") or "light"


def secret(cfg: dict, key: str, env: str) -> str | None:
    return os.environ.get(env) or cfg.get(key) or None


def resolve_targets(cfg: dict, target: str) -> list[str]:
    lights = cfg["lights"]
    if target == "all":
        return list(lights)
    if target in cfg["groups"]:
        names = cfg["groups"][target]
    else:
        names = [target]
    unknown = [n for n in names if n not in lights]
    if unknown:
        raise LightsError(f"Unknown light or group: {', '.join(unknown)}. Known lights: {', '.join(lights) or 'none'}")
    return names


# ---------------------------------------------------------------- helpers


def parse_color(value: str) -> tuple[int, int, int]:
    v = value.strip().lstrip("#")
    if len(v) != 6:
        raise LightsError(f"Colour must look like #ff8800, got {value!r}")
    try:
        return int(v[0:2], 16), int(v[2:4], 16), int(v[4:6], 16)
    except ValueError:
        raise LightsError(f"Colour must look like #ff8800, got {value!r}") from None


def rgb_to_hsv(r: int, g: int, b: int) -> tuple[int, int, int]:
    import colorsys

    h, s, v = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
    return round(h * 360) % 360, round(s * 100), max(1, round(v * 100))


def clamp_int(value: str, lo: int, hi: int, what: str) -> int:
    try:
        n = round(float(value))
    except ValueError:
        raise LightsError(f"{what} must be a number, got {value!r}") from None
    return max(lo, min(hi, n))


def settle(name: str, action: str, value: str) -> bool:
    """Debounce slider input: return False if a newer value for this light arrived meanwhile."""
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    marker = CACHE_DIR / f"{name}.{action}"
    token = f"{time.time_ns()} {value}"
    marker.write_text(token)
    time.sleep(SLIDER_SETTLE_SECONDS)
    try:
        return marker.read_text() == token
    except FileNotFoundError:
        return True


def push_value(cfg: dict, key: str, is_on: bool) -> None:
    if not cfg.get("push_to_phonebox", True):
        return
    req = urllib.request.Request(PHONEBOX_PUSH + key, data=(b"on" if is_on else b"off"), method="POST")
    try:
        urllib.request.urlopen(req, timeout=2).close()
    except (urllib.error.URLError, OSError):
        pass  # PhoneBox not running: the light still changed, so stay quiet


def record_states(cfg: dict, changed: dict[str, bool | None]) -> None:
    """Remember each light's last known state and push it, plus every group's (on while any member is on)."""
    known = {k: v for k, v in changed.items() if v is not None}
    if not known:
        return
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    path = CACHE_DIR / "states.json"
    try:
        states = json.loads(path.read_text())
    except (OSError, ValueError):
        states = {}
    states.update(known)
    tmp = path.with_suffix(f".{os.getpid()}.tmp")
    tmp.write_text(json.dumps(states))
    os.replace(tmp, path)
    for name, on in known.items():
        push_value(cfg, f"light-{name}", on)
    groups = dict(cfg["groups"], all=list(cfg["lights"]))
    for group, members in groups.items():
        if any(m in known for m in members):
            push_value(cfg, f"light-{group}", any(states.get(m) for m in members))


# ---------------------------------------------------------------- Govee cloud


class GoveeCloud:
    def __init__(self, api_key: str | None):
        if not api_key:
            raise LightsError("Govee API key missing: set govee_api_key in the config or GOVEE_API_KEY.")
        self.api_key = api_key

    def _call(self, method: str, path: str, body: dict | None = None) -> dict:
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(
            GOVEE_BASE + path,
            data=data,
            method=method,
            headers={"Govee-API-Key": self.api_key, "Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                result = json.loads(resp.read() or b"{}")
        except urllib.error.HTTPError as e:
            if e.code == 429:
                raise LightsError("Govee rate limit reached; wait a minute (or use LAN control for this light).") from None
            if e.code in (401, 403):
                raise LightsError("Govee rejected the API key; check govee_api_key.") from None
            raise LightsError(f"Govee API error {e.code}: {e.read()[:200]!r}") from None
        except urllib.error.URLError as e:
            raise LightsError(f"Could not reach Govee: {e.reason}") from None
        code = result.get("code", 200)
        if code != 200:
            raise LightsError(f"Govee error {code}: {result.get('message') or result.get('msg')}")
        return result

    def devices(self) -> list[dict]:
        return self._call("GET", "/user/devices").get("data", [])

    def control(self, light: dict, ctype: str, instance: str, value) -> None:
        self._call(
            "POST",
            "/device/control",
            {
                "requestId": str(uuid.uuid4()),
                "payload": {
                    "sku": light["sku"],
                    "device": light["device"],
                    "capability": {"type": ctype, "instance": instance, "value": value},
                },
            },
        )

    def is_on(self, light: dict) -> bool | None:
        result = self._call(
            "POST",
            "/device/state",
            {"requestId": str(uuid.uuid4()), "payload": {"sku": light["sku"], "device": light["device"]}},
        )
        for cap in result.get("payload", {}).get("capabilities", []):
            if cap.get("instance") == "powerSwitch":
                return cap.get("state", {}).get("value") == 1
        return None


def govee_cloud_action(api: GoveeCloud, light: dict, action: str, arg: str | None) -> bool | None:
    if action in ("on", "off"):
        api.control(light, "devices.capabilities.on_off", "powerSwitch", 1 if action == "on" else 0)
        return action == "on"
    if action == "toggle":
        on = api.is_on(light)
        api.control(light, "devices.capabilities.on_off", "powerSwitch", 0 if on else 1)
        return not on
    if action == "brightness":
        api.control(light, "devices.capabilities.range", "brightness", clamp_int(arg, 1, 100, "Brightness"))
        return True
    if action == "color":
        r, g, b = parse_color(arg)
        api.control(light, "devices.capabilities.color_setting", "colorRgb", (r << 16) + (g << 8) + b)
        return True
    if action == "temp":
        api.control(light, "devices.capabilities.color_setting", "colorTemperatureK", clamp_int(arg, 2000, 9000, "Temperature"))
        return True
    if action == "status":
        return api.is_on(light)
    raise LightsError(f"Unknown action {action!r}")


# ---------------------------------------------------------------- Govee LAN


def govee_lan_send(ip: str, cmd: str, data: dict) -> None:
    msg = json.dumps({"msg": {"cmd": cmd, "data": data}}).encode()
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.sendto(msg, (ip, GOVEE_LAN_CMD_PORT))


def govee_lan_status(ip: str, timeout: float = 2.0) -> dict | None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("", GOVEE_LAN_REPLY_PORT))
        s.settimeout(timeout)
        s.sendto(json.dumps({"msg": {"cmd": "devStatus", "data": {}}}).encode(), (ip, GOVEE_LAN_CMD_PORT))
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                payload, (sender, _) = s.recvfrom(4096)
            except socket.timeout:
                return None
            if sender != ip:
                continue
            msg = json.loads(payload).get("msg", {})
            if msg.get("cmd") == "devStatus":
                return msg.get("data", {})
    return None


def govee_lan_action(light: dict, action: str, arg: str | None) -> bool | None:
    ip = light["lan_ip"]
    if action in ("on", "off"):
        govee_lan_send(ip, "turn", {"value": 1 if action == "on" else 0})
        return action == "on"
    if action == "toggle":
        state = govee_lan_status(ip)
        if state is None:
            raise LightsError(f"No answer from Govee light at {ip}; is LAN Control on?")
        new = 0 if state.get("onOff") == 1 else 1
        govee_lan_send(ip, "turn", {"value": new})
        return new == 1
    if action == "brightness":
        govee_lan_send(ip, "brightness", {"value": clamp_int(arg, 1, 100, "Brightness")})
        return True
    if action == "color":
        r, g, b = parse_color(arg)
        govee_lan_send(ip, "colorwc", {"color": {"r": r, "g": g, "b": b}, "colorTemInKelvin": 0})
        return True
    if action == "temp":
        govee_lan_send(ip, "colorwc", {"color": {"r": 0, "g": 0, "b": 0}, "colorTemInKelvin": clamp_int(arg, 2000, 9000, "Temperature")})
        return True
    if action == "status":
        state = govee_lan_status(ip)
        return None if state is None else state.get("onOff") == 1
    raise LightsError(f"Unknown action {action!r}")


def govee_lan_scan(timeout: float = 3.0) -> list[dict]:
    found = []
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        s.bind(("", GOVEE_LAN_REPLY_PORT))
        s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
        s.settimeout(0.5)
        s.sendto(json.dumps({"msg": {"cmd": "scan", "data": {"account_topic": "reserve"}}}).encode(), GOVEE_LAN_SCAN)
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            try:
                payload, _ = s.recvfrom(4096)
            except socket.timeout:
                continue
            data = json.loads(payload).get("msg", {}).get("data", {})
            if data.get("ip"):
                found.append(data)
    return found


# ---------------------------------------------------------------- TP-Link


def _kasa():
    try:
        import kasa  # noqa: F401
    except ImportError:
        raise LightsError("TP-Link lights need python-kasa: pip install python-kasa") from None
    return kasa


async def tplink_action(cfg: dict, light: dict, action: str, arg: str | None) -> bool | None:
    kasa = _kasa()
    dev = await kasa.Discover.discover_single(
        light["host"],
        username=secret(cfg, "tplink_username", "KASA_USERNAME"),
        password=secret(cfg, "tplink_password", "KASA_PASSWORD"),
    )
    if dev is None:
        raise LightsError(f"No TP-Link device answered at {light['host']}")
    try:
        await dev.update()
        if action == "on":
            await dev.turn_on()
            return True
        if action == "off":
            await dev.turn_off()
            return False
        if action == "toggle":
            if dev.is_on:
                await dev.turn_off()
                return False
            await dev.turn_on()
            return True
        if action == "status":
            return dev.is_on
        if kasa.Module.Light not in dev.modules:
            raise LightsError(f"{light['host']} is not a dimmable light")
        lightmod = dev.modules[kasa.Module.Light]
        if action == "brightness":
            await lightmod.set_brightness(clamp_int(arg, 1, 100, "Brightness"))
            return True
        if action == "color":
            if not lightmod.has_feature("hsv"):
                raise LightsError(f"{light['host']} does not support colours")
            await lightmod.set_hsv(*rgb_to_hsv(*parse_color(arg)))
            return True
        if action == "temp":
            if not lightmod.has_feature("color_temp"):
                raise LightsError(f"{light['host']} does not support colour temperature")
            await lightmod.set_color_temp(clamp_int(arg, 2500, 9000, "Temperature"))
            return True
        raise LightsError(f"Unknown action {action!r}")
    finally:
        await dev.disconnect()


def lan_broadcast(cfg: dict) -> str:
    """The broadcast address of the home network the Mac is on.

    macOS often refuses the generic 255.255.255.255 ("Can't assign requested address"),
    so use a real interface's own broadcast address instead. A VPN can own the default
    route, so look at every interface and prefer Wi-Fi/Ethernet (en*) on a private network.
    """
    if cfg.get("broadcast"):
        return cfg["broadcast"]
    if sys.platform == "darwin":
        import subprocess

        try:
            out = subprocess.run(["ifconfig"], capture_output=True, text=True, timeout=5).stdout
        except (OSError, subprocess.SubprocessError):
            out = ""
        default_iface = ""
        try:
            route = subprocess.run(["route", "-n", "get", "default"], capture_output=True, text=True, timeout=5).stdout
            default_iface = next((l.split(":", 1)[1].strip() for l in route.splitlines() if l.strip().startswith("interface:")), "")
        except (OSError, subprocess.SubprocessError):
            pass
        candidates = parse_broadcasts(out)
        candidates.sort(key=lambda c: (c[0] != default_iface, not c[0].startswith("en"), not is_private(c[1])))
        if candidates:
            return candidates[0][2]
    return "255.255.255.255"


def parse_broadcasts(ifconfig_output: str) -> list[tuple[str, str, str]]:
    """(interface, address, broadcast) for every IPv4 address that has a broadcast address."""
    found, iface = [], ""
    for line in ifconfig_output.splitlines():
        if line and not line[0].isspace():
            iface = line.split(":", 1)[0]
            continue
        parts = line.split()
        if len(parts) >= 2 and parts[0] == "inet" and "broadcast" in parts and not parts[1].startswith("127."):
            found.append((iface, parts[1], parts[parts.index("broadcast") + 1]))
    return found


def is_private(ip: str) -> bool:
    import ipaddress

    try:
        return ipaddress.ip_address(ip).is_private
    except ValueError:
        return False


async def tplink_discover(cfg: dict) -> list[dict]:
    kasa = _kasa()
    target = lan_broadcast(cfg)
    print(f"TP-Link: searching {target}", file=sys.stderr)
    devices = await kasa.Discover.discover(
        target=target,
        username=secret(cfg, "tplink_username", "KASA_USERNAME"),
        password=secret(cfg, "tplink_password", "KASA_PASSWORD"),
    )
    out = []
    for host, dev in devices.items():
        try:
            await dev.update()
            out.append({"host": host, "alias": dev.alias, "model": dev.model})
        except Exception as e:  # one bad device shouldn't hide the rest
            out.append({"host": host, "error": str(e)})
        finally:
            await dev.disconnect()
    return out


def norm_mac(mac: str) -> str:
    parts = mac.replace("-", ":").lower().split(":")
    return ":".join(p.zfill(2) for p in parts)


def parse_arp(arp_output: str) -> dict[str, str]:
    """MAC -> IP from `arp -an` lines like '? (192.168.0.12) at a:b:c:d:e:f on en0 ...'."""
    table = {}
    for line in arp_output.splitlines():
        parts = line.split()
        if len(parts) >= 4 and parts[1].startswith("(") and parts[2] == "at" and ":" in parts[3]:
            table[norm_mac(parts[3])] = parts[1].strip("()")
    return table


async def find_ips(cfg: dict, macs: list[str]) -> int:
    import ipaddress
    import subprocess

    bcast = lan_broadcast(cfg)
    if bcast == "255.255.255.255":
        raise LightsError('Could not work out your network; add "broadcast": "192.168.0.255" to the config.')
    net = ipaddress.ip_network(bcast.rsplit(".", 1)[0] + ".0/24")
    print(f"Pinging {net} so the Mac learns every device's MAC address (about 10 seconds)...", file=sys.stderr)
    wait = ["-t", "1"] if sys.platform == "darwin" else ["-W", "1"]
    sem = asyncio.Semaphore(64)

    async def ping(ip):
        async with sem:
            proc = await asyncio.create_subprocess_exec(
                "ping", "-c", "1", *wait, str(ip), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
            )
            await proc.wait()

    await asyncio.gather(*(ping(ip) for ip in net.hosts()))
    out = subprocess.run(["arp", "-an"], capture_output=True, text=True).stdout
    table = parse_arp(out)
    missing = 0
    for mac in macs:
        ip = table.get(norm_mac(mac))
        print(f"{mac}  ->  {ip or 'not found'}")
        missing += ip is None
    if missing:
        print("Not found: the light may be off, or on another network. Check that it is powered and online in its app.", file=sys.stderr)
    return 0


# ---------------------------------------------------------------- dispatch


async def run_one(cfg: dict, name: str, action: str, arg: str | None) -> bool | None:
    light = cfg["lights"][name]
    brand = light.get("brand")
    if brand == "govee":
        if light.get("lan_ip"):
            return await asyncio.to_thread(govee_lan_action, light, action, arg)
        api = GoveeCloud(secret(cfg, "govee_api_key", "GOVEE_API_KEY"))
        return await asyncio.to_thread(govee_cloud_action, api, light, action, arg)
    if brand == "tplink":
        return await tplink_action(cfg, light, action, arg)
    raise LightsError(f"Light {name!r} has unknown brand {brand!r} (use govee or tplink)")


async def run_many(cfg: dict, names: list[str], action: str, arg: str | None) -> int:
    results = await asyncio.gather(*(run_one(cfg, n, action, arg) for n in names), return_exceptions=True)
    failed, changed = 0, {}
    for name, res in zip(names, results):
        if isinstance(res, BaseException):
            failed += 1
            print(f"{name}: {res}", file=sys.stderr)
        else:
            changed[name] = res
            if action == "status":
                print(f"{name}: {'on' if res else 'off' if res is not None else 'unknown'}")
    record_states(cfg, changed)
    return 1 if failed else 0


async def run_scene(cfg: dict, scene: str) -> int:
    steps = cfg["scenes"].get(scene)
    if steps is None:
        raise LightsError(f"Unknown scene {scene!r}. Known scenes: {', '.join(cfg['scenes']) or 'none'}")
    rc = 0
    # Each step: {"target": "desk", "action": "brightness", "value": 30}. Steps for different lights run together.
    by_light: dict[str, list[tuple[str, str | None]]] = {}
    for step in steps:
        for name in resolve_targets(cfg, step["target"]):
            value = step.get("value")
            by_light.setdefault(name, []).append((step["action"], None if value is None else str(value)))

    async def apply(name: str, actions):
        result = None
        for action, value in actions:
            result = await run_one(cfg, name, action, value)
        return result

    names = list(by_light)
    results = await asyncio.gather(*(apply(n, by_light[n]) for n in names), return_exceptions=True)
    changed = {}
    for name, res in zip(names, results):
        if isinstance(res, BaseException):
            rc = 1
            print(f"{name}: {res}", file=sys.stderr)
        else:
            changed[name] = res
    record_states(cfg, changed)
    return rc


async def discover(cfg: dict) -> int:
    suggestions: dict[str, dict] = {}
    key = secret(cfg, "govee_api_key", "GOVEE_API_KEY")
    if key:
        try:
            for d in GoveeCloud(key).devices():
                if str(d.get("type", "")).endswith("light"):
                    suggestions[slug(d.get("deviceName") or d["device"])] = {
                        "brand": "govee",
                        "sku": d["sku"],
                        "device": d["device"],
                    }
        except LightsError as e:
            print(f"Govee cloud: {e}", file=sys.stderr)
    else:
        print("Govee cloud: skipped (no API key)", file=sys.stderr)
    try:
        lan = await asyncio.to_thread(govee_lan_scan)
        for d in lan:
            match = next((v for v in suggestions.values() if v.get("device") == d.get("device")), None)
            if match is not None:
                match["lan_ip"] = d["ip"]
            else:
                suggestions[f"govee-{d.get('sku', 'light').lower()}-{d['ip'].split('.')[-1]}"] = {
                    "brand": "govee",
                    "sku": d.get("sku"),
                    "device": d.get("device"),
                    "lan_ip": d["ip"],
                }
    except OSError as e:
        print(f"Govee LAN scan: {e}", file=sys.stderr)
    try:
        found = await tplink_discover(cfg)
        if not found:
            print("TP-Link: no devices answered. On macOS, allow Terminal under System Settings > Privacy & Security > Local Network.", file=sys.stderr)
        for d in found:
            if "error" in d:
                print(f"TP-Link {d['host']}: {d['error']}", file=sys.stderr)
                continue
            suggestions[slug(d["alias"])] = {"brand": "tplink", "host": d["host"], "model": d["model"]}
    except LightsError as e:
        print(f"TP-Link: {e}", file=sys.stderr)
    print(json.dumps({"lights": suggestions}, indent=2))
    print("\nCopy the lights you want into the \"lights\" section of your config and rename them as you like.", file=sys.stderr)
    return 0


def main(argv: list[str]) -> int:
    if not argv or argv[0] in ("-h", "--help", "help"):
        print(__doc__)
        return 0
    try:
        cfg = load_config()
        if argv[0] == "discover":
            return asyncio.run(discover(cfg))
        if argv[0] == "find-ip":
            if len(argv) < 2:
                raise LightsError("Usage: lights.py find-ip <MAC> [<MAC> ...]")
            return asyncio.run(find_ips(cfg, argv[1:]))
        if argv[0] == "sync":
            return asyncio.run(run_many(cfg, list(cfg["lights"]), "status", None))
        if argv[0] == "scene":
            if len(argv) != 2:
                raise LightsError("Usage: lights.py scene <name>")
            return asyncio.run(run_scene(cfg, argv[1]))
        if len(argv) < 2:
            raise LightsError("Usage: lights.py <target> <action> [value]")
        target, action, arg = argv[0], argv[1], (argv[2] if len(argv) > 2 else None)
        if action not in ("on", "off", "toggle", "brightness", "color", "temp", "status"):
            raise LightsError(f"Unknown action {action!r}")
        if action in ("brightness", "color", "temp") and arg is None:
            raise LightsError(f"{action} needs a value")
        if action == "color":
            parse_color(arg)  # fail fast on a bad value
        elif action in ("brightness", "temp"):
            clamp_int(arg, 0, 10**6, action.capitalize())
        names = resolve_targets(cfg, target)
        if action in ("brightness", "color", "temp") and not settle(target, action, arg):
            return 0  # a newer slider value is on its way
        return asyncio.run(run_many(cfg, names, action, arg))
    except LightsError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
