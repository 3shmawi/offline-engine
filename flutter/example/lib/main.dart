import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:offline_engine/fake.dart';
import 'package:offline_engine/offline_engine.dart';
import 'package:offline_voice/fake.dart';
import 'package:offline_voice/offline_voice.dart';

void main() {
  // The only place that knows the engine is a fake. The rest of the app uses
  // the real API, so this is what changes when the real engine is ready.
  final air = FakeAir(riders: ['Sara', 'Omar', 'Nour']);
  runApp(
    ExampleApp(
      engine: FakeOfflineEngine(air: air),
      voice: FakeOfflineVoice(ridersTalk: true),
      // Stands in for the camera that scans a friend's QR code.
      scan: () async => (await air.openRoom()).encode(),
    ),
  );
}

/// The example.
class ExampleApp extends StatelessWidget {
  /// Runs on any [engine] and [voice].
  const new({
    required this.engine,
    required this.voice,
    required this.scan,
    super.key,
  });

  /// Opens and joins rooms.
  final OfflineEngine engine;

  /// Starts talking.
  final OfflineVoice voice;

  /// Returns the text of a QR code.
  final Future<String> Function() scan;

  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'Offline engine example',
    theme: ThemeData(colorSchemeSeed: Colors.teal),
    home: HomePage(engine: engine, voice: voice, scan: scan),
  );
}

/// Create or join.
class HomePage extends StatefulWidget {
  /// Made by [ExampleApp].
  const new({
    required this.engine,
    required this.voice,
    required this.scan,
    super.key,
  });

  /// Opens and joins rooms.
  final OfflineEngine engine;

  /// Starts talking.
  final OfflineVoice voice;

  /// Returns the text of a QR code.
  final Future<String> Function() scan;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  bool _busy = false;

  Future<void> _open(Future<Room> Function() connect) async {
    setState(() => _busy = true);
    try {
      final room = await connect();
      final voice = await widget.voice.start(room);
      if (!mounted) return;
      await Navigator.of(context).push(
        MaterialPageRoute<void>(
          builder: (_) => RoomPage(room: room, voice: voice),
        ),
      );
    } on JoinCancelledException {
      // The user did it.
    } on EngineException catch (e) {
      // For example the room, when only the microphone was refused.
      await widget.engine.currentRoom?.leave();
      _say(explain(e));
    } on FormatException {
      _say('This code is not a room.');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _say(String text) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text)));
  }

  Future<Room> _join() async {
    final invite = RoomInvite.decode(await widget.scan());
    return await widget.engine.joinRoom(invite, displayName: 'Mo');
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Offline engine example')),
    body: Center(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        spacing: 12,
        children: _busy
            ? [
                const CircularProgressIndicator(),
                TextButton(
                  onPressed: widget.engine.cancelJoin,
                  child: const Text('Cancel'),
                ),
              ]
            : [
                FilledButton(
                  onPressed: () => _open(
                    () => widget.engine.createRoom(
                      roomName: 'My ride',
                      displayName: 'Mo',
                    ),
                  ),
                  child: const Text('Create a room'),
                ),
                OutlinedButton(
                  onPressed: () => _open(_join),
                  child: const Text("Join Sara's room"),
                ),
              ],
      ),
    ),
  );
}

/// What to tell the user. The compiler checks that no case is missing.
String explain(EngineException e) => switch (e) {
  PermissionDeniedException() => 'Allow the permission in the settings.',
  RadioUnavailableException() => 'Switch on Bluetooth and Wi-Fi.',
  RoomNotFoundException() => 'Room not found. Move closer and try again.',
  RoomFullException() => 'The room is full.',
  VersionMismatchException() => 'Update the app on both phones.',
  NotConnectedException() => 'Not connected. Try again.',
  JoinCancelledException() => 'Cancelled.',
};

/// Who is here, the talk button and a message.
class RoomPage extends StatefulWidget {
  /// Shows [room] with its [voice].
  const new({required this.room, required this.voice, super.key});

  /// The open room.
  final Room room;

