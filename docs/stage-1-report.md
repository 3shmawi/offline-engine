# Stage 1 report — connectivity spike

**Status: OPEN.** The tools are done; device evidence is pending. Updated 2026-11-28.

## Done

| Item | Where | Verified by |
|---|---|---|
| Probe protocol and shared test vectors | `spikes/PROTOCOL.md`, `spikes/test-vectors/` | Kotlin, Swift and Python tests on the same vectors |
| Android spike app: BLE L2CAP host/member, local-only hotspot + UDP host/member, headset load, foreground service, quick test | `spikes/android-spike/` | 24 unit tests, lint, APK build in CI |
| iOS spike app: BLE L2CAP host/member, Wi-Fi member, audio session, quick test | `spikes/ios-spike/` | 22 SpikeCore tests; app compiles in CI (simulator) |
| Log analysis (PASS/FAIL against T5) | `tools/harness/analyze.py` | 5 tests in CI |
| Field test plan, including a 10-minute quick test | `docs/testing.md` | — |

## Gates

| Gate | Tests | Status | Evidence |
|---|---|---|---|
| G1 — cross-platform link | T1, T2, T3, T5 (locked, headset, 30 min) | **in progress**: Android↔iPhone BLE link **established**; voice-load T5 **failed** in one direction, fix pending re-test | [2026-12-09 quick BLE 1](../evidence/stage-1/2026-12-09-quick-ble-1.md) |
| G2 — 8 devices | T4, T11 | **not run** | — |

**Verified on real phones** (2026-12-09): an Android (OPPO CPH2565, Android 15) host and an iPhone member discover each other and open a BLE L2CAP channel; iPhone → Android carries voice-like load with 0 % loss. **Not yet:** Android → iPhone at voice load (saturated; fix pending), Wi-Fi, locked screen, headsets, 8 devices, range.

## Decisions taken while open

- **ADR 0002:** the owner chose to start Stage 2's transport-independent work before G1/G2 (risk accepted).

## Still to do

1. Install the apps on one Android phone and one iPhone, then run the quick test (Bluetooth, then Wi-Fi).
2. If either transport passes: Step 2 (30 min locked, with headsets) → gate G1.
3. Step 3 (8 devices) → gate G2.
4. Write the transport choice ADR from the results, and complete this report.
