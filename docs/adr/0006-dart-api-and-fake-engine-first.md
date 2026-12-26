# ADR 0006 — Dart API and a fake engine before the real one

- **Status:** Starting Stage 4 early is accepted by the owner, 2026-12-25. The API itself is proposed, for the owner's review.
- **Date:** 2026-12-25

## Context

- The first app that will use the engine exists already and has nothing to build on. The room core and the voice library work on a computer only, and the link waits for the walk test.
- The Kit's app structure expects a fake engine anyway, because CI has no Bluetooth and no microphone.
- Stage 4 normally starts after gate G4.

## Decision

Start Stage 4 on `stage/4-flutter-sdk`, limited to what does not depend on a gate:

| Starts now | Waits |
|---|---|
| Dart API of `offline_engine` and `offline_voice` | Pigeon bindings and the native libraries |
| A fake of both, for apps and tests | Permissions, background, and disposal on real phones |
| Example app on the fake | Integration guides, evidence, the first release |

**What the API changes compared with `docs/assessment.md` §4.10, and why**

| §4.10 | Now | Why |
|---|---|---|
| `EngineConfig(appId, displayName)` | the name goes into `createRoom` / `joinRoom` | the protocol has no app id, and a rider can change their name between rides |
| Streams for state and participants | one `status` value and `statusChanges` | a screen never shows members that don't fit the state; works with any state management |
| `connecting` state | the `Future` of `joinRoom`, with `cancelJoin` | there is no half-open room to handle |
| Channels by name | numbers 0–255 | that is what the protocol sends (§5); names would need a table on every phone |
| Any message size | at most 477 bytes | Bluetooth MTU 512 − 32 frame − 3 header; there is no fragmentation. Keeps apps independent of the link choice |
| `voice.mode = …`, `voice.setTransmitting` | `Future` methods | they cross to native code and can take a moment |
| Why a room closed (`closeReason`, in the first version of this API) | removed on 2026-12-26 | the engine never gives up (ADR 0008), so a room closes only when the app leaves it |
| Open mic in the example | push-to-talk is the default | the voice research recommends it as the base mode in wind (`docs/research/2026-12-23-voice-quality.ar.md`) |
| — | `currentRoom`, `current` | Android can close the screens during a ride while the engine keeps running |

The host is visible (`isHost`) but not chosen by the app. The link is not visible at all, except for `RadioUnavailableException`.

## What the API promises that the core does not do yet

- **`reconnecting` while Bluetooth or Wi-Fi is switched off.** The binding must keep the room and search again when the radio is back.
- `linkQuality` of a member: the core knows the round trip of its own links only. The API allows null.
- Diagnostics without names: the core's `member_joined` event contains the name today. The binding must leave it out.

**Done since then:** a rider who drops out comes back into the same room (ADR 0008, `docs/wire-protocol.md` §6.3). This is tested in the simulator only; on phones it is UNVERIFIED.

## Consequences

- Apps depend on the Git repository at a fixed commit. There are no releases yet, and the repository has no licence file, so only the owner's apps can use it.
- **Risk accepted by the owner:** the API can change after the walk test and when the real engine is connected.
- The fake is not evidence for anything (CLAUDE.md rule 2). Stage 4 cannot finish before gates G1–G4 have passed.
