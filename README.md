# BLEScope — BLE research toolkit for Android

**English** | [Русский](README-RU.md)

BLEScope is a lab-oriented Bluetooth Low Energy toolkit for Android: passive scanning,
advertising analysis, GATT exploration, structural cloning/relaying, replay and
value-probing labs, security audit and forensic-style logging. Kotlin, minSdk 26,
compileSdk/targetSdk 34, no root, no background services: every action is user-initiated
and written to the journal.

> **Scope.** For education and Bluetooth security research on devices you own or are
> explicitly authorized to test, on an isolated bench. The app does not jam radios,
> force disconnects of third-party links, bypass authentication or decrypt encrypted
> traffic. "Own devices only" on destructive/lab features is a warning and a scope
> rule, not an ownership check — the app cannot reliably tell whose device it is.
> The author is not responsible for misuse.

**Current release:** 2.16 (versionCode 26) — [dist/BLEScope-2.16-release.apk](dist/BLEScope-2.16-release.apk)
Signed with the project release key (`CN=airmagicty, OU=Research, O=BLEScope, L=Moscow, C=RU`).

---

## At a glance

| | |
|---|---|
| Platform | Android 8.0+ (minSdk 26), compile/target 34 |
| Language | Kotlin; ViewBinding; Material 3; EN/RU/System localization |
| Tests | 32 JVM unit tests (parser, profiles, classifier, distances, GATT status, device types, log) |
| Lint | 0 errors, 155 warnings (HardcodedText for numeric defaults, unused resources, style hints) |
| Strings | 472/472 keys in `values/` and `values-ru/` |
| Ads | Legacy BLE advertising, automatically fitted to the 31-byte limit |
| Build | JDK 17, Android SDK 34, Gradle 8.7; SDK/Gradle in `.tooling/` |

---

## Features

### Search, auto-scan, classification

- BLE scan (low-latency), list and polar map of the same devices; filters: name/address,
  named-only, RSSI threshold, and device type; classic **BR/EDR** discovery with SDP
  UUID query and pairing request.
- Device types: headphones/headsets, speakers, watches, trackers, keyboards/mice (HID),
  PCs/laptops, phones, Apple, Windows, other. Determined from name, Fast Pair, service
  UUIDs, Appearance, Bluetooth Class of Device and company ID; Apple/Windows badges are
  shown for matching vendors.
- **Auto-scan** dialog: duration (1–120 s), max devices (1–30), connect/analyze option,
  and "only current filters" (uses exactly the filters shown now). Results: connectable
  devices are analyzed one by one; at the end you can **bulk-save found profiles**
  (only devices with advertising data) or **delete all saved profiles**. Press again to
  stop. Analysis is skipped while another advertising operation is active.
- **Trilateration (experimental, opt-in in Settings)**: 2–3 reference points A/B/C,
  AB/AC distances and angles, map with distance circles and least-squares position.
  Two points give two mirrored candidates; three give a unique result. RSSI distances
  are approximate; point state is not persisted.
- **Payload tracking**: identical advertising payload seen on different addresses is
  shown in the device card (`track: N addr`) and in the audit dialog. Heuristic only:
  Android does not expose IRK or address type to ordinary apps.
- Live classifier: SPAM / SPOOFING / FLOOD; RSSI distance/trend, 1 m calibration,
  pinch zoom, map PNG export.

### Advertising parsing

All AD structures: Flags, names, TX Power, 16/32/128-bit UUIDs, Service Data,
Appearance, LE Role, intervals; vendor payloads: iBeacon, Apple Continuity/Proximity,
Samsung, Microsoft Swift Pair, Eddystone, Google Fast Pair (model ID + name).
Bluetooth SIG company/service/characteristic lists and 498 Fast Pair models are bundled
in `assets/` (4083 companies, 76 services, 512 characteristics).

### Device / GATT

- Connect, services/characteristics tree, read, write (text/HEX, with/without response),
  Notify/Indicate via CCCD, descriptors; battery (2A19); MTU request (247), PHY 2M,
  connection priority; bond state, pairing request and pairing-variant logging.
- **Check available functions**: enables only the buttons the device really supports
  (battery, BLE media VCS/MCS, writable characteristics) and explains when VCS/MCS are
  absent.
- **Write lab**: "Write to characteristic…" backs up the current value before writing;
  "Write to all" reads and saves all readable values, writes empty data to all writable
  characteristics, and "Restore saved" writes them back. Write-only characteristics
  cannot be restored.
- **Scripts**: read-all, notify subscription, battery polling, CCCD stress, disconnect,
  custom JSON steps (`read`, `write`, `delay`, `read_all`, `subscribe_all`,
  `unsubscribe_all`, `notify_on`, `notify_off`, `disconnect`); every step is logged.

