import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';

/// The key to a room. Show [encode] as a QR code; the others scan it.
///
/// Whoever has the text can join and listen, so never log it or put it in an
/// analytics event. [toString] leaves the key out.
@immutable
final class RoomInvite {
  const new _(this._id, this._key, this.roomName, this._transport);

  /// Reads the text of a scanned code.
  ///
  /// Throws a [FormatException] when it is not an invite of this version.
  factory decode(String text) {
    const scheme = 'oe://join?';
    if (!text.startsWith(scheme)) {
      throw const FormatException('Not a room invite');
    }
    final fields = <String, String>{};
    for (final part in text.substring(scheme.length).split('&')) {
      final at = part.indexOf('=');
      if (at > 0) fields[part.substring(0, at)] = part.substring(at + 1);
    }
    if (fields['v'] != '2') {
      throw const FormatException('An invite of another version');
    }
    return RoomInvite._(
      _bytes(fields['r'], 16),
      _bytes(fields['k'], 32),
      _name(fields['n']),
      fields['t'] ?? 'ble',
    );
  }

  /// Like [RoomInvite.decode], but null for anything that is not an invite.
  /// Made for a camera that sees other codes too.
  static RoomInvite? tryDecode(String text) {
    try {
      return RoomInvite.decode(text);
    } on FormatException {
      return null;
    }
  }

  final String _id;
  final String _key;
  final String _transport;

  /// The name the creator gave the room.
  final String roomName;

  /// The text to show as a QR code (wire protocol §2).
  String encode() =>
      'oe://join?v=2&r=$_id&k=$_key'
      '&n=${Uri.encodeComponent(roomName)}&t=$_transport';

  static String _bytes(String? text, int length) {
    try {
      final bytes = base64Url.decode(base64Url.normalize(text ?? ''));
      if (bytes.length == length) return _text(bytes);
    } on FormatException {
      // Reported below, without the text: it may be the key.
    }
    throw const FormatException('A damaged room invite');
  }

  static String _name(String? text) {
    try {
      if (_percentEncoded.hasMatch(text ?? '')) {
        final name = Uri.decodeComponent(text ?? '');
        if (utf8.encode(name).length <= maxRoomNameBytes) return name;
      }
    } on FormatException {
      // Reported below.
    }
    throw const FormatException('A damaged room invite');
  }

  static final _percentEncoded = RegExp(r'^([^%]|%[0-9a-fA-F]{2})*$');

  static String _text(List<int> bytes) =>
      base64Url.encode(bytes).replaceAll('=', '');

  /// The longest room name, in UTF-8 bytes. Arabic letters take two each.
  static const maxRoomNameBytes = 32;

  @override
  bool operator ==(Object other) =>
      other is RoomInvite && other.encode() == encode();

  @override
  int get hashCode => encode().hashCode;

  @override
  String toString() => 'RoomInvite($roomName)';
}

/// A new room's invite. Only the engine makes these.
RoomInvite newInvite(String roomName) {
  final size = utf8.encode(roomName).length;
  if (size == 0 || size > RoomInvite.maxRoomNameBytes) {
    throw ArgumentError.value(roomName, 'roomName', 'must be 1 to 32 bytes');
  }
  final random = Random.secure();
  String bytes(int n) => RoomInvite._text(
    Uint8List.fromList([for (var i = 0; i < n; i++) random.nextInt(256)]),
  );
  return RoomInvite._(bytes(16), bytes(32), roomName, 'ble');
}
