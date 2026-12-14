# BLEScope — BLE research toolkit for Android

**English** | [Русский](README-RU.md)

BLEScope is a lab-oriented Bluetooth Low Energy toolkit: passive scanning, advertising
analysis, GATT exploration, controlled spoofing/cloning on your own devices, and
forensic-style logging. Kotlin, minSdk 26, targetSdk 34, no root, no background
services: every action is user-initiated and written to the journal.

> For education and research on your own devices and test benches only.
> The app does not jam radios, intercept third-party traffic or bypass authentication.

## Features

| Module | What it does |
|---|---|
| **Search** | BLE scan with filters (name/address, named-only, device type, RSSI), list and polar map of the same devices, tap a row or a map marker to open device control. Distance is estimated from RSSI, pinch to zoom, calibration of the 1 m reference level. Live classifier: SPAM / SPOOFING / FLOOD. BR/EDR discovery for classic devices (speakers, old headsets) with pairing request. |
| **Advertising parsing** | All AD structures: Flags, names, TX power, UUIDs 16/32/128, Service Data, Appearance, LE Role, intervals; vendor payloads: iBeacon, Apple Proximity Pairing, Samsung, Microsoft Swift Pair, Eddystone, Google Fast Pair (model ID + name). |
| **Device / GATT** | Connect, services and characteristics tree, read, write (text/HEX, with/without response), Notify/Indicate via CCCD, descriptors. Built-in vulnerability check (reads without bonding, notifications, sensitive data, DFU/HID/NUS detection). Scripts: read all, subscribe, battery poll, alert 2A06, CCCD stress, disconnect, custom JSON — with a result dialog. |
| **Media & commands** | Play/pause/next/prev and volume via the system media session (AVRCP), BLE VCS (volume) and MCS (player) when the device exposes them, text write to any writable characteristic. |
| **Attack (own devices)** | Rotate saved advertising profiles with a configurable dwell (default 800 ms, min 120 ms), or clone one profile. Profiles keep Manufacturer Data, Service UUIDs and Service Data; profiles without advertising data are stored by MAC. |
| **Emulation** | Ready packet types (iBeacon, Proximity/AirPods-like, Samsung, Fast Pair ×2, Eddystone, NUS) plus a custom packet; one button to advertise for 30 s; "All templates" rotation with custom tempo; Nordic UART GATT server (RX/TX). |
| **Journal** | Levels DEBUG/INFO/WARN/ERROR, module tags, details and stack traces, written to disk as JSONL. Optional "keep logs between launches" (off by default) restores previous entries. Export TXT or JSONL. Uncaught exceptions are logged as `CRASH`. |
| **Knowledge** | Bluetooth SIG company/service/characteristic databases (4083 companies, 512 characteristics) and 498 Fast Pair models in assets; human-readable names instead of raw IDs. |
| **UI** | Four themes: system, light, dark, cyberpunk (neon grid). First-launch disclaimer, in-app help and the "How it works" screen (BLE roles, AirDrop/AWDL, GATT read/write semantics, battery, Apple limits). |

## Install

Download the signed release APK here: [`dist/BLEScope-2.16-release.apk`](dist/BLEScope-2.16-release.apk)
or build from source (below).

```powershell
adb install -r dist\BLEScope-2.16-release.apk
```

## Build

Requirements: JDK 17, Android SDK platform 34, build-tools 34.0.0.

```powershell
$env:JAVA_HOME        = "C:\Program Files\Microsoft\jdk-17.0.14.7-hotspot"
$env:ANDROID_HOME     = "$PWD\.tooling\sdk"
$env:GRADLE_USER_HOME = "$PWD\.tooling\gradle-home"

& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:assembleDebug
& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:testDebugUnitTest
```

The local working copy keeps SDK and Gradle in `.tooling/` (≈1.4 GB, git-ignored),
so the project builds without Android Studio.

## Project layout

```
app/src/main/java/com/athanas/blescope/
├── ble/        scanners, GATT client, advertising, knowledge bases, scripts, classifier
├── ui/         Search, Device, Attack, Emulation, Journal, Settings, Info
├── log/        EventLog + JSONL file sink
├── settings/   Prefs, DeviceBook (favourites), AppControl (panic stop), theme
└── BleApp.kt   initialization and crash handler
app/src/test/…  unit tests (JVM)
textures/       image-generation prompts for the cyberpunk asset pack
```

## Journal and diagnostics

Each event is a JSON line on disk (`files/logs/blescope.log`) and a readable line in
the app. Typical reasons are recorded explicitly: GATT status codes (133 — link lost,
5/8 — pairing required, 2/3 — forbidden), scan filters and duration, advertising
results, rotation iterations/errors, per-step script statuses, CRASH stack traces.
Enable *Settings → Keep journal between launches* to restore previous entries.

## Limitations

- BLE advertising is capped by Android: legacy packet ≤ 31 bytes, custom Local Name is
  not settable (the adapter name is used), advertising rate depends on the chip.
- One GATT connection at a time; operations are serialized.
- Distance is a rough RSSI estimate (±50%); bearing needs an antenna array (AoA) or
  several receivers.
- Apple accessories: advertising/Fast Pair observations are partial (Apple uses its own
  Continuity), GATT control is closed; media keys and volume work via AVRCP only.
- No hardware-in-the-loop verification in this build: 25 unit tests pass, lint is clean,
  the APK is debug-signed.

## Legal

Use BLEScope on devices you own or have explicit permission to test, in a controlled
environment. Simulating other people's devices, interfering with radio communications
or intercepting traffic is illegal in many jurisdictions. The author is not responsible
for misuse.

## Changelog / assets

- Version history: [CHANGELOG.md](CHANGELOG.md)
- Cyberpunk texture prompts (for an external image model): [textures/PROMPTS.md](textures/PROMPTS.md)
- Русская версия: [README-RU.md](README-RU.md)
