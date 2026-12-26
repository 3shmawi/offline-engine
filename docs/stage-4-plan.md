# Stage 4 plan — Flutter SDK

- **Branch:** `stage/4-flutter-sdk`. Started 2026-12-25 by owner decision, before gates G1–G4 (ADR 0006).
- **Goal:** apps use `offline_engine` and `offline_voice` without touching native code. The owner reviews the API before Stage 5.

| Step | What | Needs a phone | State |
|---|---|---|---|
| 4.1 | Dart API of both packages ([flutter/](../flutter/README.md), ADR 0006) | no | done, for the owner's review |
| 4.2 | Fake engine and fake voice, for apps and tests | no | done |
| 4.3 | Example app, on the fake | no | done |
| 4.4 | Riders who drop out come back into the same room (core and protocol, ADR 0008) | no | done in the simulator; on phones UNVERIFIED |
| 4.5 | Android and iOS libraries of `core/` and `voice/`, built in CI | no | open |
| 4.6 | Pigeon bindings, permissions, background, disposal, errors | yes | after the link choice (3.5) and the audio code (3.6) |
| 4.7 | Integration guides; example on real phones | yes | after 4.6 |
| 4.8 | Licence, versioned releases | no | the owner chooses the licence |
