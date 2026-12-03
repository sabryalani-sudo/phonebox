#!/usr/bin/env python3
"""Add a "Lights" page with light keys to PhoneBox's settings.

Reads your lights config (~/.config/phonebox-lights/config.json) and adds to PhoneBox's
config.json (~/Library/Application Support/PhoneBox/config.json):
  - an on/off key per room group and per light that is in no room group, lit while on
  - a key per scene
  - an "All lights" on/off key
  - a "Lights" page with a shortcut grid holding those keys

It saves a backup first, and running it again replaces only what it added before
(keys whose id starts with "lights-" and the page "lights").

Usage: python3 add-phonebox-keys.py [--dry-run]
"""

from __future__ import annotations

import json
import shutil
import sys
import time
from pathlib import Path

HOME = Path.home()
PHONEBOX_CONFIG = HOME / "Library/Application Support/PhoneBox/config.json"
LIGHTS_CONFIG = HOME / ".config/phonebox-lights/config.json"
PYTHON = HOME / ".local/phonebox-lights-venv/bin/python"
SCRIPT = HOME / "Documents/phonebox-lights/lights.py"

# groups that overlap the rooms or only exist for convenience: no key of their own
SKIP_GROUPS = {"lounge", "tplink"}

ICONS = {
    "bedroom": "\U0001f6cf️",
    "office": "\U0001f4bb",
    "kitchen": "\U0001f373",
    "dining-room": "\U0001f37d️",
    "living-room": "\U0001f6cb️",
    "floor-lamps": "\U0001fa94",
    "desk-lamp": "\U0001f4a1",
    "reading-area": "\U0001f4d6",
    "side-light": "✨",
    "movie": "\U0001f3ac",
    "work": "\U0001f4bc",
    "dinner": "\U0001f56f️",
    "relax": "\U0001f9d8",
    "bedtime": "\U0001f319",
    "all": "\U0001f3e0",
}
LIGHT_COLOR = "#f59e0b"
SCENE_COLOR = "#6366f1"
ALL_COLOR = "#ef4444"


def label(name: str) -> str:
    return name.replace("-", " ").title()


def toggle_key(target: str) -> dict:
    return {
        "id": f"lights-{target}",
        "label": "All lights" if target == "all" else label(target),
        "icon": ICONS.get(target, "\U0001f4a1"),
        "color": ALL_COLOR if target == "all" else LIGHT_COLOR,
        "cmd": str(PYTHON),
        "args": f'"{SCRIPT}" {target} on',
        "toggle": True,
        "stateKey": f"light-{target}",
        "offCmd": str(PYTHON),
        "offArgs": f'"{SCRIPT}" {target} off',
    }


def scene_key(scene: str) -> dict:
    return {
        "id": f"lights-scene-{scene}",
        "label": label(scene),
        "icon": ICONS.get(scene, "\U0001f3a8"),
        "color": SCENE_COLOR,
        "cmd": str(PYTHON),
        "args": f'"{SCRIPT}" scene {scene}',
    }


def build(lights_cfg: dict) -> tuple[list[dict], dict]:
    groups = {g: m for g, m in lights_cfg.get("groups", {}).items() if g not in SKIP_GROUPS}
    grouped = {m for members in groups.values() for m in members}
    targets = list(groups) + [n for n in lights_cfg.get("lights", {}) if n not in grouped]
    keys = [toggle_key(t) for t in targets]
    keys += [scene_key(s) for s in lights_cfg.get("scenes", {})]
    keys.append(toggle_key("all"))
    columns = 5 if len(keys) > 12 else 4
    page = {
        "id": "lights",
        "title": "Lights",
        "icon": "\U0001f4a1",
        "enabled": True,
        "widgets": [
            {
                "id": "lights-grid",
                "type": "shortcuts",
                "x": 0,
                "y": 0,
                "w": 12,
                "h": 6,
                "options": {"columns": columns, "ids": [k["id"] for k in keys]},
            }
        ],
    }
    return keys, page


def main(argv: list[str]) -> int:
    dry = "--dry-run" in argv
    for path, what in ((LIGHTS_CONFIG, "lights config"), (PHONEBOX_CONFIG, "PhoneBox config"), (SCRIPT, "lights.py"), (PYTHON, "Python environment")):
        if not path.exists():
            print(f"error: {what} not found at {path}", file=sys.stderr)
            return 2
    lights_cfg = json.loads(LIGHTS_CONFIG.read_text())
    pb = json.loads(PHONEBOX_CONFIG.read_text())
    keys, page = build(lights_cfg)

    pb["shortcuts"] = [s for s in pb.get("shortcuts") or [] if not str(s.get("id", "")).startswith("lights-")] + keys
    pages = [p for p in pb.get("pages") or [] if p.get("id") != "lights"]
    pb["pages"] = pages + [page]

    if dry:
        print(json.dumps({"shortcuts": keys, "page": page}, indent=2, ensure_ascii=False))
        return 0
    backup = PHONEBOX_CONFIG.with_name(f"config.json.bak-lights-{time.strftime('%Y%m%d-%H%M%S')}")
    shutil.copy2(PHONEBOX_CONFIG, backup)
    tmp = PHONEBOX_CONFIG.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(pb, indent=2, ensure_ascii=False))
    shutil.copymode(PHONEBOX_CONFIG, tmp)
    tmp.replace(PHONEBOX_CONFIG)
    print(f"Added {len(keys)} keys and a Lights page. Backup: {backup}")
    print("Open http://127.0.0.1:8765 (or reload it) to see them; the phone picks them up on its next refresh.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
