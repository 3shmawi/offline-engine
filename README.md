# offline-engine

An offline, cross-platform (Android + iOS) engine for nearby device-to-device communication. It needs no internet, servers or cloud backend.

Its first consumer is a **Cycling Intercom** app: group voice for up to 8 riders, with mixed Android and iPhone groups, Bluetooth headsets and the screen locked.

> **Status: evaluation complete — Stage 1 (connectivity spike) not started.**
> There is no engine code yet. Work proceeds stage by stage, and each stage needs approval before the next starts.

## Documents

| Document | What it is |
|---|---|
| [docs/assessment.md](docs/assessment.md) | Technical and product assessment: competition, feasibility, architecture, technology choices, roadmap, acceptance criteria |
| [docs/implementation-prompt.md](docs/implementation-prompt.md) | The stage-gated implementation brief for coding agents |
| [docs/flutter-kit-reuse.md](docs/flutter-kit-reuse.md) | What is taken from `flutter-project-kit`, and what isn't |
| [docs/adr/](docs/adr/) | Architecture Decision Records |
| [evidence/](evidence/) | Real-device test records. Platform claims without a record are **UNVERIFIED** |

## Platform and transport status

| Link | Transport | Status |
|---|---|---|
| Android ↔ Android | BLE L2CAP / Wi-Fi hotspot | UNVERIFIED |
| iPhone ↔ iPhone | BLE L2CAP / Network framework P2P | UNVERIFIED |
| Android ↔ iPhone | BLE L2CAP / Android local-only hotspot | UNVERIFIED |
| 8 mixed devices | chosen at Gate G1 | UNVERIFIED |
| Voice, headset, screen locked | — | UNVERIFIED |

## Planned layout

The directories below are created when their stage starts.

```
spikes/        Stage 1 native test apps (Kotlin, Swift) + measurement harness
spec/          wire protocol test vectors (Stage 2)
core/          shared protocol core (Stage 2; KMP or Rust, decided at Gate G2)
android/       Kotlin SDK: engine + voice
ios/           Swift Package: OfflineEngine + OfflineVoice
flutter/       offline_engine + offline_voice plugins, example app (Stage 4)
tools/harness/ metrics logging and analysis
```

The Cycling Intercom app lives in its own repository, generated with `flutter-project-kit`.
