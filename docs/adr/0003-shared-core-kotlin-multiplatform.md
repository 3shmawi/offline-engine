# ADR 0003 — Shared protocol core in Kotlin Multiplatform

- **Status:** PROPOSED. Needs owner confirmation before core code is written.
- **Date:** 2026-11-28

## Context

The protocol core is the same on every platform:
- frame codec
- key schedule and AEAD
- replay window
- reliability (ACK and retransmit)
- room and roster state machine
- host succession

Writing it twice (Kotlin + Swift) means two implementations to keep in sync. The assessment named Kotlin Multiplatform (KMP) and Rust + UniFFI as candidates and deferred the choice to Stage 2.

Constraints:
- **The real-time data plane stays out of the shared core.** Audio capture and playback, Opus, jitter buffer and mixer stay platform-native (C/Swift/Kotlin), so a garbage collector or FFI cost never touches 20 ms voice deadlines.
- The core only handles small frames, about 50–400 per second on a host. GC and FFI costs there are negligible.
- The team works in Flutter/Dart. The Stage 1 spikes are already Kotlin and Swift, and the Android side is native Kotlin either way.
- Consumers: an Android Kotlin SDK, an iOS Swift SDK, and a Flutter plugin on top of both (Stage 4).

## Options

| | Kotlin Multiplatform | Rust + UniFFI | Two native copies |
|---|---|---|---|
| Android integration | Native: the same language as the Android SDK | JNI via UniFFI-generated Kotlin | Native |
| iOS integration | XCFramework; Swift sees Objective-C-style API (better with SKIE) | XCFramework; UniFFI-generated Swift | Native |
| Languages for the team to learn | Kotlin (already needed for Android) | Rust (new) **plus** Kotlin and Swift | Kotlin and Swift |
| Crypto | Platform crypto through `expect/actual` (javax.crypto / CryptoKit), or libsodium | RustCrypto (audited crates), the same everywhere | Two crypto integrations |
| Build and CI | Gradle; iOS framework needs a macOS runner | cargo + cross toolchains; macOS for iOS | Gradle + SwiftPM |
| Risk | Kotlin/Native on iOS: binary size (+~2–4 MB) and debugging | Higher learning cost; FFI boundary on both platforms | Drift between implementations, double test effort |

## Decision (proposed)

Use **Kotlin Multiplatform** for the shared core (`core/`), with targets:
- JVM, for fast unit tests (runs in this cloud environment and in CI on Linux)
- Android
- iOS (arm64 and simulator)

- AEAD and HKDF use platform crypto through `expect/actual`: `javax.crypto` ChaCha20-Poly1305 (Android API 28+) and CryptoKit. That keeps third-party crypto out.
- **Fallback:** libsodium, if a platform gap appears.
- The conformance vectors in `spec/vectors/` are the contract. The core must pass all of them on JVM and iOS in CI.

## Consequences

- Kotlin is the language of the Android SDK and of the shared logic. Swift stays for the iOS transports and audio only. Nobody needs to learn Rust.
- The iOS SDK wraps the KMP framework behind a small Swift API (Stage 2 native demo, Stage 4 Flutter plugin).
- **If the owner prefers Rust**, the spec and vectors don't change. Only `core/` would be written in Rust.
