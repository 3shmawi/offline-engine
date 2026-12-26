/// Everything that can go wrong while the app does nothing wrong.
///
/// Sealed, so a `switch` over it tells you when a case is missing. Mistakes in
/// the calling code (a second room, a message that is too big) throw a
/// [StateError] or an [ArgumentError] instead.
sealed class EngineException implements Exception {
  const new(this.message);

  /// For developers and logs, in English. Holds no names and no keys.
  final String message;

  @override
  String toString() => 'EngineException: $message';
}

/// What the user has to allow before the engine can work.
enum EnginePermission {
  /// Finding and connecting to nearby phones.
  bluetooth,

  /// Joining or opening the Wi-Fi link between the phones.
  nearbyWifi,

  /// Local network access on iPhone.
  localNetwork,

  /// Talking. Only asked for by `offline_voice`.
  microphone,
}

/// The user refused a permission. Ask them to change it in the settings.
final class PermissionDeniedException extends EngineException {
  /// The [permissions] that are missing.
  const new(this.permissions) : super('A permission is missing');

  /// What is missing.
  final Set<EnginePermission> permissions;

  @override
  String toString() =>
      'EngineException: $message: ${permissions.map((p) => p.name).join(', ')}';
}

/// Bluetooth or Wi-Fi is switched off, or this phone lacks what is needed.
final class RadioUnavailableException extends EngineException {
  /// Bluetooth or Wi-Fi can't be used now.
  const new() : super('Bluetooth or Wi-Fi is off or not supported');
}

/// No phone with this room answered: too far away, or the room is closed.
final class RoomNotFoundException extends EngineException {
  /// Nobody nearby hosts the room.
  const new() : super('No phone nearby has this room');
}

/// The room has as many members as it allows.
final class RoomFullException extends EngineException {
  /// The room is full.
  const new() : super('The room is full');
}

/// The other phone runs an engine version that this one can't talk to.
final class VersionMismatchException extends EngineException {
  /// One of the two apps needs an update.
  const new() : super('The phones run versions that do not fit together');
}

/// `OfflineEngine.cancelJoin` was called.
final class JoinCancelledException extends EngineException {
  /// The app stopped the join.
  const new() : super('The join was cancelled');
}

/// The room is reconnecting or closed, so nothing can be sent.
final class NotConnectedException extends EngineException {
  /// The room is not connected now.
  const new() : super('The room is not connected');
}
