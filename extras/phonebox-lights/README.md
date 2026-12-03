# PhoneBox light keys (Govee + TP-Link, no hub)

`lights.py` lets PhoneBox shortcut keys control your Govee and TP-Link (Kasa/Tapo) lights directly from the Mac.

- **Govee:** uses the official Govee cloud API with your API key. If a light has **LAN Control** turned on, the script talks to it over your Wi-Fi instead, which is faster and has no rate limit.
- **TP-Link:** talks to the lights over your Wi-Fi using [python-kasa](https://github.com/python-kasa/python-kasa), signed in with your TP-Link account.
- After each command it reports the light's on/off state to PhoneBox (`light-<name>`), so keys can show whether a light is on.

Your keys and passwords stay in one file on the Mac that only your user can read. PhoneBox never sends them to the phone.

## 1. Prepare the apps (on your phone)

1. **Govee API key:** in the Govee Home app, open Profile › Settings (gear) › **Apply for API Key**. The key arrives by email. Each new key replaces the old one.
2. **Govee LAN Control (optional, recommended):** in each light's settings in the Govee Home app, turn on **LAN Control** if it's offered.
3. **TP-Link:** in the Tapo app, go to Me › Tapo Lab › **Third-Party Compatibility** and turn it on. In the Kasa app, the setting is under Settings. Without it, newer firmware may refuse local control.
4. Optional: give each light a fixed IP address in your router so its address doesn't change.

## 2. Install (in Terminal on the Mac)

```sh
mkdir -p ~/Documents/phonebox-lights ~/.config/phonebox-lights ~/.local
# lights.py and config.example.json go in ~/Documents/phonebox-lights; the Python environment lives in ~/.local so iCloud does not sync it
python3 -m venv ~/.local/phonebox-lights-venv
~/.local/phonebox-lights-venv/bin/pip install python-kasa
cp ~/Documents/phonebox-lights/config.example.json ~/.config/phonebox-lights/config.json
chmod 600 ~/.config/phonebox-lights/config.json
open -e ~/.config/phonebox-lights/config.json
```

If `python3` asks to install the command line developer tools, accept. PhoneBox's own notification feature uses them too.

In the config, fill in `govee_api_key`, `tplink_username` (your TP-Link email, case-sensitive) and `tplink_password`. Leave `lights` as it is for now.

## 3. Find your lights

```sh
~/.local/phonebox-lights-venv/bin/python ~/Documents/phonebox-lights/lights.py discover
```

This prints a `"lights"` block with every light it found. Govee lights show their model (`sku`), their ID, and a `lan_ip` when LAN Control is on. TP-Link lights show their IP address. Paste the lights you want into your config, give them short names such as `desk` or `strip`, and edit the example `groups` and `scenes` to match.

Then try it:

```sh
L=~/.local/phonebox-lights-venv/bin/python; S=~/Documents/phonebox-lights/lights.py
$L $S desk toggle
$L $S office brightness 40
$L $S strip color "#ff5a00"
$L $S scene movie
$L $S all status
```

| Command | What it does |
| --- | --- |
| `<target> on` / `off` / `toggle` | Switch a light, a group or `all` |
| `<target> brightness 1-100` | Set brightness |
| `<target> color #rrggbb` | Set colour |
| `<target> temp 2700` | Set white colour temperature in kelvin |
| `<target> status` | Print on/off and update PhoneBox |
| `scene <name>` | Run a scene from the config |
| `sync` | Send every light's on/off state to PhoneBox |
| `discover` | Find lights and print config entries |
| `find-ip <MAC> ...` | Find a light's IP address from the MAC address shown in its app |

## 4. Add PhoneBox keys

**Quick way:** run `python3 ~/Documents/phonebox-lights/add-phonebox-keys.py`. It adds a **Lights** page with an on/off key per room, a key per scene and an *All lights* key, and backs up PhoneBox's settings first. Run it again after changing groups or scenes. Keys light up while their room is on: the script pushes `light-<room>` (on while any light in it is on).

**By hand:** open `http://127.0.0.1:8765` › **Shortcuts** and add a key for each action. Use the full path to your home folder, such as `/Users/<your-mac-username>/…`, not `~`.

| Key | Program | Arguments |
| --- | --- | --- |
| Desk on/off | `/Users/<you>/.local/phonebox-lights-venv/bin/python` | `/Users/<you>/Documents/phonebox-lights/lights.py desk toggle` |
| Movie | same | `/Users/<you>/Documents/phonebox-lights/lights.py scene movie` |
| All off | same | `/Users/<you>/Documents/phonebox-lights/lights.py all off` |
| Desk brightness (takes a number) | same | `/Users/<you>/Documents/phonebox-lights/lights.py desk brightness {value}` |

- **Show on/off on the key:** set the key's state to follow the pushed value `light-desk`. The script sends `on` or `off` after every command.
- **Brightness slider:** on the brightness key, tick *Takes a number from a Custom HTML page or a script* and set min 1, max 100, step 1. Then add a **Custom HTML** widget:

```html
<label style="font:16px system-ui;color:#ddd">Desk
  <input id="desk" type="range" min="1" max="100" step="1" value="60" style="width:96%">
</label>
<script>
  // "change" sends once when you let go, which keeps Govee's cloud limit happy
  desk.addEventListener('change', () => phonebox.run('desk-brightness', Number(desk.value)));
</script>
```

Replace `desk-brightness` with the ID PhoneBox gave the key.

- **Keep states fresh (optional):** changes made in the Govee or TP-Link apps only reach the panel when the script runs. To refresh every 5 minutes, run `crontab -e` and add:
  `*/5 * * * * /Users/<you>/.local/phonebox-lights-venv/bin/python /Users/<you>/Documents/phonebox-lights/lights.py sync`

## Limits and troubleshooting

- **Govee cloud** allows about 10 control requests per minute per light. The script waits 0.4 seconds and sends only the last value if a slider sends several. Lights with `lan_ip` have no limit.
- **"Govee rejected the API key":** you probably applied for a new key, which cancels the old one. Paste the new key.
- **TP-Link authentication errors:** check that Third-Party Compatibility is on, and that the email's capitalisation matches your TP-Link account exactly.
- **TP-Link discovery finds nothing or says "Can't assign requested address":** the script searches your Mac's own network (it prints `TP-Link: searching 192.168.x.255`). If that address looks wrong, for example while a VPN is on, add `"broadcast": "192.168.1.255"` (your network's address) to the config. Also allow Terminal under System Settings › Privacy & Security › Local Network.
- **Govee LAN light doesn't answer:** check that LAN Control is on and the Mac is on the same Wi-Fi. Toggling with LAN control listens on UDP port 4002.
- Run any command in Terminal to see the error message. PhoneBox only shows whether the key ran.
