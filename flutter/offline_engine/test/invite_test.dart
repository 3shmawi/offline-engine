import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:offline_engine/fake.dart';
import 'package:offline_engine/offline_engine.dart';

void main() {
  // The Kotlin, Swift and Python implementations are tested with this file too.
  final vectors = jsonDecode(
    File('../../spec/vectors/keys.json').readAsStringSync(),
  ) as Map<String, dynamic>;
  final text = vectors['invite'] as String;

  test('reads and writes the invite of the wire protocol', () {
    final invite = RoomInvite.decode(text);
    expect(invite.roomName, 'Sunday ride');
    expect(invite.encode(), text);
    expect(invite, RoomInvite.decode(text));
  });

  test('other codes are not invites', () {
    for (final bad in [
      '',
      'https://example.com',
      'oe://join?',
      text.replaceFirst('v=2', 'v=3'),
      text.replaceFirst('AAEC', 'AA'),
      text.replaceFirst('k=ICEi', 'k=****'),
      text.replaceFirst('Sunday%20ride', '%FF'),
      text.replaceFirst('Sunday%20ride', '%2'),
      text.replaceFirst('Sunday%20ride', 'x' * 33),
    ]) {
      expect(RoomInvite.tryDecode(bad), isNull, reason: bad);
      expect(() => RoomInvite.decode(bad), throwsFormatException, reason: bad);
    }
  });

  test('ignores fields of later versions', () {
    expect(RoomInvite.decode('$text&x=1').encode(), text);
  });

  test('never prints the key', () {
    final key = RegExp('k=([^&]+)').firstMatch(text)!.group(1)!;
    expect(RoomInvite.decode(text).toString(), isNot(contains(key)));
    try {
      RoomInvite.decode(text.replaceFirst('r=AAEC', 'r='));
    } on FormatException catch (e) {
      expect('$e', isNot(contains(key)));
    }
  });

  test('an Arabic name survives, and a long one is refused', () async {
    Future<Room> create(String name) =>
        FakeOfflineEngine(air: FakeAir(delay: Duration.zero))
            .createRoom(roomName: name, displayName: 'Mo');

    final room = await create('رحلة + الجمعة');
    final read = RoomInvite.decode(room.invite.encode());
    expect(read.roomName, 'رحلة + الجمعة');
    expect(() => create('ر' * 17), throwsArgumentError);
    expect(() => create(''), throwsArgumentError);
  });
}