### Security audit

Overflow menu → **Security audit**:

- **Full check run** (confirmation): guest read → backup → empty write → read-back →
  restore → verification → replay → bond state → patch level; report saved as CSV and
  JSON under `Android/data/com.athanas.blescope/files/audit/`.
- **Pairing and bond**: bond state, `createBond` request, `BOND`/pairing-variant journal.
- **Link**: request MTU 247, PHY 2M, high connection priority.
- **RPA and tracking**: payload matches across different addresses (session heuristic).
- **Security patch and CVE-2023-45866**: patch level and warning if older than
  2023-12-05; notes that CTKD/KNOB depend on stack/firmware and are not exposed.
- **Snapshot and compare**: read all readable values; repeat after changing device
  state (volume, ANC, reconnect) and see changed UUIDs, old/new values and byte offsets.
- **Replay lab**: captures successful writes made through Write to characteristic…,
  scripts and the relay clone (up to 50 commands); repeat last/all, clear buffer, or
  export as a JSON script (file + clipboard + saved for "Load replay JSON").
  Audit/fuzzer/restore writes are excluded from the buffer.
- **GATT fuzzer (lab)**: bounded value probing of one writable characteristic — up to
  16 HEX values of 1–32 bytes, backup of readable value, write, read-back and restore;
  unreadable characteristics warn that backup/restore is impossible. Own/authorized
  devices only.
- **Export last report**.

### Clone lab

The **Clone** button opens a menu with buttons: **Empty clone** (same UUIDs/properties,
empty values), **Clone with value snapshot** (reads readable values first and serves
them), **Clone-relay** (forwards reads, writes, CCCD subscriptions and notifications to
the real device through the live GATT connection). Pressing a mode starts it immediately;
the current mode is highlighted, and the same menu is available via long-press or
overflow → Clone mode…. Short tap no longer starts blindly.

Relay mode logs `RELAY READ/WRITE/CCCD/NOTIFY` and the real device's GATT errors, showing
where impersonation breaks (pairing/bonding, encrypted characteristics, vendor
authorization); it cannot decrypt encrypted traffic and does not possess the real
device's keys. Clone takes the advertising slot from background spam/rotation/NUS server.
Raw advertising data for favorites/old entries is recovered from `DeviceBook`/session
`ScanCache`.

### Attack (own devices)

- Rotate saved advertising profiles with configurable dwell (default 250 ms, 120–2000 ms)
  and duration (5–300 s), or clone one profile's advertisement; journal per iteration.
- Profiles are saved from the device card, from auto-scan in bulk, or from favorites;
  Manufacturer Data, Service UUIDs and Service Data are kept; profiles without payload
  are stored by MAC and skipped for rotation.
- Packets longer than 31 bytes are automatically fitted: Service Data → UUIDs →
  Manufacturer Data trimming.
- **Delete one / delete all profiles**; profiles default set is created once and does not
  return after "delete all".
- Fast Pair / Proximity / Swift Pair presets are advertised as connectable; notes that
  the OS rate-limits prompts per model/address.

### Emulation

Ready packet types: iBeacon, Proximity (AirPods-like), Samsung Buds, Fast Pair
(WH-1000XM4, Pixel Buds), **Swift Pair (Windows)**, Eddystone-UID, NUS service; custom
packet via Manufacturer Data / Service UUID / Service Data. "Send packet" advertises for
30 s; **All templates** rotates all for 30 s; **Popups only** rotates Fast Pair, Apple
Proximity and Swift Pair. Nordic UART GATT server (RX 6E400002 / TX 6E400003) with
notify to subscribed clients. A single advertising arbiter prevents spam/rotation/clone/
server from fighting over the slot; clone preempts background advertising.

### Media and local playback

- BLE VCS (`0x1844`) volume and MCS (`0x1848`) play/pause/next when the device exposes
  them; message shows when the service is absent (e.g. JBL Tune 520BT-LE).
- Optional **Local media keys (this phone only)**: play/pause/next/prev, volume, mute via
  AVRCP of the active player on this phone and headphones connected to it (off by
  default). This is the only standard way to pause/change volume of headphones connected
  to this phone; it does not control other devices. System media keys were removed from
  the default UI for this reason and returned as an explicitly local opt-in block.
- Text write to a writable characteristic.

### Journal, UI, settings

- Journal levels DEBUG/INFO/WARN/ERROR with module tags, details and stack traces, written
  as JSONL to `files/logs/blescope.log`; optional retention between launches; export TXT
  or JSONL; uncaught exceptions logged as `CRASH`.
