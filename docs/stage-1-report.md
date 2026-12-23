# Stage 1 report — connectivity spike

**Status: OPEN.** The tools are done; device evidence is pending. Updated 2026-12-23.

## Done

| Item | Where | Verified by |
|---|---|---|
| Probe protocol and shared test vectors | `spikes/PROTOCOL.md`, `spikes/test-vectors/` | Kotlin, Swift and Python tests on the same vectors |
| Android spike app: BLE L2CAP host/member, local-only hotspot + UDP host/member, headset load, foreground service, quick test | `spikes/android-spike/` | 33 unit tests, lint, APK build in CI |
| iOS spike app: BLE L2CAP host/member, Wi-Fi member, audio session, quick test | `spikes/ios-spike/` | 27 SpikeCore tests; app compiles in CI (simulator) |
| Log analysis (PASS/FAIL against T5) | `tools/harness/analyze.py` | 5 tests in CI |
| Field test plan, including a 10-minute quick test | `docs/testing.md` | — |

## Gates

| Gate | Tests | Status | Evidence |
|---|---|---|---|
| G1 — cross-platform link | T1, T2, T3, T5 (locked, headset, 30 min) | **in progress**: Android↔iPhone BLE link **established**; desk quality met on Wi-Fi and BLE at 50 packets/s; BLE held for 12 min with both phones locked; T5 itself not run | [2026-12-09 quick BLE 1](../evidence/stage-1/2026-12-09-quick-ble-1.md), [2026-12-23 quick 1](../evidence/stage-1/2026-12-23-quick-1.md), [2026-12-23 BLE 2](../evidence/stage-1/2026-12-23-ble-2.md) |
| G2 — 8 devices | T4, T11 | **not run** | — |

**Verified on real phones** (OPPO CPH2565, Android 15, host ↔ iPhone 13, iOS 27.2, member; desk):
- **Wi-Fi hotspot + UDP** carries voice-like load both ways for ~2.5 min: RTT p50 ~5 ms, loss < 0.5 %. Joining took 12.7 s (target 10 s).
- **BLE L2CAP** carries 70 B × 50/s both ways for 3 min: RTT p50 84 ms, p95 < 150 ms, no loss. This needs the 40 ms write batching.
- **BLE L2CAP, both phones locked** for 11 min 49 s: no loss, no disconnect, RTT p50 81–85 ms (Android 50 packets/s, iPhone 25 larger packets/s).

**Not yet:** 30-minute locked runs, headsets, 8 devices, range.

## Decisions taken while open

- **ADR 0002:** the owner chose to start Stage 2's transport-independent work before G1/G2 (risk accepted).

## Still to do

1. Step 2 (30 min locked at 10 m, without and with headsets) → gate G1.
2. Step 3 (8 devices) → gate G2.
3. Write the transport choice ADR from the results, and complete this report.
