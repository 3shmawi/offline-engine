# offline-engine — rules for humans and AI agents

Read this file before changing anything. The architecture of record is `docs/assessment.md`. The way of working is `docs/implementation-prompt.md`.

## Current stage

- **Stage 1 (connectivity spike): tools merged; device evidence pending.** Gates G1/G2 are open (`docs/stage-1-report.md`).
- **Stage 2 (rooms, protocol, security): started 2026-11-28 on `stage/2-rooms-protocol`, by owner decision (ADR 0002).**
  - Only transport-independent work until G1/G2 pass: spec, vectors, core state machines and loopback tests.
  - The BLE vs Wi-Fi choice and the production transport adapters wait for evidence.
  - Stage 2 cannot close (gate G3) before G1/G2 have passed.
- **Stage 3 (voice): started 2026-12-24 on `stage/3-voice`, by owner decision (ADR 0004).**
  - Only work that needs no phone until G1–G3 pass: the C voice library (`voice/`), its packet format, and the ride simulator that runs it.
  - Microphone, speaker and headset code, and the final settings per link, wait for evidence.
  - Simulator results are not evidence.
- **Stage 4 (Flutter SDK): started 2026-12-25 on `stage/4-flutter-sdk`, by owner decision (ADR 0006).**
  - Only the Dart API, a fake engine and an example app until G1–G4 pass. The API waits for the owner's review.
  - Bindings to the real engine wait for the link choice and the audio code.

## Non-negotiable rules

1. **Stage gates.** Work happens on one branch per stage:
   - `stage/1-connectivity-spike`
   - `stage/2-rooms-protocol`
   - `stage/3-voice`
   - `stage/4-flutter-sdk`
   - `stage/5-intercom-demo`

   At each gate, write `docs/stage-N-report.md` and stop for approval.
2. **Evidence over claims.** Every claim of the form "works on X ↔ Y" needs a record in `evidence/<stage>/`. It must list devices, OS versions, transport, distance, screen state, headset, duration, and a metrics CSV. Without a record, the claim is marked UNVERIFIED.
3. **Check first.** Before using a platform API, package or tool, read its current official docs and source. Note the version and the date checked in `docs/dependencies.md` or the ADR. Never rely on memory or on package READMEs alone.
4. **Keep it small.** No mesh, store-and-forward, cellular relay, Wi-Fi Aware, WebRTC or extra transports unless a gate result requires them and the owner approves. Add no abstraction before a second implementation exists. The one exception is the `Link` transport interface.
5. **The data plane stays native.** Audio frames and packets never pass through Dart.
6. **Don't touch other repositories.** In particular, `flutter-project-kit` is read-only. Put proposals in `docs/kit-proposals.md`.
7. **Licences.** Allowed: MIT, BSD, Apache-2.0, ISC, zlib, public domain. Ask before anything else. Exception approved by the owner: JUnit (EPL-1.0) for tests only, never shipped. The Kit's own licence forbids republishing it, so copy only small generic config from it, never whole scripts or workflows.
8. **Security.** No secrets in the repository. No PII or audio content in logs. Pin actions to commit SHAs.
9. **Docs in the same change.** A new decision gets an ADR. A new setup step updates the docs in the same commit or PR.

## Commits

Use Conventional Commits (`feat:`, `fix:`, `docs:`, `test:`, `chore:`, `ci:`), with a scope where helpful (`feat(ble): …`).

## Definition of done

Tests pass, CI is green, docs are updated, platform claims have evidence records, and the gate report is written when a stage ends.
