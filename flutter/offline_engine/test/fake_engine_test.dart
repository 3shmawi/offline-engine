import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:offline_engine/fake.dart';
import 'package:offline_engine/offline_engine.dart';

void main() {
  late FakeAir air;
  late FakeOfflineEngine mo;
  late FakeOfflineEngine sara;
  late FakeOfflineEngine omar;

  setUp(() {
    air = FakeAir(delay: const Duration(milliseconds: 1));
    mo = FakeOfflineEngine(air: air, platform: MemberPlatform.ios);
    sara = FakeOfflineEngine(air: air, platform: MemberPlatform.ios);
    omar = FakeOfflineEngine(air: air);
  });

  Future<Room> create(FakeOfflineEngine e, {int capacity = 8}) =>
      e.createRoom(roomName: 'Ride', displayName: 'Host', capacity: capacity);
  Future<void> settle() => Future.delayed(const Duration(milliseconds: 10));
  List<int> ids(Room r) => [for (final m in r.status.members) m.id];

  /// Mo hosts, Sara (iPhone) and Omar (Android) join.
  Future<(Room, Room, Room)> three() async {
    final a = await create(mo);
    final b = await sara.joinRoom(a.invite, displayName: 'Sara');
    final c = await omar.joinRoom(a.invite, displayName: 'Omar');
    return (a, b, c);
  }

  test('everyone sees the same members and one host', () async {
    final (a, b, c) = await three();
    for (final r in [a, b, c]) {
      expect(r.status.state, RoomState.connected);
      expect(r.status.members, a.status.members);
      expect(ids(r), [1, 2, 3]);
    }
    expect(a.status.isHost, isTrue);
    expect(b.status.isHost, isFalse);
    expect(b.status.self.name, 'Sara');
    expect(c.status.self.platform, MemberPlatform.android);
    expect(mo.currentRoom, same(a));
  });

  test('messages reach the others on the same channel only', () async {
    final (a, b, c) = await three();
    final got = <String>[];
    void listen(String who, RoomChannel ch) =>
        ch.messages.listen((m) => got.add('$who from ${m.from}: ${m.bytes}'));
    listen('a', a.channel(1));
    listen('b', b.channel(1));
    listen('c', c.channel(1));
    listen('c, other channel', c.channel(2));
    listen('c, unreliable', c.channel(1, reliable: false));

    final bytes = Uint8List.fromList([7]);
    final sent = b.channel(1).send(bytes);
    bytes[0] = 9; // The caller may reuse its buffer.
    await sent;
    await settle();
    expect(got, unorderedEquals(['a from 2: [7]', 'c from 2: [7]']));
  });

  test('a message must fit and the channel number must exist', () async {
    final room = await create(mo);
    const max = RoomChannel.maxMessageBytes;
    await room.channel(1).send(Uint8List(max));
    expect(room.channel(1).send(Uint8List(max + 1)), throwsArgumentError);
    expect(() => room.channel(256), throwsArgumentError);
    expect(() => room.channel(-1), throwsArgumentError);
  });

  test('when the host leaves, an Android phone takes over', () async {
    final (a, b, c) = await three();
    final seen = <RoomState>[];
    b.statusChanges.listen((s) => seen.add(s.state));
    final events = <String>[];
    sara.diagnostics.listen((d) => events.add('$d'));

    await a.leave();
    expect(a.status.state, RoomState.closed);
    expect(mo.currentRoom, isNull);
    expect(b.status.state, RoomState.reconnecting);
    expect(
      b.channel(1).send(Uint8List(1)),
      throwsA(isA<NotConnectedException>()),
    );

    await settle();
    expect(seen, [RoomState.reconnecting, RoomState.connected]);
    expect(c.status.isHost, isTrue);
    expect(ids(b), [2, 3]);
    expect(events, ['host_changed 3']);
  });

  test('a member that goes too far comes back with its id', () async {
    final (a, b, _) = await three();
    sara.goOutOfRange();
    expect(b.status.state, RoomState.reconnecting);
    expect(ids(a), [1, 3]);
    await settle();
    expect(b.status.state, RoomState.reconnecting);

    sara.comeBack();
    await settle();
    expect(b.status.state, RoomState.connected);
    expect(ids(a), [1, 2, 3]);
    expect(a.status.members, b.status.members);
  });

  test('a host that goes too far comes back as a member', () async {
    final (a, b, c) = await three();
    mo.goOutOfRange();
    expect(a.status.state, RoomState.reconnecting);
    expect(ids(a), [1, 2, 3]);
    expect(
      a.channel(1).send(Uint8List(1)),
      throwsA(isA<NotConnectedException>()),
    );
    await settle();
    expect(b.status.state, RoomState.connected);
    expect(c.status.isHost, isTrue);

    mo.comeBack();
    await settle();
    expect(a.status.isHost, isFalse);
    expect(a.status.members, c.status.members);
    expect(ids(a), [1, 2, 3]);
  });

  test('of two people, both look for each other', () async {
    final a = await create(mo);
    final b = await sara.joinRoom(a.invite, displayName: 'Sara');
    final events = <String>[];
    sara.diagnostics.listen((d) => events.add('$d'));
    mo.goOutOfRange();
    await settle();
    for (final r in [a, b]) {
      expect(r.status.state, RoomState.reconnecting);
      expect(ids(r), [1, 2]);
    }
    expect(events, isEmpty);
    mo.comeBack();
    await settle();
    for (final r in [a, b]) {
      expect(r.status.state, RoomState.connected);
      expect(ids(r), [1, 2]);
    }
  });

  test('somebody alone who left nobody behind is not reconnecting', () async {
    final a = await create(mo);
    mo.goOutOfRange();
    expect(a.status.state, RoomState.connected);
    mo.comeBack();
    await settle();
    expect(a.status.state, RoomState.connected);
    final b = await sara.joinRoom(a.invite, displayName: 'Sara');
    await b.leave();
    expect(a.status.state, RoomState.connected);
    expect(ids(a), [1]);
  });

  test(
    'who comes back to an empty room keeps looking, and can be joined',
    () async {
      final a = await create(mo);
      final b = await sara.joinRoom(a.invite, displayName: 'Sara');
      sara.goOutOfRange();
      await a.leave();
      sara.comeBack();
      await settle();
      expect(b.status.state, RoomState.reconnecting);
      expect(sara.currentRoom, same(b));
      await omar.joinRoom(a.invite, displayName: 'Omar');
      expect(b.status.state, RoomState.connected);
      expect(b.status.isHost, isTrue);
      expect(ids(b), [2, 3]);
    },
  );

  test('a place that was given away is waited for', () async {
    final a = await create(mo, capacity: 2);
    final b = await sara.joinRoom(a.invite, displayName: 'Sara');
    sara.goOutOfRange();
    await omar.joinRoom(a.invite, displayName: 'Omar');
    sara.comeBack();
    await settle();
    expect(b.status.state, RoomState.reconnecting);
    await a.leave();
    await settle();
    expect(b.status.state, RoomState.connected);
    expect(ids(b), [2, 3]);
  });

  test('leaving ends the streams, also out of range', () async {
    final (a, b, _) = await three();
    final done = Future.wait<void>([
      b.statusChanges.drain(),
      b.channel(1).messages.drain(),
    ]);
    sara.goOutOfRange();
    await b.leave();
    await done;
    expect(b.status.state, RoomState.closed);
    expect(ids(a), [1, 3]);
    await b.leave(); // Again, and harmless.
    sara.comeBack();
    await settle();
    expect(ids(a), [1, 3]);
  });

  test('joining fails with the reason', () async {
    final a = await create(mo, capacity: 2);
    await sara.joinRoom(a.invite, displayName: 'Sara');
    await expectLater(
      omar.joinRoom(a.invite, displayName: 'Omar'),
      throwsA(isA<RoomFullException>()),
    );
    final elsewhere = FakeOfflineEngine();
    await expectLater(
      elsewhere.joinRoom(a.invite, displayName: 'Nour'),
      throwsA(isA<RoomNotFoundException>()),
    );
    omar.nextFailure = const PermissionDeniedException({
      EnginePermission.bluetooth,
    });
    await expectLater(create(omar), throwsA(isA<PermissionDeniedException>()));
    expect(await create(omar), isA<Room>());
  });

  test('a join can be cancelled, and tried again', () async {
    final a = await create(mo);
    await sara.cancelJoin(); // No join is running: nothing happens.
    final join = sara.joinRoom(a.invite, displayName: 'Sara');
    final cancelled = expectLater(join, throwsA(isA<JoinCancelledException>()));
    // A second try is a mistake, and must not get in the way of the first.
    expect(sara.joinRoom(a.invite, displayName: 'Sara'), throwsStateError);
    await sara.cancelJoin();
    await sara.cancelJoin();
    await cancelled;
    expect(sara.currentRoom, isNull);
    await sara.joinRoom(a.invite, displayName: 'Sara');
    expect(ids(a), [1, 2]);
  });

  test('one room at a time', () async {
    final first = create(mo);
    expect(create(mo), throwsStateError);
    final room = await first;
    expect(create(mo), throwsStateError);
    await room.leave();
    expect(await create(mo), isA<Room>());
  });

  test('capacity is 2 to 8', () {
    expect(create(mo, capacity: 1), throwsArgumentError);
    expect(create(mo, capacity: 9), throwsArgumentError);
  });

  test('riders join by themselves', () async {
    final busy = FakeAir(
      riders: ['Sara', 'Omar', 'Nour'],
      delay: const Duration(milliseconds: 1),
    );
    final invite = await busy.openRoom();
    expect(invite.roomName, 'Sunday ride');
    final me = FakeOfflineEngine(air: busy);
    final room = await me.joinRoom(invite, displayName: 'Mo');
    await settle();
    final names = [for (final m in room.status.members) m.name];
    expect(names, unorderedEquals(['Sara', 'Omar', 'Nour', 'Mo']));
  });

  test('logs hold no names and no keys', () async {
    final events = <String>[];
    mo.diagnostics.listen((d) => events.add('$d'));
    final (a, _, _) = await three();
    await a.leave();
    await settle();
    final logged = '$events ${a.status} ${a.status.members}';
    for (final secret in ['Host', 'Sara', 'Omar', a.invite.encode()]) {
      expect(logged, isNot(contains(secret)));
    }
    expect(events, ['room_joined 1', 'room_closed']);
  });

  test('exceptions read well in a log', () {
    expect(
      '${const PermissionDeniedException({EnginePermission.microphone})}',
      'EngineException: A permission is missing: microphone',
    );
    expect('${const RoomFullException()}', contains('The room is full'));
  });
}
