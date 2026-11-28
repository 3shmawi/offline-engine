# ADR 0001 — Native-first engine, star topology, invite-based rooms

- **Status:** Accepted (evaluation stage). Revisit at Gates G1 and G2.
- **Date:** 2026-11-28

## Context

We need offline group communication, including real-time voice, between Android and iOS devices. The assessment (`docs/assessment.md`) found:
- Only BLE, an Android-hosted local-only Wi-Fi hotspot, and (eventually) Wi-Fi Aware connect iPhone and Android without internet.
- iOS background rules forbid starting the microphone from the background.
- No existing SDK or Flutter package provides cross-platform offline voice.

## Decision

1. **Native-first.** Transports and audio are written in Kotlin and Swift (with C libopus). Flutter is a thin binding (Pigeon) over the native SDKs. Audio and packets never pass through Dart.
2. **Star topology with a host** for up to 8 participants. An Android host is preferred in mixed groups. Host succession uses an ordered successor list. No mesh until a measurement shows a benefit.
3. **Invite-based rooms.** A QR or short code carries the room ID, a pre-shared key and transport hints. There are no open discovery lists.
4. **Voice is a separate package** on top of the engine's unreliable `voice` channel. It runs as one continuous audio session, and switching between Open Mic and PTT only changes a gate.
5. **Transport for mixed groups is undecided.** Stage 1 tests BLE L2CAP and the Android-hotspot + UDP path. The result is recorded as ADR 0002.

## Consequences

- We maintain two native code bases. A shared protocol core (KMP or Rust) is decided at Gate G2 (ADR 0003).
- Android cannot rediscover a backgrounded iPhone host. This is documented as a known limitation, and is why Android hosts are preferred.
- Native apps can use the engine without Flutter.
