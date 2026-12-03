# Lumen: one Android app for your lights and appliances

Lumen controls **Govee** lights, **TP-Link Kasa and Tapo** lights, plugs and switches, and **Home Connect** appliances
(the Siemens dishwasher) from one place. It talks to lights directly over your Wi-Fi where it can, with no hub and no Mac
in between, and is built with Jetpack Compose and Material 3 Expressive (dynamic colour, expressive shapes and motion,
wavy progress, loading indicators).

## What it does

- **Home:** every room with a switch for the whole room, and a tile per light. Tap a tile to switch it, slide sideways to
  dim, long-press for everything else. Tiles glow in the light's real colour.
- **Light detail:** power, brightness, a colour wheel with presets, and white temperature from candle to daylight.
- **Scenes:** save how the lights look now and bring it back with one tap.
- **Appliances:** status, program and options, time left with progress, start and stop, power, and rinse aid or salt alerts.
- **Find lights:** searches the Wi-Fi (Govee LAN, TP-Link on ports 9999 and 20002) and your Govee account at once.
- **Import:** reads the `config.json` from [`extras/phonebox-lights`](../extras/phonebox-lights), so lights, groups
  (as rooms) and scenes come across in one step.
- **Quick Settings tile:** "Lights" turns everything off, or on when all are off.

## Setting up accounts (in the app's Settings)

| Brand | What to enter | Notes |
|---|---|---|
| Govee | API key from Govee Home › Profile › Settings › Apply for API Key | Lights with **LAN Control** on are controlled locally with no rate limit; the rest use the cloud (about 10 changes a minute per light). |
| TP-Link | Your TP-Link email (case-sensitive) and password | Turn on Tapo app › Me › Tapo Lab › **Third-Party Compatibility**. Old Kasa firmware needs no sign-in. |
| Home Connect | Client ID (and secret) of an app registered at developer.home-connect.com with **OAuth flow: Device Flow** | Tap **Sign in** and approve the code in a browser. A remote start needs **Remote Start** pressed on the dishwasher each time. |

Keys and passwords are encrypted with a key in the Android Keystore and never leave the phone except to the service
they belong to. App backups are off.

To ship a build with the Home Connect app already filled in, put `HOME_CONNECT_CLIENT_ID` and
`HOME_CONNECT_CLIENT_SECRET` in `lights-app/local.properties` (git-ignored) or as repository secrets for CI.

## Building

```sh
cd lights-app
./gradlew :core:test :app:assembleDebug
```

Needs JDK 17+ and the Android SDK (compile SDK 36). CI builds the debug APK on every change under `lights-app/` and
attaches it to the workflow run as `lumen-apk`.

## How it's put together

```
core/   plain Kotlin, tested on the JVM
  model/       Light, Room, Scene, LightState, Capabilities: brand-neutral
  hub/         LightsHub: optimistic UI state, per-light command queues that keep only the newest value
               (so sliders never flood a cloud rate limit), refresh, scenes; phonebox-lights import
  govee/       cloud API v1 + LAN (UDP JSON)
  tplink/      discovery, XOR (old Kasa), KLAP v1/v2 and AES (Tapo) transports, IOT and SMART protocols
  appliance/   Home Connect: device-flow sign-in, status, programs, options, SSE live events
app/    Android: Compose UI, theme, Keystore storage, Wi-Fi multicast lock, Quick Settings tile
```

A new light brand (Hue, LIFX, Nanoleaf, Matter...) is one more `LightProvider` registered in `LumenApplication`.
