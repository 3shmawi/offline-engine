| verdict | device | platform | transport | role | duration_s | connected_pct | peers_max | sent_per_s | echo_loss_pct | fwd_loss_pct | rtt_p50_ms | rtt_p95_ms | rtt_max_ms | fwd_jitter_ms | disconnects | reconnect_s_max | battery_pct_per_h | errors |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| FAIL | OPPO CPH2565 | android | ble | host | 179 | 86.7 | 1 | 50.0 | 96.97 | 0.0 | 1413.31 | 2445.87 | 2792.55 | 15.0 | 1 |  |  | 0 |
| FAIL | iPhone14,5 | ios | ble | member | 2 | 0.0 | 0 | 0 |  |  |  |  |  |  | 0 |  |  | 0 |
| FAIL | iPhone14,5 | ios | ble | member | 179 | 98.3 | 1 | 49.9 | 97.31 |  | 1423.46 | 2442.46 | 2752.62 |  | 1 |  |  | 0 |
| FAIL | OPPO CPH2565 | android | ble | host | 160 | 94.4 | 1 | 24.8 | 0.0 | 0.0 | 61.94 | 138.59 | 203.6 | 16.35 | 1 |  |  | 2 |
| FAIL | iPhone14,5 | ios | ble | member | 153 | 98.1 | 1 | 25.0 | 0.0 |  | 50.55 | 130.54 | 199.92 |  | 1 |  |  | 0 |
| FAIL | OPPO CPH2565 | android | wifi | host | 179 | 83.9 | 1 | 49.9 | 0.12 | 0.0 | 5.01 | 28.78 | 145.47 | 2.72 | 0 |  |  | 0 |
| FAIL | iPhone14,5 | ios | wifi | member | 179 | 93.3 | 1 | 49.8 | 8.88 |  | 4.54 | 32.96 | 262.08 |  | 1 |  |  | 0 |

- **OPPO CPH2565** (20261223-124230-BLE-HOST-CPH2565): duration 179 s < 1800 s; RTT p95 2445.87 ms > 300.0 ms; connected only 86.7 % of the time
- **iPhone14,5** (20261223-124246-BLE-MEMBER-iPhone): duration 2 s < 1800 s; connected only 0.0 % of the time
- **iPhone14,5** (20261223-124250-BLE-MEMBER-iPhone): duration 179 s < 1800 s; RTT p95 2442.46 ms > 300.0 ms; connected only 98.3 % of the time
- **OPPO CPH2565** (20261223-124735-BLE-HOST-CPH2565): duration 160 s < 1800 s; connected only 94.4 % of the time
- **iPhone14,5** (20261223-124739-BLE-MEMBER-iPhone): duration 153 s < 1800 s; connected only 98.1 % of the time
- **OPPO CPH2565** (20261223-125024-WIFI-HOST-CPH2565): duration 179 s < 1800 s; connected only 83.9 % of the time
- **iPhone14,5** (20261223-125040-WIFI-MEMBER-iPhone): duration 179 s < 1800 s; connected only 93.3 % of the time
