import 'dart:async';
import 'dart:typed_data';

import 'package:offline_engine/src/engine.dart';
import 'package:offline_engine/src/exceptions.dart';
import 'package:offline_engine/src/invite.dart';
import 'package:offline_engine/src/room.dart';

/// The place where fake phones can reach each other.
///
/// Give the same one to several [FakeOfflineEngine]s to play several phones in
/// one test.
final class FakeAir {
  /// With [riders], those people join every room that an engine creates, one
  /// after the other. Connecting and finding a new host each take [delay].
  new({this.riders = const [], this.delay = const Duration(milliseconds: 300)});

  /// The names of the people who join by themselves.
  final List<String> riders;

  /// How long connecting takes.
  final Duration delay;

  final _groups = <RoomInvite, _Group>{};

  /// Lets a pretend person open a room, so the app has one to join. The other
  /// [riders] join it too.
  Future<RoomInvite> openRoom({
    String roomName = 'Sunday ride',
    String hostName = 'Sara',
  }) async {
    final room = await FakeOfflineEngine(air: this)
        .createRoom(roomName: roomName, displayName: hostName);
    return room.invite;
  }
}

/// One pretend phone.
final class FakeOfflineEngine implements OfflineEngine {
  /// Phones on the same [air] can join each other's rooms.
  new({FakeAir? air, this.platform = MemberPlatform.android})
    : air = air ?? FakeAir();

  /// Where this phone is.
  final FakeAir air;

  /// What the others see. Android phones are asked first to replace a host.
  final MemberPlatform platform;

  /// Thrown once, by the next [createRoom] or [joinRoom].
  EngineException? nextFailure;

  final _diagnostics = StreamController<EngineDiagnostic>.broadcast();
  _FakeRoom? _room;
  Completer<void>? _waiting;
  Timer? _timer;
  bool _joining = false;
  bool _away = false;

  @override
  Room? get currentRoom => _room;

  @override
  Stream<EngineDiagnostic> get diagnostics => _diagnostics.stream;

  @override
  Future<Room> createRoom({
    required String roomName,
    required String displayName,
    int capacity = 8,
  }) async {
    if (capacity < 2 || capacity > 8) {
      throw ArgumentError.value(capacity, 'capacity', 'must be 2 to 8');
    }
    final invite = newInvite(roomName);
    await _connect();
    final group = _Group(invite, capacity, air.delay);
    air._groups[invite] = group;
    final room = _enter(group, displayName);
    unawaited(_bringRiders(invite, except: displayName));
    return room;
  }

  @override
  Future<Room> joinRoom(
    RoomInvite invite, {
    required String displayName,
  }) async {
    await _connect(join: true);
    final group = air._groups[invite];
    if (_away || group == null || group.host == null) {
      throw const RoomNotFoundException();
    }
    if (group.isFull) throw const RoomFullException();
    return _enter(group, displayName);
  }

  @override
  Future<void> cancelJoin() async {
    final waiting = _waiting;
    if (_joining && waiting != null && !waiting.isCompleted) {
      waiting.completeError(const JoinCancelledException());
    }
  }

  /// Moves the phone too far away. As a member it starts reconnecting. As the
  /// host it stays alone in the room and the others get a new host.
  void goOutOfRange() {
    if (_away) return;
    _away = true;
    _room?._goAway();
  }

  /// Brings the phone back. It gets its old id again.
  void comeBack() {
    if (!_away) return;
    _away = false;
    final room = _room;
    if (room != null) {
      Timer(air.delay, () {
        if (!_away) room._comeBack();
      });
    }
  }

  /// Ends the room for this phone, as when Bluetooth is switched off.
  void loseRoom() => _room?._close(CloseReason.lost);

  Future<void> _connect({bool join = false}) async {
    if (_room != null || _waiting != null) {
      throw StateError('Already in a room, or connecting to one');
    }
    _joining = join;
    final waiting = _waiting = Completer<void>();
    _timer = Timer(air.delay, waiting.complete);
    try {
      await waiting.future;
    } finally {
      _timer?.cancel();
      _waiting = null;
    }
    final failure = nextFailure;
    if (failure != null) {
      nextFailure = null;
      throw failure;
    }
  }

  Room _enter(_Group group, String name) {
    final room = _room = _FakeRoom(this, group, group.nextId++, name);
    group.add(room);
    _tell('room_joined', '${room._id}');
    return room;
  }

  Future<void> _bringRiders(RoomInvite invite, {required String except}) async {
    for (final (i, name) in air.riders.indexed) {
      if (name == except) continue;
      try {
        await FakeOfflineEngine(
          air: air,
          platform: i.isEven ? MemberPlatform.ios : MemberPlatform.android,
        ).joinRoom(invite, displayName: name);
      } on EngineException {
        return; // The room closed or is full.
      }
    }
  }

