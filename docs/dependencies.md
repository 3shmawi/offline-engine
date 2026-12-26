# Dependencies and toolchain

Checked 2026-11-28 unless noted otherwise. Allowed licences: MIT, BSD, Apache-2.0, ISC, zlib, public domain (see CLAUDE.md).

## Stage 1 spikes

| Component | Version | Licence | Used for | Notes |
|---|---|---|---|---|
| Android Gradle Plugin | 8.13.0 | Apache-2.0 | Android build | from Google Maven |
| Kotlin Android plugin | 2.2.21 | Apache-2.0 | Android build | |
| Gradle (wrapper) | 8.14.3 | Apache-2.0 | Android build | `gradlew` committed |
| Android SDK platform | 36 (compile/target), min 29 | Android SDK licence | Android build | min 29 = L2CAP CoC API (`createInsecureL2capChannel`) |
| androidx.core:core-ktx | 1.17.0 | Apache-2.0 | FileProvider for log sharing | only runtime dependency |
| junit | 4.13.2 | EPL-1.0 | **tests only** | not shipped. Approved by the owner on 2026-11-28 as a test-only exception (see CLAUDE.md rule 7) |
| org.json:json | 20250517 | Public domain ("JSON License" removed in 2023 releases) | **tests only** (reads test vectors) | not shipped |
| Swift toolchain | 6.2.1 (CI uses the runner's Xcode) | Apache-2.0 | iOS core tests | SpikeCore builds on Linux as well |
| XcodeGen | latest from Homebrew | MIT | generates the iOS project | not pinned yet — pin before Stage 2. Writes `CFBundleVersion` = "1" unless `project.yml` sets it (source at `1acdcef`, checked 2026-12-25) |
| Apple frameworks: CoreBluetooth, Network, NetworkExtension, AVFoundation, SwiftUI | iOS 16+ SDK | Apple SDK | iOS spike | `NEHotspotConfiguration` needs the Hotspot Configuration entitlement |
| Python 3 + pytest | 3.x / 8.4.2 | PSF / MIT | log analysis and its tests | no runtime dependencies |
| TestFlight upload | Xcode on `macos-latest` | Apple | `xcodebuild archive` / `-exportArchive` with `destination: upload` and API-key cloud signing (`-allowProvisioningUpdates -authenticationKey*`) | `docs/testflight.md`; same secret names as flutter-project-kit; `tool/setup_test_distribution.sh` uploads them from `~/.app-secrets/shared.env` (written fresh, not copied from the Kit) |
| `tool/ci/asc_profile.py` | stdlib + `cryptography` 46.0.3 | Apache-2.0 OR BSD-3-Clause | creates the App Store profile via the App Store Connect API (ES256 JWT); CI only | tests: `tool/ci/test_asc_profile.py` (fake API) |
| Play internal-testing upload | `r0adkll/upload-google-play` v1.1.5, pinned `e738b9dd8f2476ea806d921b64aacd24f34515a5` | MIT | `.github/workflows/play-internal.yml` | same pin as flutter-project-kit; `docs/play-internal.md` |
| GitHub Actions | pinned to commit SHAs (same pins as `flutter-project-kit` at `d78e6ac`) | MIT | CI | checkout v7.0.1, setup-java v6.1.0, upload-artifact v7.0.2. setup-java's default Gradle cache key hashes every Gradle file in the repository, so each build sets `cache-dependency-path` (source at the pinned SHA, checked 2026-12-25) |
| gitleaks (Docker) | v8.30.1 | MIT | CI secrets scan | |
| Ride simulator, Python packages | pinned in `tools/voice-bench/requirements.txt` | MIT, BSD, Apache-2.0 | `tools/voice-bench`, simulation only | not shipped. The `soundfile`, `av` and `soxr` wheels are or bundle LGPL libraries (libsndfile, FFmpeg, libsoxr). Approved by the owner on 2026-12-24 for the simulator only (rule 7) |
| Ride simulator, command line | ffmpeg from Ubuntu | LGPL/GPL | mSBC codec in the simulator | run as a separate program, not shipped. Approved by the owner on 2026-12-24 for the simulator only (rule 7) |
| Ride simulator, models and data | libopus 1.6.1 (BSD), GTCRN `502ebfa` (MIT), DPDFNet code `9bd9844` and weights `dd6818d` (Apache-2.0), Whisper small (MIT), RWTH Aachen wind (MIT); FLEURS, LibriSpeech and Zenodo 6687982 are CC BY 4.0 | see left | downloaded at run time by `setup.sh` | nothing committed; CC BY audio appears only in the workflow artifact, with attribution |
| `actions/cache`, `actions/download-artifact` | v6.1.0 pinned `55cc8345863c7cc4c66a329aec7e433d2d1c52a9`; v8.0.2 pinned `9000827ccba6bdab643e8b6fd33ac0654aef8333` | MIT | `.github/workflows/ride-simulator.yml` | checked 2026-12-24 |

## Stage 2

| Component | Version | Licence | Used for | Notes |
|---|---|---|---|---|
| Kotlin Multiplatform plugin | 2.2.21 | Apache-2.0 | shared core (`core/`) | targets: JVM (Linux + CI), iosArm64 + iosSimulatorArm64 (macOS only) |
| kotlinx-serialization-json | 1.9.0 | Apache-2.0 | **tests only**: reads `spec/vectors` in core JVM tests | not shipped |
| javax.crypto (JDK 11+ / Android API 28+) | platform | — | `JvmCrypto`: HMAC-SHA256, ChaCha20-Poly1305 | checked 2026-11-29: Android `Cipher` docs list `ChaCha20/Poly1305/NoPadding` from API 28 |
| Apple CryptoKit (`ChaChaPoly`, `HMAC<SHA256>`) + `SecRandomCopyBytes` | iOS 13+ | Apple SDK | `CryptoKitProvider` in `ios/OfflineEngine` (step 2.7); verified in CI on macOS and the iOS Simulator | Swift-only API: Kotlin/Native can't call it directly; CommonCrypto has no ChaCha20 |
| Python `cryptography` | 46.0.3 | Apache-2.0 OR BSD-3-Clause | wire protocol reference + vector generation (HKDF-SHA256, ChaCha20-Poly1305) | reference/tests only, not shipped |

## Stage 3

| Component | Version | Licence | Used for | Notes |
|---|---|---|---|---|
| libopus | 1.6.1 (2026-01-14), sha256 `6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1` | BSD-3-Clause | speech codec in `voice/`. **Will ship in the apps** | newest release on [opus-codec.org](https://opus-codec.org/downloads/), checked 2026-12-24. Downloaded by `voice/CMakeLists.txt` and `tools/voice-bench/setup.sh`, not committed |
| CMake | 3.22 or newer | BSD-3-Clause | builds `voice/` and its tests | the Android NDK build will use the same file |

## Stage 4

| Component | Version | Licence | Used for | Notes |
|---|---|---|---|---|
| Flutter | 3.47.8 in CI (framework `737ba8f`), minimum 3.47; Dart 3.13 | BSD-3-Clause | `flutter/` | same version as `flutter-project-kit` at `eeace85`. Tests also pass on 3.50.4, the newest stable. Checked 2026-12-25 |
| very_good_analysis | 11.0.0 | MIT | lints, development only | not shipped. The newest version that supports Dart 3.13 (11.1.0 needs 3.14). Checked 2026-12-25 |

## Platform APIs used, and the docs to check

| API | Where | Check before Stage 2 |
|---|---|---|
| `BluetoothAdapter.listenUsingInsecureL2capChannel`, `BluetoothDevice.createInsecureL2capChannel` | Android BLE | max simultaneous L2CAP channels per device; behaviour on Samsung and Xiaomi |
| `CBPeripheralManager.publishL2CAPChannel(withEncryption:)`, `CBPeripheral.openL2CAPChannel` | iOS BLE | background behaviour; how many channels iOS allows |
| `WifiManager.startLocalOnlyHotspot` | Android Wi-Fi host | maximum clients per device; SSID/passphrase change on every start |
| `WifiNetworkSpecifier` + `ConnectivityManager.requestNetwork` | Android Wi-Fi member | user approval dialog each time |
| `NEHotspotConfigurationManager.apply` | iOS Wi-Fi member | prompt behaviour; staying associated while locked with no internet |
| `WifiInfo.getRssi`, `getFrequency` through `NetworkCapabilities.getTransportInfo` | Android Wi-Fi member, range test | checked 2026-12-24 ([WifiInfo](https://developer.android.com/reference/android/net/wifi/WifiInfo)): needs a joined network, so a hotspot host can't use it. API 29–30 falls back to `WifiManager.getConnectionInfo` |
| `SoftApConfiguration.getChannels` | Android Wi-Fi host, range test | checked 2026-12-24 ([reference](https://developer.android.com/reference/android/net/wifi/SoftApConfiguration)): added in API 36. Earlier hosts can't tell their hotspot's band. API 36 can also choose it (`startLocalOnlyHotspotWithConfiguration`), not used yet |
| `NEHotspotNetwork.fetchCurrent` → `signalStrength` | not used | checked 2026-12-24: iOS apps can't measure the Wi-Fi signal. Apple [documents](https://developer.apple.com/documentation/networkextension/nehotspotnetwork/signalstrength) a 0–1 value, but developers report it is [always 0](https://developer.apple.com/forums/thread/733598) outside Hotspot Helper apps (search summary only; the thread was not opened), and it needs one more entitlement |
| `ToneGenerator` on `STREAM_ALARM` | Android range test beep while locked | checked 2026-12-24: from Android 17, [background sound](https://developer.android.com/about/versions/17/changes/bg-audio) needs a foreground service; the test runs in one |
| `AVAudioPlayer` | iOS range test beep while locked | plays in the audio session that already keeps the app running |
| `AVAudioSession` `.playAndRecord` / `.voiceChat` / `.allowBluetoothHFP` | iOS audio load | the iOS 26 SDK renamed `.allowBluetooth` to `.allowBluetoothHFP` (same option, available back to iOS 8) |
| `AudioManager.setCommunicationDevice` | Android audio load | API 31+; API 29–30 falls back to `startBluetoothSco` |

### Hosting and searching at the same time (checked 2026-12-25, ADR 0008)

| API | Where | Result |
|---|---|---|
| `CBPeripheralManager.startAdvertising(_:)` | iOS host | local name and service UUIDs only, no service data; in the background only iOS devices that scan for the UUID can find it |
| `CBCentralManager.scanForPeripherals(withServices:options:)` | iOS member and host | in the background only for named service UUIDs, with the `bluetooth-central` mode |
| `BluetoothLeScanner`, `ScanSettings` | Android member and host | AOSP main branch: 5 starts per 30 s, slowed down after 10 min; low-power mode enforced in the background |
| `BluetoothAdapter.isMultipleAdvertisementSupported` | Android host | API 21; says nothing about scanning at the same time. UNVERIFIED |
| `WifiManager.isStaApConcurrencySupported` | Android hotspot host | API 30; whether it can join another network while its hotspot runs |
