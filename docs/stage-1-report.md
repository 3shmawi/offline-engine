# Stage 1 report — connectivity spike

**Status: OPEN.** The tools are done; device evidence is pending. Updated 2026-12-23.

## Done

| Item | Where | Verified by |
|---|---|---|
| Probe protocol and shared test vectors | `spikes/PROTOCOL.md`, `spikes/test-vectors/` | Kotlin, Swift and Python tests on the same vectors |
| Android spike app: BLE L2CAP host/member, local-only hotspot + UDP host/member, headset load, foreground service, quick test | `spikes/android-spike/` | 31 unit tests, lint, APK build in CI |
| iOS spike app: BLE L2CAP host/member, Wi-Fi member, audio session, quick test | `spikes/ios-spike/` | 25 SpikeCore tests; app compiles in CI (simulator) |
| Log analysis (PASS/FAIL against T5) | `tools/harness/analyze.py` | 5 tests in CI |
| Field test plan, including a 10-minute quick test | `docs/testing.md` | — |

## Gates

| Gate | Tests | Status | Evidence |
|---|---|---|---|
| G1 — cross-platform link | T1, T2, T3, T5 (locked, headset, 30 min) | **in progress**: Android↔iPhone BLE link **established**; desk quality met on Wi-Fi (50 packets/s) and BLE (25 packets/s); BLE at 50 packets/s **fails**, second fix pending re-test; T5 itself not run | [2026-12-09 quick BLE 1](../evidence/stage-1/2026-12-09-quick-ble-1.md), [2026-12-23 quick 1](../evidence/stage-1/2026-12-23-quick-1.md) |
| G2 — 8 devices | T4, T11 | **not run** | — |

**Verified on real phones** (OPPO CPH2565, Android 15, host ↔ iPhone 13, iOS 27.2, member; desk, ~2.5 min):
- **Wi-Fi hotspot + UDP** carries voice-like load both ways: RTT p50 ~5 ms, loss < 0.5 %. Joining took 12.7 s (target 10 s).
- **BLE L2CAP** carries 118 B × 25/s both ways: RTT p50 50–62 ms, loss ≤ 0.05 %.

**Not yet:** BLE at 50 packets/s (~5.5 s standing delay; fix pending), 30-minute locked runs, headsets, 8 devices, range.

## Decisions taken while open

- **ADR 0002:** the owner chose to start Stage 2's transport-independent work before G1/G2 (risk accepted).

## Still to do

1. Re-run the Bluetooth quick test on the build with the 40 ms write interval.
2. Step 2 (30 min locked, with headsets) → gate G1.
3. Step 3 (8 devices) → gate G2.
4. Write the transport choice ADR from the results, and complete this report.
