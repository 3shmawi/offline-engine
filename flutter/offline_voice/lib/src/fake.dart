import 'dart:async';

import 'package:offline_engine/offline_engine.dart';
import 'package:offline_voice/src/voice.dart';

/// Pretend voice for one phone, in a room of the fake engine.
///
/// Phones in the same room see each other talk. No sound is played or recorded.
final class FakeOfflineVoice implements OfflineVoice {
  /// With [ridersTalk], the other members take turns: two seconds of talking,
  /// one of silence. That makes an app look alive without a second phone.
  new({this.route = AudioRoute.bluetoothHeadset, this.ridersTalk = false});

  /// The headset at the start.
  final AudioRoute route;

  /// Whether the others talk by themselves.
  final bool ridersTalk;

  /// Thrown once, by the next [start].
  EngineException? nextFailure;

  FakeVoiceSession? _current;

  @override
  FakeVoiceSession? get current => _current;

  @override
  Future<FakeVoiceSession> start(
    Room room, {
    VoiceMode mode = VoiceMode.pushToTalk,
  }) async {
    if (_current != null) throw StateError('Voice is already running');
    final failure = nextFailure;
    if (failure != null) {
      nextFailure = null;
      throw failure;
    }
    if (room.status.state == RoomState.closed) {
      throw const NotConnectedException();
    }
    return _current = FakeVoiceSession._(this, room, mode);
  }
}

/// Running pretend voice, with controls for what a test can't do for real.
final class FakeVoiceSession implements VoiceSession {
  new _(this._voice, this._room, VoiceMode mode)
    : status = VoiceStatus(
        state: VoiceState.active,
        mode: mode,
        route: _voice.route,
      ) {
    _all.add(this);
    _roomChanges = _room.statusChanges.listen(
      (_) => _refreshRoom(),
      onDone: stop,
    );
    if (_voice.ridersTalk) _nextRider();
    _refreshRoom();
  }

  /// Every running session in this app, to find the ones in the same room.
  static final _all = <FakeVoiceSession>{};

  final FakeOfflineVoice _voice;
  final Room _room;
  final _changes = StreamController<VoiceStatus>.broadcast();
  late final StreamSubscription<RoomStatus> _roomChanges;
  final _speakingRiders = <int>{};
  Timer? _riderTimer;
  int _turn = 0;
  bool _pressed = false;
  bool _heard = false;

  @override
  VoiceStatus status;

  @override
  Stream<VoiceStatus> get statusChanges => _changes.stream;

  bool get _sending =>
      status.state == VoiceState.active &&
      !status.muted &&
      _room.status.state == RoomState.connected &&
      switch (status.mode) {
        VoiceMode.pushToTalk => _pressed,
        VoiceMode.openMic => _heard,
      };

  @override
  Future<void> setMode(VoiceMode mode) async {
    _pressed = false;
    _set(mode: mode);
  }

  @override
  Future<void> setTalking({required bool talking}) async {
    _pressed = talking && status.mode == VoiceMode.pushToTalk;
    _refreshRoom();
  }

  @override
  Future<void> setMuted({required bool muted}) async => _set(muted: muted);

  @override
  Future<void> stop() async {
    if (status.state == VoiceState.stopped) return;
    _riderTimer?.cancel();
    _speakingRiders.clear();
    _set(state: VoiceState.stopped);
    _all.remove(this);
    _voice._current = null;
    unawaited(_roomChanges.cancel());
    unawaited(_changes.close());
  }

  /// The user starts or stops speaking into the microphone. Goes on air in
  /// [VoiceMode.openMic].
  void userSpeaks({required bool speaking}) {
    _heard = speaking;
    _refreshRoom();
  }

  /// Lets the member with this [id] talk, without a voice session of their own.
  void memberSpeaks(int id, {required bool speaking}) {
    speaking ? _speakingRiders.add(id) : _speakingRiders.remove(id);
    _refreshRoom();
  }

  /// A phone call comes in, or ends.
  void phoneCall({required bool active}) {
    if (status.state == VoiceState.stopped) return;
    if (active) _pressed = false;
    _set(state: active ? VoiceState.interrupted : VoiceState.active);
  }

  /// The headset is switched on or off, or plugged in or out.
  void changeRoute(AudioRoute route) => _set(route: route);

  void _set({
    VoiceState? state,
    VoiceMode? mode,
    AudioRoute? route,
    bool? muted,
  }) {
    if (status.state == VoiceState.stopped) return;
    _update(
      VoiceStatus(
        state: state ?? status.state,
        mode: mode ?? status.mode,
        route: route ?? status.route,
        muted: muted ?? status.muted,
        speaking: status.speaking,
      ),
    );
    _refreshRoom();
  }

  /// What one phone does shows on all phones in the room.
  void _refreshRoom() {
    for (final s in _all) {
      if (s._room.invite == _room.invite) s._refresh();
    }
  }

  void _refresh() {
    final here = _room.status.state == RoomState.connected
        ? {for (final m in _room.status.members) m.id}
        : <int>{};
    final talking = {
      ..._speakingRiders,
      for (final s in _all)
        if (s._room.invite == _room.invite && s._sending) s._room.status.selfId,
    };
    final hears = status.state == VoiceState.active;
    _update(
      VoiceStatus(
        state: status.state,
        mode: status.mode,
        route: status.route,
        muted: status.muted,
        speaking: hears ? here.intersection(talking) : const {},
      ),
    );
  }

  void _update(VoiceStatus next) {
    if (next == status) return;
    status = next;
    _changes.add(next);
  }

  void _nextRider() {
    _riderTimer = Timer(const Duration(seconds: 1), () {
      final others = [
        for (final m in _room.status.members)
          if (m.id != _room.status.selfId) m.id,
      ];
      if (others.isEmpty) return _nextRider();
      final id = others[_turn++ % others.length];
      memberSpeaks(id, speaking: true);
      _riderTimer = Timer(const Duration(seconds: 2), () {
        memberSpeaks(id, speaking: false);
        _nextRider();
      });
    });
  }
}
