# ADR 0004 — Start Stage 3 before gates G1–G3 have passed

- **Status:** Accepted by the owner, 2026-12-24
- **Context date:** 2026-12-24

## Context

- G1 (link, locked, headsets), G2 (8 phones) and G3 (rooms and protocol) are open. They need phones and a walk outdoors.
- The voice research and the ride simulator (`tools/voice-bench/`) settled the choices that do not depend on a phone, but the simulator tested a Python model of our voice code, not the code itself.
- The owner asked to start the voice code now.

## Decision

Start Stage 3 on `stage/3-voice`, limited to work that does not depend on gate results:

| Starts now | Waits for device evidence |
|---|---|
| Voice packet format, with vectors | Choosing Wi-Fi or Bluetooth for voice |
| Opus, backup copies, delay buffer, concealment, mixer with limiter | Final delay and bitrate settings per link |
| Dropping old audio before it is sent | How many speakers the host forwards at once |
| Running that code in the ride simulator | Microphone, speaker and headset code on each platform |
| | Voice detection (VAD), wind filter, echo cancellation |

## Consequences

- **Risk accepted by the owner:** if the gates show that neither link can carry voice, this work is lost. If they change the link choice, only settings change.
- Simulator results are not evidence (CLAUDE.md rule 2). Every "works on X ↔ Y" claim stays UNVERIFIED.
- Stage 3 cannot finish (gate G4) before G1–G3 have passed.
