<p align="center">
  <img src="assets/celldeck-icon.png" width="96" alt="CellDeck" />
</p>

<h1 align="center">CellDeck</h1>

<p align="center">
  Minimal, native Android &amp; iOS companion app for ZLT 5G/LTE routers, sharing a Kotlin Multiplatform core.
</p>

<p align="center">
  <a href="https://github.com/mattDev0/celldeck/releases/latest"><strong>Latest Release (v1.0.0)</strong></a>
</p>

## Screenshots

### Android (Jetpack Compose · Material You)

| Home & Quick Access | Radio & Signal | Tools — Ping & Trace |
| :---: | :---: | :---: |
| <img src="assets/screenshots/android-home.png" width="240" alt="Android Home" /> | <img src="assets/screenshots/android-signal.png" width="240" alt="Android Signal" /> | <img src="assets/screenshots/android-tools.png" width="240" alt="Android Tools" /> |

### iOS (SwiftUI)

| Home & Quick Access | Radio & Signal |
| :---: | :---: |
| <img src="assets/screenshots/ios-home.png" width="240" alt="iOS Home" /> | <img src="assets/screenshots/ios-signal.png" width="240" alt="iOS Signal" /> |

## Features

- **Home & Quick Access:** Live 5G/4G signal summary, throughput & session/monthly data usage, Mobile Data toggle (with confirmation dialog), Network Mode switcher (`Automatic`, `5G NSA Only`, `5G SA Only`, `4G Only`, `3G/4G Only` depending on hardware), Wi-Fi & Share QR sheet, Quick Ping (`8.8.8.8`), Reboot (with confirmation dialog), and conditional Band / Cell Lock (hidden automatically on restricted accounts).
- **Signal:** Full 5G NR & 4G LTE anchor radio metrics (RSRP, SINR, RSRQ, RSSI, PCI, frequency, CQI, Rank, MCS, QAM, BLER, MIMO, eNodeB, Cell ID), Neighbour Cells, and Network Mode controls.
- **Devices:** Connected client list grouped by `5 GHz`, `2.4 GHz`, and `LAN`.
- **Tools:** `Ping & Trace` diagnostics, `SMS` inbox, `Wi-Fi & QR` settings & sharing, and `Router` profiles (auto-detected or manually added with Keychain / DataStore credential storage).

## Supported Routers

Auto-detects ZLT CGI routers on the local gateway (`192.168.0.1` or current Wi-Fi gateway):

- **ZLT X17U + W154R PLUS** (MTN 5G ODU)
- **ZLT X17M / W304VA PRO** (Airtel 5G Router)
- **ZLT X20** and compatible ZLT CGI routers

## Download & Install

Grab the binaries from the [v1.0.0 release](https://github.com/mattDev0/celldeck/releases/latest):

- **Android (`CellDeck-1.0.0.apk`):** Requires Android 8.0+ (API 26+). Download and install directly.
- **iOS (`CellDeck-1.0.0.ipa`):** Requires iOS 17.0+. Unsigned Release IPA — sideload with AltStore, SideStore, Sideloadly, or TrollStore.

## Project Structure & Build

- `:shared` — Kotlin Multiplatform shared core (`jvm()`, `iosArm64()`, `iosSimulatorArm64()`), producing `CellDeckShared.xcframework`
- `:androidApp` — Native Android UI in Jetpack Compose + Material You (`dev.mattdev0.celldeck`)
- `iosApp/` — Native iOS UI in SwiftUI (`XcodeGen` project at `iosApp/project.yml`)

```bash
# Shared tests & Android release build
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest :androidApp:assembleRelease

# Build iOS XCFramework & generate Xcode project (macOS)
./gradlew :shared:assembleCellDeckSharedReleaseXCFramework
xcodegen generate --spec iosApp/project.yml
```
