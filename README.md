# Airtel & MTN 5G Router Monitor

Monitor and manage ZLT 5G home routers over your local LAN without opening the router's web UI:
- **Airtel 5G ODU/IDU** — ZLT X17M + ZLT W304VA PRO (`192.168.1.1`)
- **MTN 5G Router** — ZLT X20 (`192.168.0.1`)
- **MTN 5G ODU/IDU** — ZLT X17U + ZLT W154R PLUS (`192.168.0.1`, `admin` login; band/cell locks and MAC filter are restricted by firmware)

It talks to the router's internal CGI (`/cgi-bin/http.cgi`) with the challenge-token SHA-256 login, and covers what
you'd otherwise open the router's web page for day to day: live speed and signal, band and cell lock (where the
login permits), connected devices, Wi-Fi, SMS and USSD, data usage, diagnostics and reboot. Both Android and iOS (3.3.1)
keep one profile per router and switch automatically by Wi-Fi gateway and unauthenticated model probe (`cmd 80`/`113`),
including between two routers that share `192.168.0.1`.

Ships in four forms. The desktop and Termux versions share one Python core
(standard library only, no pip dependencies); the phone apps are native rewrites (v3).

| Form | Where | Run it |
|------|-------|--------|
| **Desktop** | `desktop/` | `python desktop/server.py` (or `start_monitor.bat`), open `http://127.0.0.1:8080` |
| **Single-file / Termux** | `mobile/airtel_monitor.py` | copy to phone, run in Pydroid 3 / Termux |
| **Android app** | `app/` (native Kotlin + Compose) | APK from Releases, or build in Android Studio ([docs](docs/ANDROID_BUILD.md)) |
| **iOS app** | `iosApp/` (native SwiftUI) | IPA from Releases, sideload with SideStore/AltStore/Sideloadly ([docs](docs/IOS_BUILD.md)) |

## Screenshots

Android 3.0, live against the router. Wi-Fi and device names are blurred. (3.1 removed the Security screen.)

| Home | Signal | Devices |
|---|---|---|
| <img src="docs/screenshots/android-home.png" alt="Home: connection, live speed and monthly usage" width="250"> | <img src="docs/screenshots/android-signal.png" alt="Signal: serving carriers and 4G/5G signal quality" width="250"> | <img src="docs/screenshots/android-devices.png" alt="Devices: connected clients with band and vendor" width="250"> |

| Settings | Data usage |
|---|---|
| <img src="docs/screenshots/android-settings.png" alt="Settings: Wi-Fi radios and credentials" width="250"> | <img src="docs/screenshots/android-usage.png" alt="Data usage: monthly and current traffic" width="250"> |

The iOS app has the same four tabs and 3.3.1 feature parity with Android (including Liquid Glass on iOS 26).
The iOS screenshots below are from 2.6 and will be updated:

<img src="docs/screenshots/ios-dashboard.png" alt="iOS dashboard (2.6)" width="250"> <img src="docs/screenshots/ios-wifi-dns.png" alt="iOS Wi-Fi radios and LAN DNS (2.6)" width="250">

## Layout
```
desktop/          Laptop app: server.py, router_client.py, static/ (web UI)
mobile/           Single-file bundle + Termux launcher + phone setup guide
app/              Native Android app (Kotlin + Jetpack Compose + OkHttp)
iosApp/           Native iOS app (Swift + SwiftUI + URLSession + CryptoKit)
tools/            build_mobile.py (single-file mobile bundle), gen_icon.py (app icons)
docs/             ANDROID_BUILD.md + IOS_BUILD.md + ANDROID_NOTES.md
```

## Source of truth & code generation
The shared logic lives in **`desktop/router_client.py`** and the UI in
**`desktop/static/`**. The single-file bundles are **generated** — after editing
the desktop sources, regenerate them:

```
python tools/build_mobile.py
```

This rewrites `mobile/airtel_monitor.py` (binds `0.0.0.0`). The Android and iOS
apps don't use it; they reimplement the client natively.

## What works and what doesn't (these firmwares)
Both Android and iOS (3.3.1) have four tabs: **Home, Signal, Devices and Settings**. They keep what you use day to day,
support multiple saved routers with automatic Wi-Fi switching (Airtel X17M, MTN X20, MTN X17U), and leave set-once or
no-effect settings to the router's web page (see below).
- ✅ **Multi-router profiles (3.2+):** saves separate logins and daily usage/alert history per router, probes
  `cmd 80`/`113` without sending credentials to distinguish models sharing `192.168.0.1`, and guards against login
  lockouts when a different router model answers at a saved IP.