- Themes: Default (follows system, Material 3 DayNight) and **Cyberpunk 2077**; language:
  English / Russian / System; auto-start scan (off); named-only default; keep logs (off);
  txPower calibration; experimental trilateration; emergency stop ping all operations.
- First-launch disclaimer, in-app `?` help, "How it works" screen. Favorites/quick
  access: all favorites + up to 8 recent devices; unfavoriting removes the entry.
- Localization: 472/472 keys in EN and RU.

---

## Quick workflows

1. **Scan and save profiles.** Search → set filters (or leave "All types") → Auto-scan →
   set duration/max devices, keep "Only current filters" and "Connect and analyze" →
   after the run choose "Save profiles" (payload-only) or "Delete all profiles". Saved
   profiles appear on the Attack tab; "Delete all profiles" is also there.
2. **Device inspection.** Tap a device → Connect → "Check available functions" → read/
   write/notify as needed. "Write to characteristic…" records commands for replay.
3. **Clone / relay.** Tap Clone → choose a mode. For relay: stay connected to the real
   device, let a second phone/nRF Connect connect to the clone; watch `RELAY …` lines.
4. **Replay / reverse engineering.** Perform the action once via Write to characteristic…
   (or run a script / relay a vendor app) → Security audit → Replay lab → repeat or export
   JSON → paste/load in "Custom JSON" and adjust delays/values.
5. **Find changing values.** Snapshot and compare, change volume/ANC/reconnect, compare
   again; then use GATT fuzzer on one writable characteristic with backup/read-back.
6. **Fast Pair demo.** Emulation → "Popups only" or a Fast Pair preset → 800 ms dwell,
   no concurrent spam/clone/NUS → target phone unlocked with Play Services. Prompts are
   shown once per model/address and then rate-limited; toggle Bluetooth or use another
   phone to repeat. Fast Pair pairing/Account Key cannot be completed by an empty clone.

---

## Install

Download the signed APK: [dist/BLEScope-2.16-release.apk](dist/BLEScope-2.16-release.apk)
(versionCode 26, versionName 2.16, release key `CN=airmagicty`).

```powershell
adb install -r dist\BLEScope-2.16-release.apk
```

Or copy the APK to the phone and allow installation from unknown sources.

**Permissions.** Android 12+: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`,
`BLUETOOTH_ADVERTISE`; Android 8–11: `BLUETOOTH`, `BLUETOOTH_ADMIN`,
`ACCESS_FINE_LOCATION` (legacy scan requirement). Requested when a Bluetooth action is
started; no notification/listener/background permissions are used.

---

## Build and checks

Requirements: JDK 17, Android SDK platform 34, build-tools 34.0.0, Gradle 8.7.

```powershell
$env:JAVA_HOME        = "C:\Program Files\Microsoft\jdk-17.0.14.7-hotspot"
$env:ANDROID_HOME     = "$PWD\.tooling\sdk"
$env:GRADLE_USER_HOME = "$PWD\.tooling\gradle-home"

& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:assembleDebug
& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:assembleRelease
& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:testDebugUnitTest
& "$PWD\.tooling\gradle-8.7\bin\gradle.bat" --no-daemon :app:lintDebug
```

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release.apk` (signed via
  `keystore/blescope-release.jks` + `keystore.properties`; keep the keystore safe)
- Tests: 32/32 JVM tests (the tests are not instrumented; BLE behavior still depends on
  the phone/controller and the remote device)
- Lint: 0 errors, 155 warnings

The working copy keeps the SDK and Gradle cache in `.tooling/` (~1.4 GB, ignored), so the
project builds without Android Studio.

---

## Project layout

```
app/src/main/java/com/athanas/blescope/
├── ble/
│   ├── AdParser.kt, AdProfile.kt, BleUuids.kt, Hex.kt
│   ├── BleScanner.kt, GattClient.kt, GattStatus.kt
│   ├── AdvEngine.kt (AdvCoordinator + 31-byte fitting)
│   ├── CloneServer.kt (empty/snapshot/relay); NusServer.kt
│   ├── PacketPresets.kt, ProfileStore.kt, ScanCache.kt
│   ├── Knowledge.kt, VulnScanner.kt, AttackClassifier.kt, Distance.kt
│   ├── Scripts.kt, ScriptRunner.kt
│   └── (device classification: headphones/speaker/HID/PC/phone/Apple/Windows)
├── ui/
│   ├── MainActivity.kt, SearchFragment.kt, DeviceActivity.kt
│   ├── AttackFragment.kt, EmulateFragment.kt, LogFragment.kt
│   ├── DeviceUi.kt, ScanAdapter.kt, RadarView.kt, DevicePanel.kt
│   ├── TrilaterationActivity.kt, TriMapView.kt
│   ├── SettingsActivity.kt, InfoActivity.kt
│   └── (audit, replay, fuzzer, snapshot compare live in DeviceActivity)
├── log/EventLog.kt, FileLogSink.kt
├── settings/Prefs.kt, DeviceBook.kt, TrackingStore.kt, AppControl.kt, ThemeManager.kt, AppLanguage.kt
└── BleApp.kt
app/src/main/res/...  layouts, themes, interface/help/info strings (EN + RU), icons, textures
app/src/test/...      JVM unit tests
textures/             cyberpunk asset pack and image-generation prompts (PROMPTS.md)
```