  /// The running voice.
  final VoiceSession voice;

  @override
  State<RoomPage> createState() => _RoomPageState();
}

class _RoomPageState extends State<RoomPage> {
  static const _chat = 1;
  late final StreamSubscription<RoomStatus> _closed;
  late final StreamSubscription<RoomMessage> _messages;

  @override
  void initState() {
    super.initState();
    _closed = widget.room.statusChanges.listen((s) {
      if (mounted && s.state == RoomState.closed) Navigator.of(context).pop();
    });
    _messages = widget.room.channel(_chat).messages.listen((m) {
      if (!mounted) return;
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(utf8.decode(m.bytes))));
    });
  }

  @override
  void dispose() {
    unawaited(_closed.cancel());
    unawaited(_messages.cancel());
    super.dispose();
  }

  Future<void> _wave() async {
    final messenger = ScaffoldMessenger.of(context);
    try {
      await widget.room.channel(_chat).send(utf8.encode('Hello!'));
      messenger.showSnackBar(const SnackBar(content: Text('Sent')));
    } on EngineException catch (e) {
      messenger.showSnackBar(SnackBar(content: Text(explain(e))));
    }
  }

  @override
  Widget build(BuildContext context) => StreamBuilder(
    stream: widget.room.statusChanges,
    initialData: widget.room.status,
    builder: (context, _) => StreamBuilder(
      stream: widget.voice.statusChanges,
      initialData: widget.voice.status,
      builder: (context, _) => _page(widget.room.status, widget.voice.status),
    ),
  );

  Widget _page(RoomStatus room, VoiceStatus voice) {
    final onAir = voice.speaking.contains(room.selfId);
    final pushToTalk = voice.mode == VoiceMode.pushToTalk;
    return Scaffold(
      appBar: AppBar(
        title: Text(widget.room.invite.roomName),
        automaticallyImplyLeading: false,
        actions: [
          IconButton(
            onPressed: _wave,
            tooltip: 'Say hello',
            icon: const Icon(Icons.waving_hand),
          ),
          IconButton(
            onPressed: widget.room.leave,
            tooltip: 'Leave',
            icon: const Icon(Icons.logout),
          ),
        ],
      ),
      body: Column(
        children: [
          if (room.state == RoomState.reconnecting)
            const ListTile(
              leading: Icon(Icons.sync),
              title: Text('Reconnecting…'),
            ),
          if (voice.state == VoiceState.interrupted)
            const ListTile(
              leading: Icon(Icons.phone),
              title: Text('Paused by a phone call'),
            ),
          Expanded(
            child: ListView(
              children: [
                for (final m in room.members)
                  ListTile(
                    leading: Icon(
                      voice.speaking.contains(m.id)
                          ? Icons.volume_up
                          : Icons.person,
                    ),
                    title: Text(
                      m.id == room.selfId ? '${m.name} (you)' : m.name,
                    ),
                    subtitle: Text(m.isHost ? 'Host' : m.platform.name),
                  ),
              ],
            ),
          ),
          SwitchListTile(
            title: const Text('Open mic'),
            value: !pushToTalk,
            onChanged: (open) => widget.voice.setMode(
              open ? VoiceMode.openMic : VoiceMode.pushToTalk,
            ),
          ),
          SwitchListTile(
            title: const Text('Mute'),
            value: voice.muted,
            onChanged: (muted) => widget.voice.setMuted(muted: muted),
          ),
          if (pushToTalk)
            Padding(
              padding: const EdgeInsets.all(24),
              child: Listener(
                onPointerDown: (_) => widget.voice.setTalking(talking: true),
                onPointerUp: (_) => widget.voice.setTalking(talking: false),
                onPointerCancel: (_) => widget.voice.setTalking(talking: false),
                child: CircleAvatar(
                  radius: 56,
                  backgroundColor: onAir ? Colors.red : Colors.teal,
                  foregroundColor: Colors.white,
                  child: Text(onAir ? 'On air' : 'Hold to talk'),
                ),
              ),
            ),
        ],
      ),
    );
  }
}
