# Stage 1 spike protocol (probe traffic)

This is **not** the engine protocol. It is the smallest wire format that measures whether a transport can carry voice-like traffic between Android and iPhone. Both spike apps must follow it exactly. `test-vectors/packets.json` is checked by the Kotlin and Swift unit tests.

## Packet

All integers are **big-endian**.

| Offset | Size | Field | Notes |
|---|---|---|---|
| 0 | 2 | magic | `0x4F 0x45` ("OE") |
| 2 | 1 | version | `1` |
| 3 | 1 | type | `1` = DATA, `2` = ECHO, `3` = HELLO |
| 4 | 4 | origin | node ID of the device that created the DATA (random u32 per app launch) |
| 8 | 4 | seq | per-origin sequence number, starting at 0 |
| 12 | 8 | sentMicros | origin's monotonic clock in µs when sent (only the origin interprets it) |
| 20 | 2 | padLen | number of padding bytes that follow |
| 22 | padLen | padding | zero bytes; brings the packet up to the configured size |

The header is 22 bytes. The default packet is **70 bytes** (48 padding bytes): roughly one 20 ms Opus frame at 16 kbps plus headers and AEAD tag. The default rate is **50 packets/s per sender**, which is 3.5 kB/s.

A decoder must reject:
- the wrong magic, the wrong version or an unknown type
- a buffer shorter than `22 + padLen`

Extra trailing bytes are ignored.

## Framing per transport

- **BLE L2CAP CoC:** stream semantics on iOS (`InputStream`/`OutputStream`), so every packet is prefixed with a **u16 big-endian length**. Android uses the same framing.
- **UDP (Wi-Fi):** one packet per datagram, no length prefix.

## Roles (star topology)

- **Host:** one device.
  - BLE: GATT server, advertiser and L2CAP listener.
  - Wi-Fi: hotspot owner (Android only) and UDP listener on port **47000**.
- **Member:** connects to the host.

### Behaviour

| Receiver | Packet | Action |
|---|---|---|
| Host | DATA from member X | Send **ECHO** (same origin/seq/sentMicros) back to X; **forward** the DATA unchanged to every other member |
| Host | HELLO from member X | Register X (UDP: remember its address) |
| Member | DATA with origin = host | Send **ECHO** back to the host |
| Member | DATA with any other origin | Forwarded traffic: count it only |
| Anyone | ECHO with origin = self | RTT = now − sentMicros |

- **HELLO and host identity:**
  - On BLE, both sides send HELLO as soon as the L2CAP channel opens.
  - On UDP, the member sends HELLO once a second until the host answers, and again whenever the host has been quiet for 3 s.
  - The host answers every HELLO with its own HELLO. The member records its origin as the host ID; that is how it knows which DATA to echo.
- The host also sends its own DATA to every member when the host's "send" switch is on.
- UDP has no connection, so the host drops a member after 5 s without packets.

This reproduces the load of the planned SFU-style voice forwarding: host egress = senders × (members − 1) streams.

## BLE GATT layout (control plane)

| Item | UUID | Properties | Value |
|---|---|---|---|
| Service | `6f450001-8e2a-4b1c-9d6e-0a1b2c3d4e5f` | advertised | — |
| PSM characteristic | `6f450002-8e2a-4b1c-9d6e-0a1b2c3d4e5f` | read | u16 big-endian L2CAP PSM |
| Wi-Fi credentials characteristic | `6f450003-8e2a-4b1c-9d6e-0a1b2c3d4e5f` | read | UTF-8 `ssid\npassphrase\nhostIPv4\nsecurity` (`wpa2` or `wpa3`; empty when the host has no hotspot) |
| Host info characteristic | `6f450004-8e2a-4b1c-9d6e-0a1b2c3d4e5f` | read | UTF-8 `nodeIdHex\nplatform\nname` |

L2CAP channels are opened **without encryption**: Android `createInsecureL2capChannel` / `listenUsingInsecureL2capChannel`, iOS `publishL2CAPChannel(withEncryption: false)`. This avoids OS pairing prompts. The engine adds app-layer encryption in Stage 2.

## Metrics (per device, one CSV row per second)

`metrics.csv` columns:

```
ts_iso,elapsed_s,platform,device,transport,role,app_state,peers,
sent,echo_recv,rtt_p50_ms,rtt_p95_ms,rtt_max_ms,echo_loss_pct,
fwd_recv,fwd_loss_pct,fwd_jitter_ms,rx_bytes,tx_bytes,rssi_dbm,battery_pct,headset_load,stop
```

- **echo_loss_pct:** packets sent in the window whose ECHO never arrived within 2 s.
- **fwd_loss_pct:** sequence gaps in forwarded streams, per origin, summed.
- **fwd_jitter_ms:** RFC 3550-style interarrival jitter, averaged over origins.
- **app_state:** `foreground`, `background` or `locked`.
- **headset_load:** `1` when the call-mode audio session is active (HFP routed to a headset if one is connected).
- **rssi_dbm:** the member's signal from the host. On Wi-Fi only an Android member can read it (see `docs/dependencies.md`).
- **stop:** range test only: the stop being measured, for example `30 m pocket`. Empty while walking, and in every other test. Logs from builds before 2026-12-24 don't have this column.

A range test also writes `arrivals.csv`, one row per DATA packet received from another device: `origin,seq,sent_us,arrival_us`. `sent_us` is on the sender's clock; `arrival_us` counts from the start of the receiver's log, like `elapsed_s`. Only differences between the two mean anything. It makes the walk replayable: which voice frames arrived in time can be worked out for any voice settings.

`events.csv` columns: `ts_iso,elapsed_s,event,detail`. Events: `start`, `stop`, `range`, `range_result`, `peer_connected`, `peer_disconnected`, `error`, `app_state`, `route_change`, and so on.
