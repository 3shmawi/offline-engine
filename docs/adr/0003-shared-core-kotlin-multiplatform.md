# ADR 0003 — Shared protocol core in Kotlin Multiplatform

- **Status:** ACCEPTED by the owner, 2026-11-29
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

## Decision

Use **Kotlin Multiplatform** for the shared core (`core/`), with targets:
- JVM, for fast unit tests (runs in this cloud environment and in CI on Linux)
- Android
- iOS (arm64 and simulator)

- **Crypto is injected, not implemented.** The core defines a small `CryptoProvider` interface: HMAC-SHA256, plus ChaCha20-Poly1305 seal/open. HKDF is built on the HMAC in common code.
  - **JVM/Android:** `javax.crypto` (`ChaCha20-Poly1305`, Android API 28+; our minimum is 29), shipped in the core.
  - **iOS:** CryptoKit is Swift-only, so Kotlin/Native can't call it, and CommonCrypto has no ChaCha20 (checked 2026-11-29). The iOS SDK therefore implements `CryptoProvider` in Swift with CryptoKit `ChaChaPoly` and `HMAC<SHA256>` and passes it in. The core sees it through the exported Objective-C protocol.
  - **No third-party crypto, no hand-written ciphers.** Fallback if needed: `cryptography-kotlin` (Apache-2.0, has a CryptoKit provider) or libsodium (ISC).
- The conformance vectors in `spec/vectors/` are the contract. The core must pass all of them on the JVM in CI, and through the Swift CryptoKit provider on iOS (step 2.7).
- iOS Kotlin/Native targets build only on macOS. On Linux (this cloud environment) the build declares the JVM target only.

## Consequences

- Kotlin is the language of the Android SDK and of the shared logic. Swift stays for the iOS transports and audio only. Nobody needs to learn Rust.
- The iOS SDK wraps the KMP framework behind a small Swift API (Stage 2 native demo, Stage 4 Flutter plugin).
