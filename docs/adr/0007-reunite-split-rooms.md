# ADR 0007 — Reunite split rooms

- **Status:** Starting the fix is accepted by the owner, 2026-12-25. The design is proposed, for the owner's review.
- **Date:** 2026-12-25

## Context

- On a ride, somebody falls behind and catches up again. Until draft 0.5, a phone that lost the group for more than about 3 s opened the room again on its own, and nobody ever looked for the other part. In the simulator, two phones met again after 2 s apart, but not after 5, 10 or 30 s.
- The Dart API (ADR 0006) promises `reconnecting`, and then the same room.

## Decision

Each part of a split room keeps working with its own host. The host of the smaller part searches for the other one and joins it, and its members follow. The details are in `docs/wire-protocol.md` §6.3.

**Alternatives**

| Option | Why not |
|---|---|
| A phone without a group never hosts | It can't know that it is the one out of range. If the host's battery dies, the others would have no room |
| The larger group wins, compared after connecting | Sometimes the winner would have to be found first, which an iPhone with a locked screen may prevent. The link that already works is worth more |
| Everybody searches all the time | The scan would take radio time from the voice in every group |
| Merge the messages of both parts | Needs storage and a history on every phone. Store-and-forward is excluded (CLAUDE.md rule 4) |

## Evidence

Simulation only. It is not evidence for a gate, and no phone has run this.

- 2,000 random rides with 2–8 phones, one to three splits into two or three parts, up to 10 % loss, and iPhones that can't be found: every group was complete again, with the same ids, and no message came twice or got stuck.
- See `RoomReunionTest`. CI runs 40 of these rides and the fixed cases.

## Consequences

- The protocol changes (draft 0.6). No released app uses it yet.
- **The transports must scan while hosting.** Whether each phone can do that, how much it disturbs the voice, and how it works on a locked iPhone must be checked in the platform docs and on phones before the transports are written (step 2.9).
- `Room.onLinkUp` now says who opened the link.
