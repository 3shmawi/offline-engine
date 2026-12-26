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

  /// Moves the phone too far away. It starts reconnecting, and so does
  /// somebody who is left behind alone. Two or more get a new host if they
  /// need one.
  void goOutOfRange() {
    if (_away) return;
    _away = true;
    _room?._goAway();
  }

  /// Brings the phone back. It gets its old id again. If its place was given
  /// away, it keeps reconnecting until somebody leaves.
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

  /// The ids of those who dropped out without leaving.
  final missing = <int>{};

  /// Back in range, but the room is full.
  final waiting = <_FakeRoom>[];
  int nextId = 1;

  /// Null for a moment after the host has gone.
  _FakeRoom? host;

  bool get isFull => members.length >= capacity;

  /// Whether the only phone here still looks for others.
  bool get isCutOff => members.length == 1 && missing.isNotEmpty;

  void add(_FakeRoom room) {
    if (members.isEmpty) host = room;
    _insert(room);
    publish();
  }

  void _insert(_FakeRoom room) => members
    ..add(room)
    ..sort((a, b) => a._id.compareTo(b._id));

  void comeBack(_FakeRoom room) {
    // It can't know who left while it was away, so it looks for all of them.
    if (members.isEmpty) missing.addAll(room.status.members.map((m) => m.id));
    missing.remove(room._id);
    isFull ? waiting.add(room) : add(room);
  }

  void remove(_FakeRoom room, {required bool left}) {
    waiting.remove(room);
    if (!members.remove(room)) return;
    if (!left) missing.add(room._id);
    if (waiting.isNotEmpty) _insert(waiting.removeAt(0));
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
      if (!isCutOff) {
        for (final m in members) {
          m._engine._tell('host_changed', '${next._id}');
        }
      }
      publish();
    });
  }

  void publish() {
    if (host == null || isCutOff) {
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
  Future<void> leave() async {
    if (status.state == RoomState.closed) return;
    _group.remove(this, left: true);
    _update(RoomState.closed, status.members);
    _engine
      .._room = null
      .._tell('room_closed');
    unawaited(_changes.close());
    for (final c in _channels.values) {
      unawaited(c._messages.close());
    }
  }

  RoomMember _asMember({required bool isHost}) => RoomMember(
    id: _id,
    name: _name,
    platform: _engine.platform,
    isHost: isHost,
  );

  void _update(RoomState state, List<RoomMember> members) {
    final next = RoomStatus(state: state, selfId: _id, members: members);
    if (next == status) return;
    status = next;
    _changes.add(next);
  }

  void _goAway() {
    _group.remove(this, left: false);
    // Somebody who was alone already doesn't notice.
    if (status.members.length > 1) {
      _update(RoomState.reconnecting, status.members);
    }
  }

  void _comeBack() {
    if (status.state == RoomState.closed ||
        _group.members.contains(this) ||
        _group.waiting.contains(this)) {
      return;
    }
    _group.comeBack(this);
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
    final message = RoomMessage(_room._id, Uint8List.fromList(bytes));
    for (final other in _room._group.members) {
      if (other == _room) continue;
      other._channels[(id, reliable)]?._messages.add(message);
    }
  }
}
