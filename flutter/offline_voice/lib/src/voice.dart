import 'package:flutter/foundation.dart';
import 'package:offline_engine/offline_engine.dart';

/// Starts voice in a room. Create one per app and keep it.
///
/// Use the fake voice in tests rather than your own implementation: members
/// may be added to this interface.
abstract interface class OfflineVoice {
  /// Turns the microphone and the headset on, in [room].
  ///
  /// Call it while the app is on the screen: iPhone and Android both refuse to
  /// start a microphone from the background. After that it keeps running with
  /// the screen locked, until [VoiceSession.stop] or until the room closes.
  ///
  /// Throws an [EngineException], for example when the microphone is not
  /// allowed, and a [StateError] when voice is already running.
  Future<VoiceSession> start(
    Room room, {
    VoiceMode mode = VoiceMode.pushToTalk,
  });

  /// The running voice, or null. It outlives the screens, so look here when the
  /// app opens again during a ride.
  VoiceSession? get current;
}

/// When this phone sends what the microphone hears.
enum VoiceMode {
  /// While the talk button is held. The safe choice in the wind.
  pushToTalk,

  /// Whenever somebody speaks into it.
  openMic,
}

/// Running voice.
abstract interface class VoiceSession {
  /// The voice as it is now.
  VoiceStatus get status;

  /// Every change of [status]. Doesn't repeat the current one, so read
  /// [status] first. Ends when the voice stops.
  Stream<VoiceStatus> get statusChanges;

  /// Changes the mode without a gap in what this phone hears.
  Future<void> setMode(VoiceMode mode);

  /// The talk button goes down (true) or up (false). Only does something in
  /// [VoiceMode.pushToTalk].
  Future<void> setTalking({required bool talking});

  /// Sends nothing while [muted], in both modes. The others stay audible.
  Future<void> setMuted({required bool muted});

  /// Turns the microphone and the headset off. The room stays open.
  Future<void> stop();
}

/// Whether voice works.
enum VoiceState {
  /// Listening, and ready to talk.
  active,

  /// A phone call or another app has the microphone. Voice comes back by
  /// itself.
  interrupted,

  /// The end.
  stopped,
}

/// Where the sound goes and comes from. The phone picks it.
enum AudioRoute {
  /// A Bluetooth headset, with its microphone.
  bluetoothHeadset,

  /// A headset with a cable.
  wiredHeadset,

  /// The phone, on loudspeaker.
  speaker,

  /// The phone, held to the ear.
  earpiece,
}

/// Voice at one moment. Never changes, so it fits any state management.
@immutable
final class VoiceStatus {
  /// Made by the engine.
  const new({
    required this.state,
    required this.mode,
    required this.route,
    this.muted = false,
    this.speaking = const {},
  });

  /// Whether voice works.
  final VoiceState state;

  /// When this phone sends.
  final VoiceMode mode;

  /// Where the sound goes and comes from.
  final AudioRoute route;

  /// Whether the user muted the microphone.
  final bool muted;

  /// The ids of the members who are talking now. This phone's own id is in it
  /// while it is sending, so the user can see that they are on air.
  final Set<int> speaking;

  @override
  bool operator ==(Object other) =>
      other is VoiceStatus &&
      other.state == state &&
      other.mode == mode &&
      other.route == route &&
      other.muted == muted &&
      setEquals(other.speaking, speaking);

  @override
  int get hashCode =>
      Object.hash(state, mode, route, muted, Object.hashAllUnordered(speaking));

  @override
  String toString() =>
      'VoiceStatus(${state.name}, ${mode.name}, ${route.name}'
      '${muted ? ', muted' : ''}, speaking $speaking)';
}