- ✅ **Home:** live WAN download/upload (`cmd 18` counters on X17M/X17U; `cmd 205` flow window on X20; Mbps or MB/s),
  connection and cell summary, monthly data usage, and quick controls (mobile data, Wi-Fi radios, flight mode).
- ✅ **Signal:** full 4G/5G RF telemetry with history, LTE + NR carrier aggregation, neighbour cells, antenna alignment
  (audio + visual), network re-search, and **band lock and cell lock** (`cmd 161`/`160`, available on `root` logins
  such as Airtel X17M and MTN X20; MTN X17U's `admin` login returns `LIMITED_ACCESS`).
- ✅ **Devices:** clients with OUI vendor, band, signal and link rate, aliases, and a detail sheet to reserve an IP or block
  the device (MAC filter block hidden where firmware returns `LIMITED_ACCESS`).
- ✅ **Settings:** saved routers list, Wi-Fi names and passwords, QR sharing, advanced radio and TX power (respecting
  W154R PLUS Wi-Fi 6 codes and 80 MHz cap on X17U); network mode, roaming and carrier aggregation; LAN / DHCP / DNS;
  connection, theme, units and background alerts.
- ✅ **SMS & USSD:** inbox / outbox (read, compose, reply, forward, delete, settings) and USSD codes for balance checks.
- ✅ **Data usage:** monthly and current traffic as the router's web page shows them, quota and billing cycle, calibrate and clear
  the router counter, plus a local daily history. (X17M swaps `dl_mon_flow` / `ul_mon_flow`; X20/X17U do not — handled per model.)
- ✅ **System:** about, speed test, ping and traceroute run by the router, scheduled reboot, logs and reboot.
- ✅ **Safety:** every change reads the current settings first, posts the web UI's own payload, and reads back to verify.
  Disruptive changes ask for confirmation.
- ➖ **Removed in 3.1 (use the router's web page):** firewall, ALG, DMZ, port forwarding, UPnP and IP / URL filters (they do
  nothing behind carrier NAT), guest Wi-Fi, Wi-Fi schedule, WPS, APN, SIM PIN, parental controls, the MAC filter
  editor, static lease editor, router time / NTP, WAN auto-recovery, self-check, router password change and factory reset.
- ✅ **Android extras:** onboarding with gateway auto-detection, a WorkManager background monitor with deduplicated alerts
  (quota, SMS, new device, reachability), and 2×2 / 4×2 home-screen widgets.
- ❌ **Per-device throughput:** not exposed by the firmware (no per-client counters).
- ❌ **QoS speed limiter:** not available on these firmwares.

## Android
Native Kotlin + Jetpack Compose (Material 3 Expressive on stable `material3` 1.5, light/dark theme tokens, adaptive phone/tablet nav, predictive back), targets **Android 17 (SDK 37)**, min Android 7.0 (`minSdk 24`).
Encrypted DataStore (`AndroidKeystore` AES-GCM) stores router credentials locally. Verify builds with `sh ./gradlew testDebugUnitTest lintDebug assembleDebug`.
Build steps: **`docs/ANDROID_BUILD.md`**. Architecture and the Android 16+ `ACCESS_LOCAL_NETWORK` permission: **`docs/ANDROID_NOTES.md`**. V3 rebuild log: **`docs/V3_PROGRESS.md`**. Router protocol notes: **`docs/ROUTER_API.md`**.

## iOS
Native SwiftUI, iOS 16+, with Liquid Glass on iOS 26 and full 3.3.1 feature parity with Android (multi-router profiles,
Airtel X17M / MTN X20 / MTN X17U quirks, and XCTests covering exact payloads and router isolation). Built unsigned by
GitHub Actions (no Mac needed); install steps in **`docs/IOS_BUILD.md`**.

## Note
Uses your router's LAN login (`root`/`admin` on Airtel X17M & MTN X20, `admin`/`admin` on MTN X17U), changeable in the
app settings. Intended for use on your own network only.

This is an independent hobby project. It is not affiliated with or endorsed by
Airtel, MTN, or ZLT; product names are used only to say which hardware it works with.

## License
[MIT](LICENSE)
