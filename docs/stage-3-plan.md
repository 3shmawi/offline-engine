# Stage 3 plan — Voice

- **Branch:** `stage/3-voice`. Started 2026-12-24 by owner decision, before gates G1–G3 (ADR 0004).
- **Goal (gate G4):** live group voice, clear and stable, with the screen locked and Bluetooth headsets. Criteria: T6–T10, T12 and T14 under "POC Acceptance Criteria" in `docs/assessment.md`.

| Step | What | Needs a phone | State |
|---|---|---|---|
| 3.1 | Voice packet format and vectors (`docs/wire-protocol.md` §9) | no | done |
| 3.2 | `voice/`: Opus, backup copies, dropping old audio, delay buffer, concealment, mixer with limiter (ADR 0005) | no | done, tested on a computer only |
| 3.3 | Ride simulator runs that code instead of a model of it | no | done |
| 3.4 | Range test button in the test apps: lost voice and delay at each stop, plus Wi-Fi signal and band where the phone can read them ([docs/testing.md](testing.md)). The load of the wind filter is not measured yet | to use it | built, tested on a computer only; the walk is pending |
| 3.5 | A walk with two phones at 10, 30 and 50 m; choose the link | yes | open |
| 3.6 | Microphone, speaker and headset code on Android and iOS around `voice/` | yes | after 3.5 |
| 3.7 | Voice detection for Open Mic, push-to-talk, optional wind filter (DPDFNet) | partly | after 3.6 |
| 3.8 | Host: limit on how many speakers it forwards at once | 3 phones | after 3.5 |
| 3.9 | Mouth-to-ear delay measured on real phones; gate G4 report | yes | open |

**Not in the code yet:** anything that touches a microphone, a speaker or a radio. `voice/` has never run on a phone.
