# ADR 0002 — Start Stage 2 before gates G1/G2 have passed

- **Status:** Accepted by the owner, 2026-11-28
- **Context date:** 2026-11-28

## Context

- Stage 1's tools are finished and merged: the native spike apps (with the one-tap quick test), the analysis harness and CI.
- No device test has run yet, so gates G1 (Android ↔ iPhone link, locked, with headsets) and G2 (8 devices) are **open**.
- The owner asked to start Stage 2 now.

## Decision

Start Stage 2 in parallel with Stage 1 device testing, limited to the work that does **not** depend on the gate results:

| Starts now (transport-independent) | Waits for G1/G2 evidence |
|---|---|
| Wire protocol spec v2 and conformance test vectors | Choosing BLE vs Wi-Fi hotspot for mixed groups (ADR to follow) |
| Room and roster state machine, host succession logic | Production transport adapters |
| Security: PSK join, per-sender AEAD, replay window | Tuning timeouts and retransmission to measured RTT/loss |
| Reliability layer (selective ACK, retransmit) for reliable channels | 8-device native demo on real phones |
| Loopback and impairment tests (loss, jitter, reordering) | |
| Shared-core technology choice (ADR 0003) | |

## Consequences

- **Risk accepted by the owner:** if G1 fails (NO-GO), the Stage 2 effort spent until then is lost. That is roughly the protocol spec and core, a few weeks of work at most.
- The spec keeps every transport assumption behind the `Link` interface (datagrams with an MTU), so it holds whichever transport wins.
- Stage 1 stays open. `docs/stage-1-report.md` is completed when device evidence arrives. Stage 2 can't finish (gate G3) before G1/G2 have passed.
