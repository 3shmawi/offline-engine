# Prior art: `3shmawi/ble_anti_theft`

Read-only review, 2026-11-28, commit `fe16f6b`.

## What it is

A Flutter app (Riverpod, go_router) that connects a phone to an **ESP32 tag** over BLE:
- pairing with a token
- RSSI-based distance alarm
- auto-reconnect
- battery notifications
- a foreground service (`flutter_foreground_task`, type `connectedDevice`)

It uses `flutter_reactive_ble`.

## Fit with this project

**Low direct reuse.** It differs in every way that matters for Stage 1:

| Need here | ble_anti_theft | Reusable? |
|---|---|---|
| Phone as **BLE peripheral** (advertise, GATT server) | Phone is always the central; the ESP32 is the peripheral | No |
| **L2CAP CoC** streams | GATT read/write/notify only | No |
| **iPhone ↔ Android** | Phone ↔ microcontroller | No |
| Native Kotlin/Swift data plane | Dart over `flutter_reactive_ble` | No |
| Real-time throughput | Low-rate commands and RSSI | No |

## Lessons worth keeping

- **RSSI moving average** (`lib/domain/monitoring/rssi_moving_average.dart`): a rolling window of valid samples. Use the same idea for the engine's link-quality indicator in Stage 2. The spike logs raw RSSI instead, so the analysis can smooth it afterwards.
- **High connection priority** after connect (`requestConnectionPriority`): the spike does the same on Android.
- **Bluetooth readiness timeout and scan throttling** (`ble_service.dart`): good UX patterns for the Stage 4 SDK's `start()`.
- **Foreground service type `connectedDevice`** is already in production use there. The spike uses the native equivalent.
- **`docs/outstanding-issues.md`** shows two failure modes to design against in Stage 2's room and security work:
  - silent pairing breakage when a protocol changes (token length)
  - reconnect loops that hot-spin

  Both argue for **versioned wire formats** and **bounded backoff**.
