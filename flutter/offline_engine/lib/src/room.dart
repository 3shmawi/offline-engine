import 'package:flutter/foundation.dart';
import 'package:offline_engine/src/exceptions.dart';
import 'package:offline_engine/src/invite.dart';

/// A group of phones that can reach each other.
abstract interface class Room {
  /// To let more people in. Every member has it, not only the host.
  RoomInvite get invite;

  /// The room as it is now.
  RoomStatus get status;

  /// Every change of [status]. Doesn't repeat the current one, so read
  /// [status] first. Ends when the room closes.
  Stream<RoomStatus> get statusChanges;

  /// Messages under a number you choose, from 0 to 255.
  ///
  /// A [reliable] channel delivers everything in order. Only when the host
  /// disappears can the messages it was passing on get lost. An unreliable one
  /// is for news that is soon out of date, like a position: messages can be
  /// lost or arrive out of order. The two never mix, also under the same [id].
  RoomChannel channel(int id, {bool reliable = true});

  /// Leaves the room. If this phone hosts it, another one takes over.
  Future<void> leave();
}

/// Whether the room works.
enum RoomState {
  /// Messages and voice get through.
  connected,

  /// The host is out of reach. The engine looks for it, or for a new one.
  reconnecting,

  /// The end. [RoomStatus.closeReason] says why.
  closed,
}

/// Why a room closed.
enum CloseReason {
  /// The app called [Room.leave].
  left,

  /// The group could not be reached any more, or Bluetooth or Wi-Fi was
  /// switched off.
  lost,
}

/// A room at one moment. Never changes, so it fits any state management.
@immutable
final class RoomStatus {
  /// Made by the engine.
  const new({
    required this.state,
    required this.selfId,
    required this.members,
    this.closeReason,
  });

  /// Whether the room works.
  final RoomState state;

  /// The id of this phone.
  final int selfId;

  /// Everybody in the room, this phone included. While reconnecting, the last
  /// known list.
  final List<RoomMember> members;

  /// Set when [state] is [RoomState.closed].
  final CloseReason? closeReason;

  /// This phone.
  RoomMember get self => members.firstWhere((m) => m.id == selfId);

  /// Whether this phone hosts the room.
  bool get isHost => self.isHost;

  @override
  bool operator ==(Object other) =>
      other is RoomStatus &&
      other.state == state &&
      other.selfId == selfId &&
      other.closeReason == closeReason &&
      listEquals(other.members, members);

  @override
  int get hashCode =>
      Object.hash(state, selfId, closeReason, Object.hashAll(members));

  @override
  String toString() =>
      'RoomStatus(${state.name}, me $selfId, ${members.length} members)';
}

/// The system of a member's phone.
enum MemberPlatform {
  /// Android.
  android,

  /// iPhone.
  ios,

  /// Anything else.
  other,
}

/// How well a member's phone is connected.
enum LinkQuality {
  /// No problems.
  good,

  /// Voice may break up.
  weak,
}

/// Somebody in the room.
@immutable
final class RoomMember {
  /// Made by the engine.
  const new({
    required this.id,
    required this.name,
    required this.platform,
    this.isHost = false,
    this.linkQuality,
  });

  /// Stays the same while the member is in the room, also after a reconnect.
  final int id;

  /// The display name the member joined with.
  final String name;

  /// The system of the phone.
  final MemberPlatform platform;

  /// Whether this phone holds the room together.
  final bool isHost;

  /// Null when it is not known.
  final LinkQuality? linkQuality;

  @override
  bool operator ==(Object other) =>
      other is RoomMember &&
      other.id == id &&
      other.name == name &&
      other.platform == platform &&
      other.isHost == isHost &&
      other.linkQuality == linkQuality;

  @override
  int get hashCode => Object.hash(id, name, platform, isHost, linkQuality);

  /// Without the name, because this ends up in logs.
  @override
  String toString() =>
      'RoomMember($id, ${platform.name}${isHost ? ', host' : ''})';
}

/// Messages between the apps in a room.
abstract interface class RoomChannel {
  /// The longest message. It has to fit one Bluetooth packet.
  static const maxMessageBytes = 477;

  /// The number of the channel.
  int get id;

  /// Whether every message arrives.
  bool get reliable;

  /// What the others send. Not your own messages. Doesn't repeat old ones.
  Stream<RoomMessage> get messages;

  /// Sends [bytes] to everybody else. Done when the engine has taken it over,
  /// not when it has arrived.
  ///
  /// Throws a [NotConnectedException] while the room is reconnecting, and an
  /// [ArgumentError] above [maxMessageBytes].
  Future<void> send(Uint8List bytes);
}

/// A message from another member.
@immutable
final class RoomMessage {
  /// Made by the engine.
  const new(this.from, this.bytes);

  /// The id of the member who sent it.
  final int from;

  /// What they sent.
  final Uint8List bytes;
}
