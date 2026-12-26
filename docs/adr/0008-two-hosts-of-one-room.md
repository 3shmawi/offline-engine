# ADR 0008 — Two hosts of one room become one again

- **Status:** Accepted by the owner, 2026-12-26
- **Date:** 2026-12-25

## Context

A member that hears nothing from its host for 3 s takes over when its turn comes. If the host is dead, that is right. If the member is only out of range, there are now two hosts of one room. Up to wire draft 0.5 a host never searched, so the two never met again.

Measured in the simulator on 2026-12-25, one phone out of range, no packet loss, then 60 s to reunite:

| Room | Away 2 s | 5 s | 10 s | 30 s |
|---|---|---|---|---|
| 2 phones | reunited | never | never | never |
| 4 phones: members / host | all / yes | 2 of 3 / no | 0 of 3 / no | 0 of 3 / no |
| 8 phones: members / host | all / yes | 6 of 7 / no | 4 of 7 / no | 0 of 7 / no |

This fails test T11 (`docs/assessment.md`). The app also saw a lone phone reported as a healthy host.

## Decision

The rules are in `docs/wire-protocol.md` §5, §6.2 and §6.3. In short:

1. **A host that may have a second host beside it searches while it hosts.** All the time if it is cut off, 5 s of every 15 s if it has members.
2. **One host asks to join the other with an ordinary JOIN_REQ** that also says how many people it brings. It stays host until the other one says yes.
3. **Who stays host:** one with members over one that is alone, then Android over iPhone, then more members, then the lower memberId.
4. **The host that yields tells its members (HOST_HANDOVER),** and they rejoin with their old ids.
5. **A cut-off phone is `RECONNECTING` for the app,** also when it is a host inside the engine. `LOST` is gone, because no phone gives up any more.
6. **Hosts that took over give out random member ids.** Two hosts that both count up would give one id to two phones. The sender key comes from the id, so both phones would encrypt with the same key and the same nonces.
7. **A new message, REL_SKIP, names reliable messages that will never arrive.** After a split, every sender has numbers that the other group never saw. Without it, receivers wait 11 s for each hole.

## Alternatives

- **More members first, then platform or id.** Simulated against the chosen rule, 2,500 random runs each, up to 20 % packet loss. Neither rule failed.
  - If Android phones can't find iPhone hosts, the slowest reunion took 45 s with "more members first" and 20 s with the chosen rule.
  - If they can, it took 17 s and 25 s. That is one slow run at 20 % loss.
- **The older room first (a room epoch).** It needs a counter that every member keeps and every roster carries. It settles nothing that the other keys leave open.
- **Members decide which host to follow** (the rule in drafts up to 0.5). A member has one link, so it never hears the second host.
- **Stop hosting as soon as another host appears.** Someone who recorded an offer could then stop a host by replaying it.
- **Send the missed messages after the reunion.** That is store-and-forward, which `CLAUDE.md` rule 4 excludes.

## What the simulator shows now

Simulation only. It is not evidence for a gate (`CLAUDE.md` rule 2). It finds and connects to a host in 0.3 s; real phones will be slower.

| Situation | Reunited | Slowest |
|---|---|---|
| Table above: any phone away for 2, 5, 10 or 30 s, no loss | all | 0.35 s after the return |
| The same at 10 % loss and up to 50 ms jitter | all | 3.5 s |
| 8,000 random splits into up to 3 groups, 2 to 8 phones, 0 to 20 % loss, half of them with iPhone hosts hidden from Android | all | 35 s (median 0.9 s, 95 % within 9.2 s) |
| 4,000 random splits in which phones also join, leave and die, up to 10 % loss | all | 26 s |

- Runs over 15 s are 28 of the 8,000, and 27 of those are at 20 % loss. A lost JOIN_REQ is repeated only at 1, 3 and 7 s.
- Smaller versions of all of these run in CI (`RoomDropoutTest`, `RoomSplitTest`).
- The simulator also found older faults, fixed here:
  - Messages that a phone sent in its last seconds of contact were lost if it stayed away for longer than 10 s.
  - UnACKed messages were sent again and then thrown away as old. That hit messages that the host still held for a member that dropped out and came back, and messages that a member had just sent when its host died and it became the next host.
- **Added on 2026-12-26:** one phone could still be thrown out. A member that was looking for its room met another group's host, which had never seen it and was full. That ended the room for it. Now it keeps looking (`RoomSplitTest`).

## Limits that remain

- **A new Android phone can't join while an iPhone in the background is host.** It can't find that host. Phones that were in the room before are not affected, because the iPhone host looks for them.
- Messages from one group during a split never reach the other group.
- A group with members scans for 5 s of every 15 s while somebody is missing, and after every takeover. That takes radio time from the voice. How much has to be measured on phones.
- Two groups that together exceed the capacity stay apart until there is space.
- New members who join two separated groups can get the same random id, about 1 in 65,000 per pair. Until the groups meet, those two phones share a key and nonces, so someone who records both could learn about the content of their frames. After the meeting, one of them gets a new id.
- `docs/wire-protocol.md` §6.3 lists the smaller ones.

## Platform documents checked (2026-12-25)

| Question | What the document says |
|---|---|
| Can an iPhone host advertise the roomTag? | No. [`startAdvertising`](https://developer.apple.com/documentation/corebluetooth/cbperipheralmanager/startadvertising(_:)) supports only the local name and service UUIDs. In the background the name is left out, and only iOS devices that scan for the UUID can find the service. §7 was wrong about this and is corrected. |
| Can an iPhone scan in the background? | Yes, for named service UUIDs with the background mode ([`scanForPeripherals`](https://developer.apple.com/documentation/corebluetooth/cbcentralmanager/scanforperipherals(withservices:options:))). |
| How often may an Android app scan? | 5 starts per 30 s, and a scan is slowed down after 10 minutes. These are defaults in the [AOSP Bluetooth module](https://android.googlesource.com/platform/packages/modules/Bluetooth/) (`AdapterService.java`, main branch), not a documented promise. In the background, [low-power scanning](https://developer.android.com/reference/android/bluetooth/le/ScanSettings) is enforced. |
| Can an Android phone advertise, serve members and scan at the same time? | No official text found that promises it. [`isMultipleAdvertisementSupported`](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter#isMultipleAdvertisementSupported()) covers advertising only. |
| Can a hotspot host join another Wi-Fi network? | Depends on the phone: [`isStaApConcurrencySupported`](https://developer.android.com/reference/android/net/wifi/WifiManager#isStaApConcurrencySupported()), API 30. |

**UNVERIFIED until device tests:** a phone that hosts over BLE can also scan, on Android and iOS, in the foreground and with the screen off; how long two hosts then need to find each other; what scanning does to voice on the same radio.

## Consequences

- **Core API:** `Room.onLinkUp` has a new parameter `outgoing`. `RoomConfig` has `hostSearchMs`, `hostSearchPeriodMs` and `handoverGraceMs`. `RoomState.LOST` is removed. `RoomTransport.findHost` can be called while hosting. No shipped code uses these yet.
- **Transport adapters (step 2.9)** must search and host at the same time, and must send a LEAVE before they close a link.
- **Apps** should show `RECONNECTING` as "looking for the group", without a time limit, and offer to leave.
- An engine at draft 0.5 ignores REL_SKIP and reads a host offer as a plain rejoin. Nothing has shipped, so no compatibility code was added.
