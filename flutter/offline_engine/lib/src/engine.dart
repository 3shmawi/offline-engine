import 'package:offline_engine/src/exceptions.dart';
import 'package:offline_engine/src/invite.dart';
import 'package:offline_engine/src/room.dart';

/// Opens and joins rooms. Create one per app and keep it.
///
/// A phone is in one room at a time. Asking for a second one, or for one while
/// a join is running, is a [StateError].
///
/// Use the fake engine in tests rather than your own implementation: members
/// may be added to this interface.
abstract interface class OfflineEngine {
  /// Opens a room and hosts it.
  ///
  /// The engine asks for the permissions it needs. [roomName] is at most
  /// [RoomInvite.maxRoomNameBytes] and [displayName] is what the others see.
  /// Throws an [EngineException].
  Future<Room> createRoom({
    required String roomName,
    required String displayName,
    int capacity = 8,
  });

  /// Joins the room of a scanned [invite].
  ///
  /// Can take 15 seconds or more, so show progress and offer [cancelJoin].
  /// Throws an [EngineException].
  Future<Room> joinRoom(RoomInvite invite, {required String displayName});

  /// Stops a running [joinRoom], which then throws a [JoinCancelledException].
  /// Does nothing when no join is running.
  Future<void> cancelJoin();

  /// The room this phone is in, or null. The engine outlives the screens, so
  /// look here when the app opens again during a ride.
  Room? get currentRoom;

  /// What happens inside, for logs and crash reports. No names, keys, messages
  /// or audio.
  Stream<EngineDiagnostic> get diagnostics;
}

/// One entry of [OfflineEngine.diagnostics].
final class EngineDiagnostic {
  /// An [event] with a [detail].
  const new(this.event, [this.detail = '']);

  /// A fixed name, for example `host_changed`.
  final String event;

  /// Numbers and codes that explain the event.
  final String detail;

  @override
  String toString() => detail.isEmpty ? event : '$event $detail';
}
