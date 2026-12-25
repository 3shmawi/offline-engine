# ADR 0005 — One C library for the voice path

- **Status:** Proposed; for the owner's review in the Stage 3 PR
- **Date:** 2026-12-24

## Context

The voice path between the microphone and the room is timing-critical and hard to get right: packets, a delay buffer, concealment, mixing. ADR 0003 keeps it out of the shared Kotlin core and leaves "C/Swift/Kotlin" open. Three questions follow: which language, what goes on the air, and which settings.

## Decision

1. **Portable C11 in `voice/`, one copy for Android, iOS and the simulator.** libopus is C already, C has no garbage collector to stop an audio thread, and both platforms can call it (JNI, Swift). Two copies in Kotlin and Swift would have to be tuned and tested twice.
   - The library knows nothing about microphones, radios, rooms or encryption. It turns 20 ms of sound into bytes and back.
   - The network thread and the audio thread meet in a lock-free queue. Only the `*_new` functions allocate.
2. **The voice payload of `docs/wire-protocol.md` §9.** 3 bytes per packet plus 1 per frame. The frame number counts the sender's clock, so no timestamp is needed.
3. **Backup copies instead of Opus in-band FEC.** At 12–16 kbps libopus 1.6.1 never adds in-band FEC (report, section 5). Repeating the 3 frames before each frame costs bytes, which Wi-Fi has to spare, and needs no extra waiting when the next packet arrives. Bluetooth has neither the bytes nor lost packets: L2CAP repeats by itself, so loss shows up as delay.
4. **Old audio is dropped before it is sent.** A Bluetooth stall would otherwise turn into a queue that everyone hears late. Limit: 150 ms.
5. **A late frame is waited for, not skipped.** While a frame is missing and nothing newer has arrived, the listener stretches the sound by 10 ms at a time, up to a total delay of 140 ms in the buffer. Once a newer frame is here, the missing one is lost and is concealed at once. The delay then comes back down slowly.
   - Reason: Bluetooth repeats lost data by itself, so a missing frame is nearly always late, not gone.
   - Simulated speech over hard Bluetooth links (24 sentences × 3 situations, Whisper): 80.3 % of words understood when skipping, 83.4 % when waiting (paired Wilcoxon, p = 0.002). Sound quality (PLCMOS, 1–5) 2.95 → 3.12.
   - Fewer, slower corrections sounded better than quick ones (p = 0.001).
6. **Constant bitrate,** so that sealed packets give nothing away about the speech.
7. **Settings per link live in one place,** `ov_defaults` in `voice/src/packet.c`. The simulator reads them from there and `tools/voice-bench/tune.py` searches for better ones. They are simulation results and wait for the first device test.

## Consequences

- C needs care with memory. The tests run under AddressSanitizer, UndefinedBehaviorSanitizer and ThreadSanitizer in CI, and feed the receiver random packets.
- Neural concealment (Opus deep PLC) is used if libopus was built with it. The simulator builds it in. Whether phones ship it is open: it adds a few MB, and it did not raise the share of understood words in our test (`tools/voice-bench/README.md`). The tests pass with and without it.
- `voice/` replaces the `OfflineVoice` audio core planned separately for `android/` and `ios/`. Those folders keep only the microphone, speaker and headset code.
- Alternatives rejected: WebRTC NetEq (large, and built around RTP), Kotlin/Native on the audio thread (garbage collector, ADR 0003), one implementation per platform (double work).
