<div align="center">

# EtherScope

**Multi-Sensor 3D/AR RF Direction Finder, Open Drone ID Decoder, Magnetic-Acoustic Pinpointer & Standalone Wear OS Radar**

[English](README.md) | [Русский](README.ru.md)

[![Platform Android](https://img.shields.io/badge/Android-12%2B%20(API%2031--35)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Platform Wear OS](https://img.shields.io/badge/Wear%20OS-4%2F5%2B%20Standalone%20(API%2030--35)-4285F4?logo=wearos&logoColor=white)](https://developer.android.com/wear)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%20%7C%20Compose%20M3-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

</div>

---

**EtherScope** is an offline-first, multi-sensor wireless environment analyzer and close-range physical inspection suite for **Android smartphones (`:app`)** and **standalone Wear OS smartwatches (`:wear`)**, sharing a single zero-GC computational engine (`:core`).

It combines passive BLE and Wi-Fi (2.4 / 5 / 6 GHz) frame decoding, ASTM F3411 Open Drone ID parsing, a 3D Structure-of-Arrays (SoA) particle filter, dual-band wall attenuation classification, 6DoF ARCore visual overlays, a close-range magnetic + ultrasonic `GCC-PHAT` TDOA pinpointer, and an optional two-receiver (`2-RX`) cooperative trilateration link between phone and watch — with **100% local on-device processing and zero cloud telemetry**.

---

## Visual Overview

### Android Smartphone (`:app` — tested on Google Pixel 10)
![EtherScope Android Showcase](docs/showcase/pixel10_showcase.png)

### Standalone Wear OS Smartwatch (`:wear` — tested on Google Pixel Watch 4 41mm)
![EtherScope Wear OS Showcase](docs/showcase/pixelwatch4_showcase.png)

---

## Key Features

- **Multi-Band Passive RF Capture & Shizuku Turbo Scanning:**
  Continuous low-latency Bluetooth LE (`SCAN_MODE_LOW_LATENCY`) and Wi-Fi `2.4 / 5 / 6 GHz` scanning, IEEE `802.11mc` FTM / `Wi-Fi Aware NAN` ranging, and one-tap Android Wi-Fi scan-throttle bypass via **Shizuku** (`1.5 s` turbo refresh cycle).
- **Protocol Fingerprinting & BLE RPA Deduplication:**
  Byte-level parsing of **Apple Continuity** (AirTag / FindMy, AirPods, iPhone / Mac Nearby, Handoff, AirDrop), **Microsoft Swift Pair**, **Google Fast Pair**, IEEE `802.11k/v` Information Elements (BSS Load, TPC Report, LCI), and automatic spatial-signature merging of rotating BLE Resolvable Private Addresses (`0x40..0x7F`).
- **Open Drone ID Decoder (`ASTM F3411 / ASD-STAN`):**
  Decodes broadcast UAV telemetry over BLE (`0xFFFA`) and Wi-Fi (`OUI FA:0B:BC`), plotting live drone coordinates, altitude, velocity, and operator (pilot) position with a linked `DRONE <-> PILOT` vector.
- **Zero-GC 3D Localization & Dual-Band Wall Detector:**
  - `SpatialEngine` models every emitter with a 3D `FloatArray` SoA particle cloud (`N = 300` on phone, `N = 200` on watch) and an `O(N)` `12×12` spatial grid mode finder with elevation tiering (`Floor / Table / Ceiling`).
  - `DualBandWallAnalyzer` pairs `2.4 GHz` and `5/6 GHz` BSSIDs of the same physical router, subtracts free-space Friis delta, classifies obstacles (`LOS`, `Partition / Door`, `1 Solid Wall`, `Reinforced Concrete`), and adapts the path-loss exponent $n \in [2.0, 3.6]$.
  - `BodyShadowCalibrator` enables stationary 360° bearing estimation using torso microwave attenuation across 36 angular bins.
- **60/120 FPS Material 3 Radar, 120° MW2 Sonar & 3D/AR Viewfinder:**
  Switch between 360° radar, 120° sector sonar (with procedural 16-bit PCM WAV ping synthesis), full-screen `Immersive HUD` (with high-frequency IMU heading isolated strictly inside `DrawScope`), and a live `CameraX + ARCore 6DoF` AR viewfinder.
- **Close-Range Magnetic & Acoustic Pinpointer (`1–50 cm`):**
  Reads raw uncalibrated 3D magnetic flux (`TYPE_MAGNETIC_FIELD_UNCALIBRATED`) with vector `Tare` zeroing to locate hidden speakers, magnets, coils, and cameras, paired with a `48 kHz` Radix-2 FFT (`2.5–4.5 kHz` piezo & `17.5–22.0 kHz` ultrasonic windows) and `2048`-point dual-mic `GCC-PHAT` TDOA acoustic direction finder.
- **100% Standalone Wear OS Module (`:wear`):**
  Runs independently on the wrist (`com.google.android.wearable.standalone = true`) using the watch's own BLE, Wi-Fi (with `ConnectivityManager.requestNetwork` radio wake-up), IMU/PDR, magnetometer, and microphone. Features a full-bezel circular Material 3 UI, `CurvedLayout` telemetry, tactile `RotaryStepController` crown zoom (`2m / 5m / 15m / 30m`), wrist pinpointer chronograph, and an optional `Anchor 2-RX` mode (Wearable Data Layer + LAN UDP Multicast `239.255.77.88:47788`).
- **Wi-Fi Spectrum Analyzer, Clean-Air Baseline & Reporting:**
  Real-time `2.4 / 5 / 6 GHz` channel occupancy masks with cleanest-channel recommendation, one-tap stationary background suppression (`Baseline`), instant `EN / RU` UI switching without Activity restart, and `JSON / CSV` report export.

---

## Architecture

EtherScope is structured into three Gradle modules with zero duplicated DSP or spatial math:

| Module | Package | Role |
| :--- | :--- | :--- |
| **`:core`** | `com.etherscope.core` | Platform-independent zero-GC parsers (BLE, Wi-Fi IE, Open Drone ID), RPA fingerprinter, Kalman1D, `DualBandWallAnalyzer`, `SpatialEngine` 3D SoA, `BodyShadowCalibrator`, `AcousticDsp` (FFT + GCC-PHAT), WAV synthesizer, and `WearSyncCodec`. |
| **`:app`** | `com.etherscope` | Android smartphone terminal (Jetpack Compose Material 3, CameraX + ARCore 6DoF, Shizuku AIDL privileged scanner, dual-mic TDOA, Wi-Fi Spectrum, JSON/CSV export, Wearable/UDP `2-RX` bridge). |
| **`:wear`** | `com.etherscope.wear` | Standalone Wear OS smartwatch terminal (Wear Compose Material, polar bezel Watchface UI, `RotaryStepController`, watch BLE/Wi-Fi/IMU/Pinpointer drivers, optional `AnchorService` `2-RX` foreground service). |

<details>
<summary>View architectural block diagram</summary>

![EtherScope Three-Module Architecture](docs/images/fig1_architecture.png)

</details>

---

## Requirements

| Component | Minimum / Target | Notes |
| :--- | :--- | :--- |
| **Android Phone (`:app`)** | Android 12+ (`minSdk 31`, `targetSdk 35`) | Tested on **Google Pixel 10** (Android 16). ARCore & Shizuku (`>= 13.1`) are optional. |
| **Wear OS Watch (`:wear`)** | Wear OS 4/5+ (`minSdk 30`, `targetSdk 35`) | Tested on **Google Pixel Watch 4 (41mm)**. Fully standalone; phone not required. |
| **Permissions** | BLE / Wi-Fi / Fine Location / Activity Recognition | `CAMERA` and `RECORD_AUDIO` are requested strictly **on-demand** only when opening AR Cam or Acoustic Pinpointer. |

---

## Installation (GitHub Releases)

1. Open the [**Releases**](https://github.com/Nelukin86/EtherScope/releases) page and download the signed release APKs for your devices:
   - `app-release.apk` — Android smartphone (`:app`)
   - `wear-release.apk` — Wear OS smartwatch (`:wear`, optional / standalone)
   - `SHA256SUMS.txt` — SHA-256 verification checksums
2. *(Recommended)* Verify integrity before installing:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
3. Install on your **Android smartphone** (directly on device or via ADB):
   ```bash
   adb install -r app-release.apk
   ```
4. Install on your **Wear OS smartwatch** over Wireless Debugging ADB:
   ```bash
   adb connect <WATCH_IP>:<PORT>
   adb -s <WATCH_IP>:<PORT> install -r wear-release.apk
   ```
5. *(Optional — faster Wi-Fi refresh)* On the smartphone, enable **Turbo Scan (Shizuku)** inside Settings. Without Shizuku (or on the watch), you can disable the OS Wi-Fi scan throttle via ADB:
   ```bash
   adb shell cmd wifi set-scan-throttle-enabled false
   # For Wear OS watch:
   adb -s <WATCH_IP>:<PORT> shell cmd wifi set-scan-throttle-enabled false
   ```

> **Note on `2-RX` Cooperative Link:** Both official `app-release.apk` and `wear-release.apk` share `applicationId = "com.etherscope"` and are signed with the same release certificate so Google Wearable Data Layer messaging works seamlessly between phone and watch.

---

## Building from Source

### Prerequisites
- **JDK 17** (e.g., Eclipse Temurin 17)
- **Android SDK** with `compileSdk = 35` (`platforms;android-35` and `build-tools;35.0.0`)

### Clone, Test & Build
```bash
git clone https://github.com/Nelukin86/EtherScope.git
cd EtherScope

# Run all 28 JVM unit & benchmark tests across :core, :app, and :wear
./gradlew :core:test :app:testDebugUnitTest :wear:testDebugUnitTest

# Build R8-minified release APKs (falls back to debug keystore if no release keystore is configured)
./gradlew :app:assembleRelease :wear:assembleRelease
```

Compiled APKs are written to:
- `app/build/outputs/apk/release/app-release.apk`
- `wear/build/outputs/apk/release/wear-release.apk`

### Release Signing (Without Hardcoding Secrets)
Both `:app` and `:wear` automatically load a shared release keystore from either:
1. **Environment variables** (recommended for CI / GitHub Actions):
   `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`
2. **Local `keystore.properties`** (ignored by Git): copy [`keystore.properties.example`](keystore.properties.example) to `keystore.properties` and point `storeFile` to your `.jks` keystore.

If neither is present, Gradle safely falls back to the local `debug` signing config so contributors can build release binaries out of the box.

---

## Privacy & Responsible Use

- **100% Local Processing:** EtherScope contains no analytics, ads, trackers, or external cloud endpoints. All RF, magnetic, acoustic, and camera data stay strictly on-device.
- **Authorized Use Only:** This tool is designed for authorized wireless diagnostics, Wi-Fi channel planning, RF education, personal anti-stalking / tracker checks, and authorized security / TSCM inspections. Always comply with local radio-monitoring and privacy laws.

---

## License

Copyright (c) 2026 Nelukin86

Licensed under the **Apache License, Version 2.0** — see [LICENSE](LICENSE) and [NOTICE](NOTICE) for full terms and third-party component attributions.
