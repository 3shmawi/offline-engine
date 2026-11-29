# Stage 2 plan — rooms, protocol, security

- **Branch:** `stage/2-rooms-protocol`
- **Started:** 2026-11-28, by owner decision (ADR 0002). Gates G1/G2 are still open.
- **Exit:** gate G3 (below). It can't be reached before G1/G2 pass.

## Steps

| # | Step | Depends on | Status |
|---|---|---|---|
| 2.1 | Wire protocol spec v2 (`docs/wire-protocol.md`) | — | **draft 0.2** (control ordering, duplicates, flow control, join retries) |
| 2.2 | Python reference and conformance vectors (`spec/`) | 2.1 | **done** (31 tests; keys, frames, control messages, replay window) |
| 2.3 | Shared-core technology (ADR 0003: KMP) | owner confirmation | **done**: accepted 2026-11-29 |
| 2.4 | Core part 1: frame codec, key schedule, AEAD, replay window; passes `spec/vectors` on JVM | 2.3 | **done**: 10 tests incl. RFC 5869/8439 vectors |
| 2.5 | Core part 2: reliability (ACK/retransmit), control messages, join | 2.4 | **done**: control codec, RetransmitQueue (64-frame window), AckBatcher, InOrderBuffer, Receiver pipeline, JoinClient/JoinServer; 38 core tests |
| 2.6 | Core part 3: room and roster state machine, host succession; loopback and impairment simulator (loss, jitter, reorder) with 8 simulated members | 2.5 | — |
| 2.7 | iOS build of the core (XCFramework) + Swift CryptoKit provider pass the same vectors in CI (macOS) | 2.4 | — |
| 2.8 | Transport choice ADR from Stage 1 evidence | **G1/G2 evidence** | blocked on device tests |
| 2.9 | Production transport adapters (promoted from the spikes) behind `Link`; encrypted hotspot credentials | 2.8 | blocked |
| 2.10 | Native demo apps: create/join by QR, roster, events, reconnect, host failover, on 8 mixed devices | 2.6, 2.9 | blocked |
| 2.11 | Stage 2 report and gate G3 | all | — |

## Gate G3 (from `docs/implementation-prompt.md`)

- Core unit tests and conformance vectors pass on JVM and iOS in CI.
- The impairment simulator shows reliable channels deliver everything, in order, at 10 % loss and 100 ms jitter. Join completes at 20 % loss.
- On real devices: create, join, events, leave, reconnect and host failover across 8 mixed devices, with evidence records (T4, T11 under the real protocol).
