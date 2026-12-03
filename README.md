# CellDeck

Clean, minimal native router console for ZLT / Tozed 5G & 4G routers (**ZLT X17U**, **ZLT X20**, **ZLT X17M**, and compatible ZLT/Tozed devices), built from scratch with **Kotlin Multiplatform (`:shared`)**, **native Jetpack Compose (`:androidApp`)**, and **native SwiftUI (`iosApp/`)**.

<p align="left">
  <img src="assets/celldeck-icon.png" width="84" alt="CellDeck icon" />
</p>

## Architecture

- **`:shared` (Kotlin Multiplatform)**: Pure Kotlin core (`commonMain`) targeting `jvm()` (Android) and `iosArm64()` / `iosSimulatorArm64()` (`CellDeckShared.xcframework`):
  - Pure Kotlin SHA-256, MD5, Base64, and control-char JSON sanitizer
  - ZLT HTTP CGI protocol client (`/cgi-bin/http.cgi`), unauthenticated identity probe (`cmd 80`/`113`), `cmd 232`/`100` auth with lockout cooldown & gateway mismatch protection, and fresh `cmd 233` write tokens
  - Model-aware speed estimator (`cmd 18` byte delta for X17U/X17M, 10s sliding `FlowRateWindow` for X20)
  - Network Mode switching (`cmd 218`: Automatic, 5G NSA Only, 5G SA Only, 4G Only, 3G/4G Only)
  - Capability auto-detection hiding `LIMITED_ACCESS` / unsupported lock controls
- **`:androidApp` (Jetpack Compose + Material You)** & **`iosApp/` (SwiftUI + `CellDeckShared.xcframework`)**:
  - **Home**: Hero cell/band status, live Mbps & usage, health strip, and **1-tap Quick Access** (Mobile Data toggle with confirmation dialog, Network Mode switcher, Wi-Fi & QR sheet, Quick Ping, Reboot with confirmation, and conditional Band/Cell Lock)
  - **Signal**: Network Mode selector, 5G NR + 4G LTE RF metrics, Neighbour Cells, and conditional Band/Cell Lock editor
  - **Devices**: Live 5 GHz, 2.4 GHz, and LAN client list with RSSI and tx/rx rates
  - **Tools**: Flat switcher for Ping & Traceroute, SMS Inbox/Outbox, Wi-Fi & QR editor, and Multi-Router Manager

## Build & Test

```bash
# Android + Shared KMP
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest :androidApp:assembleDebug :androidApp:lintDebug

# iOS XCFramework (macOS)
./gradlew :shared:assembleCellDeckSharedReleaseXCFramework
xcodegen generate --spec iosApp/project.yml
```