---

## Limitations and boundaries

- **No link-layer control.** Android's public API has no raw PDU injection, no LMP/ACL
  manipulation, no jamming, no forced disconnect of other devices and no A2DP/HID/AVRCP
  command injection into a remote device. BIAS/KNOB downgrade, BlueBorne/RCE and legacy
  pairing MITM are outside this app; they need patched controllers/SDR/OS exploits.
- **Fast Pair/Passkey/Account Key** are encrypted protocol messages; the clone cannot
  complete pairing, and the relay cannot decrypt or extract Account Key. A bonded
  central will not switch to a clone; prompts are rate-limited once per model/address.
- **Classic audio** stays with the Android stack: only local AVRCP playback control of
  *this* phone works. BLE VCS/MCS are required for remote media control; JBL Tune
  520BT-LE and similar classic headphones do not expose them. Classic profiles other
  than SDP discovery and pairing request (RFCOMM/OBEX/A2DP/HFP/PBAP/MAP) are not
  implemented.
- **Advertising limits.** Legacy 31 bytes (the app trims Service Data → UUIDs → Mfg),
  local name is the adapter name, extended advertising is not exposed, one advertising
  owner at a time (clone preempts background spam/rotation/NUS server); unreadable/
  missing raw advertising data cannot produce a useful clone/profile.
- **One GATT connection at a time**; operations are serialized; a full audit/fuzzer or
  replay can be disturbed by a disconnect; write-only characteristics cannot be restored.
- **Replay** records only GATT writes (write lab, scripts, relay), not reads/notify;
  up to 50 commands; works only where the device has no freshness/nonce/encryption
  protection. **Fuzzer** is bounded (one characteristic, up to 16 values, 1–32 bytes)
  and cannot guarantee recovery; use own/authorized devices only.
- **Distance/trilateration** is an RSSI estimate (±50% or worse indoors); no AoA/AoD or
  Channel Sounding via public API. RPA/tracking is a payload heuristic without IRK or
  address type.
- **Build facts.** 32 JVM tests pass, lint has 0 errors (warnings remain: hardcoded
  numeric defaults, unused resources, style hints). targetSdk 34 is below the current
  Google Play requirement (35) and would need an edge-to-edge pass before publishing.
  No instrumented hardware-in-the-loop test suite is included; the behaviour of GATT/
  advertising depends on the specific controller and firmware.

---

## Journal and diagnostics

Each event is a JSON line in `files/logs/blescope.log` and a readable line in the app.
Tags include `SCAN`, `GATT`, `ADV`, `SPAM`, `CLONE` (`RELAY READ/WRITE/NOTIFY`),
`PROFILE`, `VULN`, `SCRIPT`, `NUS`, `PROBE`, `AUTO`, `BOND`, `LINK`, `AUDIT`, `SNAP`,
`REPLAY`, `FUZZ`, `DETECT`, `TRACK`, `APP`, `CRASH`. Log lines contain filters and
duration for scans, GATT status descriptions for failures, rotation iterations/errors,
per-step script results and crash stack traces. "Keep journal between launches" restores
previous entries; export is TXT or JSONL.

Typical diagnostics: GATT 133 (link lost), 257 (GATT_FAILURE), 4/6 (not permitted/not
supported), 10/13 (attribute not found/invalid length); advertising `data too large`
(automatic fitting should prevent it); Fast Pair prompt suppression; clone/relay failures
from busy advertiser or missing keys.

---

## Legal and ethics

Use BLEScope only on devices you own or have explicit permission to test, in a controlled
environment. Simulating other people's devices, interfering with radio communications,
intercepting traffic or bypassing authentication is illegal in many jurisdictions.
"Own devices only" warnings on spam, clone, replay, fuzzer, audit and write operations
are a scope rule; they are not enforceable ownership checks. The author accepts no
responsibility for misuse.

---

## Links

- [CHANGELOG.md](CHANGELOG.md) — full version history (2.0–2.16 and earlier)
- [textures/PROMPTS.md](textures/PROMPTS.md) — cyberpunk texture and icon prompts for an external image model
- [README-RU.md](README-RU.md) — русская версия
