# Flutter packages

| Package | What |
|---|---|
| `offline_engine` | Rooms, members and messages between nearby phones |
| `offline_voice` | Live group voice in a room. Separate, so a game or a chat needs no microphone permission |
| `example` | Create or join a room, see who is there, talk, send a message |

> **The real engine is not connected yet.** The API is here with a fake engine behind it, so an app can be built and tested now. Nothing leaves the phone and no sound is played. The API is a proposal (ADR 0006): it can still change, most likely after the walk test picks the link.

## Use it in an app

Pin one commit, and use the same one for both packages:

```yaml
dependencies:
  offline_engine:
    git:
      url: https://github.com/3shmawi/offline-engine
      path: flutter/offline_engine
      ref: <commit>
  offline_voice:
    git:
      url: https://github.com/3shmawi/offline-engine
      path: flutter/offline_voice
      ref: <commit>
```

It needs Flutter 3.47 or newer.

Create the engine in **one** place, where the app wires its parts together. Everything else imports only `offline_engine.dart` and `offline_voice.dart`, so later only this place changes:

```dart
import 'package:offline_engine/fake.dart';
import 'package:offline_voice/fake.dart';

final air = FakeAir(riders: ['Sara', 'Omar']); // They join every room you create.
final OfflineEngine engine = FakeOfflineEngine(air: air);
final OfflineVoice voice = FakeOfflineVoice(ridersTalk: true);
```

Then:

```dart
// Create a room, and show room.invite.encode() as a QR code.
final room = await engine.createRoom(roomName: 'Friday ride', displayName: 'Mo');

// Or join one. tryDecode is null for any other QR code.
final invite = RoomInvite.tryDecode(scannedText);
final room = await engine.joinRoom(invite!, displayName: 'Mo');

room.status;         // state, members, who hosts
room.statusChanges;  // every change, for a bloc, a provider or a StreamBuilder

final talk = await voice.start(room);        // push-to-talk
await talk.setTalking(talking: true);        // the button goes down
await talk.setMode(VoiceMode.openMic);
talk.status.speaking;                        // the ids of who is talking now

final chat = room.channel(1);                // up to 477 bytes a message
await chat.send(utf8.encode('Stop at the bridge'));
chat.messages.listen((m) => show(m.from, utf8.decode(m.bytes)));

await room.leave();                          // also stops the voice
```

Rules that surprise people:
- **Errors** are `EngineException`s. The class is sealed, so a `switch` shows a missing case (see `explain` in the example).
- **Streams don't repeat the current value.** Read `status` first, then listen.
- **`reconnecting` has no time limit.** The engine looks for the group until the app calls `leave`, so show "looking for the group" and a way to leave. A phone that is left behind alone is reconnecting too.
- **One room at a time.** When the app opens again during a ride, take `engine.currentRoom` and `voice.current`.
- **Start voice while the app is on the screen.** Phones refuse to start a microphone in the background.
- **The invite is the key to the room.** Don't log it.

## Make things go wrong

```dart
engine.nextFailure = const RoomFullException(); // The next create or join fails.
engine.goOutOfRange();                          // Reconnecting…
engine.comeBack();

talk.phoneCall(active: true);
talk.memberSpeaks(2, speaking: true);
talk.changeRoute(AudioRoute.speaker);
```

Two `FakeOfflineEngine`s on the same `FakeAir` are two phones in one test: they join each other's rooms and receive each other's messages.

In a widget test, use `pumpAndSettle` (or two `pump`s) after such a call, because a stream delivers its event a moment later.

## Work on the packages

```bash
cd flutter/offline_engine && flutter pub get && dart analyze . && flutter test
```

The example has no platform folders. Add them locally to run it:

```bash
cd flutter/example && flutter create --platforms=web . && flutter run -d chrome
```

CI uses Flutter 3.47.8, the version of `flutter-project-kit`.
