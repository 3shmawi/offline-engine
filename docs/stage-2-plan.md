# Stage 2 plan — rooms, protocol, security

- **Branch:** `stage/2-rooms-protocol`
- **Started:** 2026-11-28, by owner decision (ADR 0002). Gates G1/G2 are still open.
- **Exit:** gate G3 (below). It can't be reached before G1/G2 pass.

## Steps

| # | Step | Depends on | Status |
|---|---|---|---|
| 2.1 | Wire protocol spec v2 (`docs/wire-protocol.md`) | — | **draft 0.6**: 0.2 control ordering, duplicates, flow control; 0.3 rejoin and succession; 0.4 fixes found by simulation; 0.5 voice payload; 0.6 two hosts of one room (ADR 0008) |
| 2.2 | Python reference and conformance vectors (`spec/`) | 2.1 | **done** (33 tests; keys, frames, control messages incl. rejoin, replay window 1024) |
| 2.3 | Shared-core technology (ADR 0003: KMP) | owner confirmation | **done**: accepted 2026-11-29 |
| 2.4 | Core part 1: frame codec, key schedule, AEAD, replay window; passes `spec/vectors` on JVM | 2.3 | **done**: 10 tests incl. RFC 5869/8439 vectors |
| 2.5 | Core part 2: reliability (ACK/retransmit), control messages, join | 2.4 | **done**: control codec, RetransmitQueue (64-frame window), AckBatcher, InOrderBuffer, Receiver pipeline, JoinClient/JoinServer; 38 core tests |
| 2.6 | Core part 3: room and roster state machine, host succession; loopback and impairment simulator (loss, jitter, reorder) with 8 simulated members | 2.5 | **done**: `Room` + `SimNetwork`; 62 core tests incl. soak over 35 seeds (100/100 in development) |
| 2.7 | iOS build of the core (XCFramework) + Swift CryptoKit provider pass the same vectors in CI (macOS) | 2.4 | **done**: Kotlin/Native tests on the iOS Simulator + macOS; Swift SDK (`ios/OfflineEngine`, CryptoKit provider) passes 6 tests on macOS **and** the iOS Simulator: vectors, RFC 8439, host + member room |
| 2.8 | Transport choice ADR from Stage 1 evidence | **G1/G2 evidence** | blocked on device tests |
| 2.9 | Production transport adapters (promoted from the spikes) behind `Link`; encrypted hotspot credentials | 2.8 | blocked |
| 2.10 | Native demo apps: create/join by QR, roster, events, reconnect, host failover, on 8 mixed devices | 2.6, 2.9 | blocked |
| 2.11 | Stage 2 report and gate G3 | all | — |

## What the 2.6 simulation found (and fixed in draft 0.4)

| Problem | Effect | Fix |
|---|---|---|
| Replay window of 64 | Late retransmissions judged "old", ACKed and silently lost | Window 1024; too-old frames are not ACKed |
| Give-up after 5 transmissions | Healthy links dropped at 10 % loss, cascading | Backoff capped at 2 s, give-up after 10 s |
| Ordering started at relSeq 1 | Late joiners never received reliable data | `nextRelSeq` per member in the roster sets baselines |
| First-frame baseline | Each sender's first message lost when reordered | Roster baselines; 300 ms settle as fallback only |
| Rejoin gave a new id | Member identity changed after a link drop | Any free former id is given back |
| UnACKed frames died with a link | Permanent gaps for everyone | Carry-over to the new link (member and host side) |
| Roster version kept across hosts | Stale rosters after failover | Versions reset per host on JOIN_ACK |
| Gap skip at 5 s | Skipped frames still being retried | 11 s, longer than the 10 s give-up; buffer 256 |

## Split rooms (draft 0.6, 2026-12-25)

- **Problem:** a phone out of range for more than about 3 s became the host of an empty room, and the two hosts never met again. This broke T11 in the simulator.
- **Fix:** hosts look for each other, one joins the other, and everyone keeps their member id. Rules in `docs/wire-protocol.md` §6.3, reasons and numbers in ADR 0008.
- **Tests:** `RoomDropoutTest` (2, 4 and 8 phones; host and every member away for 2, 5, 10 and 30 s; with and without loss) and `RoomSplitTest` (groups that split and meet, message order, ids, capacity, 400 random runs). `SimNetwork` can take phones out of range (`Node.away`, `Node.zone`).
- **For step 2.9 on real phones:** hosting and scanning at the same time is UNVERIFIED. An iPhone host can't advertise the roomTag.

## Gate G3 (from `docs/implementation-prompt.md`)

- Core unit tests and conformance vectors pass on JVM and iOS in CI.
- The impairment simulator shows reliable channels deliver everything, in order, at 10 % loss and 100 ms jitter. Join completes at 20 % loss.
- On real devices: create, join, events, leave, reconnect and host failover across 8 mixed devices, with evidence records (T4, T11 under the real protocol).
