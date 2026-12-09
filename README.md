# FujiTransfer

Pure Kotlin + Jetpack Compose Android (12+ / API 31+) photo transfer app for Fujifilm X/GFX cameras over **BLE + Wi-Fi (PTP/IP)** and **USB-C (PTP)**.

## Key Stability & Feature Design
- **Read-only by construction:** `ReadOnlyPtpFirewall` and `ReadOnlyGattFirewall` enforce deny-by-default allowlists so destructive PTP/GATT operations cannot be emitted.
- **Basic & 1.30+ Secure BLE:** `BleAdvertisementParser` detects `0x04D8` manufacturer payloads (`0x02` legacy 4-byte token vs `0x01` Secure LE bonding + `f557d96b` status echo + WPA2 passphrase).
- **Resilient Wi-Fi & USB-C PTP:** Uses `WifiNetworkSpecifier` + `Network.socketFactory` inside a `connectedDevice` Foreground Service, retries `0x2019` busy responses, primes handles (`GetObjectInfo` before `GetThumb`/`GetPartialObject`), falls back to `GetObjectInfo` when `GetObjectPropValue` is unsupported, and probes EXIF headers when `DateCreated` returns a placeholder.
- **Crash-safe resumable queue:** Room-persisted `.part` downloads resume on 512-byte boundaries, validate JPEG/RAF/MOV headers + SHA-256, and publish atomically via MediaStore.
- **JPEG + RAF pair grouping & Film Simulation filter:** `MediaPairGrouper` collapses paired frames (`JPG+RAW`) and `FujiMakerNoteParser` decodes `0x927C` (`0x1401` / `0x1003`) film simulations.

## Build & Test (Requires JDK 17 + Android SDK 35 + Gradle 8.13)
```bash
cd fuji-transfer
gradle :core-protocol:test
gradle :data-transfer:testDebugUnitTest :feature-gallery:testDebugUnitTest :app:testDebugUnitTest
gradle :app:assembleDebug
```
CI is also configured in `.github/workflows/android-ci.yml`.
