# offline-engine

An offline, cross-platform (Android + iOS) engine for nearby device-to-device communication. It needs no internet, servers or cloud backend.

Its first consumer is a **Cycling Intercom** app: group voice for up to 8 riders, with mixed Android and iPhone groups, Bluetooth headsets and the screen locked.

> **Status:** Stage 1 tools are merged and device tests are pending ([report](docs/stage-1-report.md)). Stage 2 (protocol, rooms, security) has started on the transport-independent work ([plan](docs/stage-2-plan.md), [wire protocol](docs/wire-protocol.md)). Stage 3 (voice) has started on the part that needs no phone ([plan](docs/stage-3-plan.md)). Stage 4 has started with the Flutter API and a fake engine, so apps can be built now ([plan](docs/stage-4-plan.md), [guide](flutter/README.md)).
> The protocol core and the voice library exist and are tested on a computer. Nothing connects them to a microphone or a radio yet. Work proceeds stage by stage, and each stage needs approval before the next starts.

## Documents

| Document | What it is |
|---|---|
| [docs/assessment.md](docs/assessment.md) | Technical and product assessment: competition, feasibility, architecture, technology choices, roadmap, acceptance criteria |
| [docs/implementation-prompt.md](docs/implementation-prompt.md) | The stage-gated implementation brief for coding agents |
| [docs/flutter-kit-reuse.md](docs/flutter-kit-reuse.md) | What is taken from `flutter-project-kit`, and what isn't |
| [docs/adr/](docs/adr/) | Architecture Decision Records |
| [spikes/](spikes/) | Stage 1 native test apps (Android, iPhone) and probe protocol |
| [docs/wire-protocol.md](docs/wire-protocol.md) | Engine wire protocol v2 (draft) — vectors in [spec/](spec/) |
| [docs/stage-2-plan.md](docs/stage-2-plan.md) | Stage 2 steps and gate G3 |
| [docs/stage-3-plan.md](docs/stage-3-plan.md) | Stage 3 (voice) steps and what is done |
| [docs/stage-4-plan.md](docs/stage-4-plan.md) | Stage 4 (Flutter SDK) steps and what is done |
| [flutter/README.md](flutter/README.md) | **Use the engine in a Flutter app:** the API and a fake engine |
| [docs/research/2026-12-23-voice-quality.ar.md](docs/research/2026-12-23-voice-quality.ar.md) | Voice quality research in Egyptian Arabic: likely causes, ranked solutions, delay budget, test plan. |
| [tools/voice-bench/](tools/voice-bench/) | Ride simulator (wind, distance, pocket, group size, delay) and voice bench. Simulation, not evidence |
| [docs/testing.md](docs/testing.md) | Stage 1 field test plan (gates G1, G2) |
| [docs/dependencies.md](docs/dependencies.md) | Toolchain, libraries and licences |
| [docs/prior-art-ble-anti-theft.md](docs/prior-art-ble-anti-theft.md) | What was (and wasn't) reusable from `ble_anti_theft` |
| [evidence/](evidence/) | Real-device test records. Platform claims without a record are **UNVERIFIED** |

## Platform and transport status

| Link | Transport | Status |
|---|---|---|
| Android ↔ Android | BLE L2CAP / Wi-Fi hotspot | UNVERIFIED |
| iPhone ↔ iPhone | BLE L2CAP / Network framework P2P | UNVERIFIED |
| Android ↔ iPhone | BLE L2CAP / Android local-only hotspot | **BLE link verified** (2026-12-09); voice load one way pending a fix; Wi-Fi UNVERIFIED |
| 8 mixed devices | chosen at Gate G1 | UNVERIFIED |
| Voice, headset, screen locked | — | UNVERIFIED |

## Layout

| Path | What |
|---|---|
| `spikes/` | Stage 1 native test apps (Android, iPhone) |
| `spec/` | Wire protocol v2 reference (Python) and conformance vectors |
| `core/` | Shared protocol core, Kotlin Multiplatform (ADR 0003): JVM/Android + iOS/macOS XCFramework |
| `voice/` | Voice path in C (ADR 0005): Opus, packets with backup copies, delay buffer, mixer. For Android, iOS and the simulator |
| `ios/OfflineEngine/` | Swift package around the core, with the CryptoKit provider |
| `flutter/` | Dart API, a fake engine and an example app (ADR 0006). Not connected to the real engine yet |
| `tools/harness/` | Log analysis for device tests |

## Planned layout

The directories below are created when their stage starts.

```
android/       Kotlin SDK: engine + microphone, speaker and headset code around voice/
ios/           Swift Package: the same for iOS
flutter/       native bindings for offline_engine and offline_voice
tools/harness/ metrics logging and analysis
```

The Cycling Intercom app lives in its own repository, generated with `flutter-project-kit`.