  void _tell(String event, [String detail = '']) =>
      _diagnostics.add(EngineDiagnostic(event, detail));
}

/// The phones of a room that can reach each other now.
final class _Group {
  new(this.invite, this.capacity, this.delay);

  final RoomInvite invite;
  final int capacity;
  final Duration delay;
  final members = <_FakeRoom>[];
  int nextId = 1;

  /// Null for a moment after the host has gone.
  _FakeRoom? host;

  bool get isFull => members.length >= capacity;

  void add(_FakeRoom room) {
    if (members.isEmpty) host = room;
    members
      ..add(room)
      ..sort((a, b) => a._id.compareTo(b._id));
    publish();
  }

  void remove(_FakeRoom room) {
    if (!members.remove(room)) return;
    if (host != room) return publish();
    host = null;
    if (members.isEmpty) return;
    publish();
    Timer(delay, () {
      if (host != null || members.isEmpty) return;
      final next = host = members.firstWhere(
        (m) => m._engine.platform == MemberPlatform.android,
        orElse: () => members.first,
      );
      for (final m in members) {
        m._engine._tell('host_changed', '${next._id}');
      }
      publish();
    });
  }

  void publish() {
    if (host == null) {
      for (final m in members) {
        m._update(RoomState.reconnecting, m.status.members);
      }
      return;
    }
    final list = List<RoomMember>.unmodifiable([
      for (final m in members) m._asMember(isHost: m == host),
    ]);
    for (final m in members) {
      m._update(RoomState.connected, list);
    }
  }
}

final class _FakeRoom implements Room {
  new(this._engine, this._group, this._id, this._name);

  final FakeOfflineEngine _engine;
  final _Group _group;
  final int _id;
  final String _name;
  final _changes = StreamController<RoomStatus>.broadcast();
  final _channels = <(int, bool), _FakeChannel>{};

  @override
  late RoomStatus status = RoomStatus(
    state: RoomState.reconnecting,
    selfId: _id,
    members: List.unmodifiable([_asMember(isHost: false)]),
  );

  @override
  RoomInvite get invite => _group.invite;

  @override
  Stream<RoomStatus> get statusChanges => _changes.stream;

  @override
  RoomChannel channel(int id, {bool reliable = true}) {
    if (id < 0 || id > 255) {
      throw ArgumentError.value(id, 'id', 'must be 0 to 255');
    }
    return _channels[(id, reliable)] ??= _FakeChannel(
      this,
      id,
      reliable: reliable,
    );
  }

  @override
  Future<void> leave() async => _close(CloseReason.left);

  RoomMember _asMember({required bool isHost}) => RoomMember(
    id: _id,
    name: _name,
    platform: _engine.platform,
    isHost: isHost,
  );

  void _update(RoomState state, List<RoomMember> members, [CloseReason? why]) {
    final next = RoomStatus(
      state: state,
      selfId: _id,
      members: members,
      closeReason: why,
    );
    if (next == status) return;
    status = next;
    _changes.add(next);
  }

  void _goAway() {
    final wasHost = _group.host == this;
    _group.remove(this);
    if (wasHost) {
      _update(
        RoomState.connected,
        List.unmodifiable([_asMember(isHost: true)]),
      );
    } else {
      _update(RoomState.reconnecting, status.members);
    }
  }

  void _comeBack() {
    if (status.state == RoomState.closed || _group.members.contains(this)) {
      return;
    }
    if (_group.isFull) return _close(CloseReason.lost);
    _group.add(this);
  }

  void _close(CloseReason why) {
    if (status.state == RoomState.closed) return;
    _group.remove(this);
    _update(RoomState.closed, status.members, why);
    _engine
      .._room = null
      .._tell('room_closed', why.name);
    unawaited(_changes.close());
    for (final c in _channels.values) {
      unawaited(c._messages.close());
    }
  }
}

final class _FakeChannel implements RoomChannel {
  new(this._room, this.id, {required this.reliable});

  final _FakeRoom _room;
  final _messages = StreamController<RoomMessage>.broadcast();

  @override
  final int id;

  @override
  final bool reliable;

  @override
  Stream<RoomMessage> get messages => _messages.stream;

  @override
  Future<void> send(Uint8List bytes) async {
    if (bytes.length > RoomChannel.maxMessageBytes) {
      throw ArgumentError.value(
        bytes.length,
        'bytes',
        'at most ${RoomChannel.maxMessageBytes}',
      );
    }
    if (_room.status.state != RoomState.connected) {
      throw const NotConnectedException();
    }
    if (_room._engine._away) return; // A host alone: nobody hears it.
    final message = RoomMessage(_room._id, Uint8List.fromList(bytes));
    for (final other in _room._group.members) {
      if (other == _room) continue;
      other._channels[(id, reliable)]?._messages.add(message);
    }
  }
}
