import 'package:flutter_test/flutter_test.dart';
import 'package:offline_engine/fake.dart';
import 'package:offline_engine/offline_engine.dart';
import 'package:offline_voice/fake.dart';
import 'package:offline_voice/offline_voice.dart';

void main() {
  late FakeOfflineEngine mo;
  late FakeOfflineEngine sara;
  late Room moRoom;
  late Room saraRoom;
  late FakeOfflineVoice moVoice;
  late FakeVoiceSession moTalk;
  late FakeVoiceSession saraTalk;

  Future<void> settle() => Future.delayed(const Duration(milliseconds: 10));

  setUp(() async {
    final air = FakeAir(delay: const Duration(milliseconds: 1));
    mo = FakeOfflineEngine(air: air);
    sara = FakeOfflineEngine(air: air);
    moRoom = await mo.createRoom(roomName: 'Ride', displayName: 'Mo');
    saraRoom = await sara.joinRoom(moRoom.invite, displayName: 'Sara');
    moVoice = FakeOfflineVoice();
    moTalk = await moVoice.start(moRoom);
    saraTalk = await FakeOfflineVoice().start(saraRoom);
  });

  tearDown(() async {
    await moTalk.stop();
    await saraTalk.stop();
  });

  test('push-to-talk is on air while the button is held', () async {
    final changes = <Set<int>>[];
    saraTalk.statusChanges.listen((s) => changes.add(s.speaking));
    moTalk.userSpeaks(speaking: true); // Without the button: not sent.
    await moTalk.setTalking(talking: true);
    expect(moTalk.status.speaking, {1});
    expect(saraTalk.status.speaking, {1});
    await saraTalk.setTalking(talking: true);
    expect(moTalk.status.speaking, {1, 2});
    await moTalk.setTalking(talking: false);
    await saraTalk.setTalking(talking: false);
    await settle();
    expect(changes, [
      {1},
      {1, 2},
      {2},
      <int>{},
    ]);
  });

  test('open mic is on air when somebody speaks', () async {
    await moTalk.setMode(VoiceMode.openMic);
    expect(moTalk.status.mode, VoiceMode.openMic);
    await moTalk.setTalking(talking: true);
    expect(saraTalk.status.speaking, isEmpty);
    moTalk.userSpeaks(speaking: true);
    expect(saraTalk.status.speaking, {1});
    await moTalk.setMode(VoiceMode.pushToTalk);
    expect(saraTalk.status.speaking, isEmpty);
  });

  test('muted sends nothing and still hears', () async {
    await moTalk.setMuted(muted: true);
    await moTalk.setTalking(talking: true);
    await saraTalk.setTalking(talking: true);
    expect(saraTalk.status.speaking, {2});
    expect(moTalk.status.speaking, {2});
    await moTalk.setMuted(muted: false);
    expect(saraTalk.status.speaking, {1, 2});
  });

  test(
    'a phone call interrupts, and the button must be pressed again',
    () async {
      await moTalk.setTalking(talking: true);
      moTalk.phoneCall(active: true);
      expect(moTalk.status.state, VoiceState.interrupted);
      expect(saraTalk.status.speaking, isEmpty);
      await saraTalk.setTalking(talking: true);
      expect(moTalk.status.speaking, isEmpty);
      moTalk.phoneCall(active: false);
      expect(moTalk.status.state, VoiceState.active);
      expect(moTalk.status.speaking, {2});
    },
  );

  test('the headset can change during the ride', () {
    expect(moTalk.status.route, AudioRoute.bluetoothHeadset);
    moTalk.changeRoute(AudioRoute.speaker);
    expect(moTalk.status.route, AudioRoute.speaker);
    expect(saraTalk.status.route, AudioRoute.bluetoothHeadset);
  });

  test('out of range, nobody hears anybody; back in range they do', () async {
    await moTalk.setTalking(talking: true);
    sara.goOutOfRange();
    await settle();
    expect(saraTalk.status.state, VoiceState.active);
    expect(saraTalk.status.speaking, isEmpty);
    sara.comeBack();
    await settle();
    expect(saraTalk.status.speaking, {1});
  });

  test('voice stops when the room closes', () async {
    final done = moTalk.statusChanges.drain<void>();
    await moRoom.leave();
    await done;
    expect(moTalk.status.state, VoiceState.stopped);
    expect(moVoice.current, isNull);
    await moTalk.setMuted(muted: true); // Too late, and harmless.
    moTalk.phoneCall(active: true);
    expect(moTalk.status.state, VoiceState.stopped);
    expect(moTalk.status.muted, isFalse);
    expect(moVoice.start(moRoom), throwsA(isA<NotConnectedException>()));
  });

  test('one voice at a time, and it can start again', () async {
    expect(moVoice.current, same(moTalk));
    expect(moVoice.start(moRoom), throwsStateError);
    await moTalk.stop();
    expect(moRoom.status.state, RoomState.connected);
    moVoice.nextFailure = const PermissionDeniedException({
      EnginePermission.microphone,
    });
    await expectLater(
      moVoice.start(moRoom),
      throwsA(isA<PermissionDeniedException>()),
    );
    moTalk = await moVoice.start(moRoom, mode: VoiceMode.openMic);
    expect(moTalk.status.mode, VoiceMode.openMic);
    expect('${moTalk.status}', contains('openMic'));
  });

  testWidgets('riders take turns by themselves', (tester) async {
    final air = FakeAir(riders: ['Sara', 'Omar']);
    final engine = FakeOfflineEngine(air: air);
    final voice = FakeOfflineVoice(ridersTalk: true);
    final opening = engine.createRoom(roomName: 'Ride', displayName: 'Mo');
    await tester.pump(air.delay);
    final talk = await voice.start(await opening);
    expect(talk.status.speaking, isEmpty);
    await tester.pump(const Duration(seconds: 1));
    expect(talk.status.speaking, {2});
    await tester.pump(const Duration(seconds: 2));
    expect(talk.status.speaking, isEmpty);
    await tester.pump(const Duration(seconds: 1));
    expect(talk.status.speaking, {3});
    await talk.stop();
  });
}
