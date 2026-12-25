import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:offline_engine/fake.dart';
import 'package:offline_engine/offline_engine.dart';
import 'package:offline_engine_example/main.dart';
import 'package:offline_voice/fake.dart';

void main() {
  late FakeAir air;
  late FakeOfflineEngine engine;
  late FakeOfflineVoice voice;

  Future<void> start(WidgetTester tester, {String? code}) async {
    air = FakeAir(riders: ['Sara', 'Omar']);
    engine = FakeOfflineEngine(air: air);
    voice = FakeOfflineVoice();
    await tester.pumpWidget(
      ExampleApp(
        engine: engine,
        voice: voice,
        scan: () async => code ?? (await air.openRoom()).encode(),
      ),
    );
  }

  Future<void> create(WidgetTester tester) async {
    await tester.tap(find.text('Create a room'));
    await tester.pumpAndSettle();
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();
  }

  testWidgets('create, talk, reconnect and leave', (tester) async {
    await start(tester);
    await create(tester);
    expect(find.text('Mo (you)'), findsOneWidget);
    expect(find.text('Sara'), findsOneWidget);
    expect(find.text('Omar'), findsOneWidget);

    final press = await tester.press(find.text('Hold to talk'));
    await tester.pump();
    expect(find.text('On air'), findsOneWidget);
    await press.up();
    await tester.pump();
    expect(find.text('On air'), findsNothing);

    voice.current!.memberSpeaks(2, speaking: true);
    await tester.pump();
    expect(find.byIcon(Icons.volume_up), findsOneWidget);
    voice.current!.phoneCall(active: true);
    await tester.pump();
    expect(find.text('Paused by a phone call'), findsOneWidget);

    await tester.tap(find.byTooltip('Say hello'));
    await tester.pumpAndSettle();
    expect(find.text('Sent'), findsOneWidget);

    await tester.tap(find.byTooltip('Leave'));
    await tester.pumpAndSettle();
    expect(find.text('Create a room'), findsOneWidget);
    expect(voice.current, isNull);
  });

  testWidgets('join, lose the group and find it again', (tester) async {
    await start(tester);
    await tester.tap(find.text("Join Sara's room"));
    await tester.pump(air.delay);
    await tester.pump(air.delay);
    await tester.pumpAndSettle();
    expect(find.text('Sunday ride'), findsOneWidget);
    engine.goOutOfRange();
    await tester.pumpAndSettle();
    expect(find.text('Reconnecting…'), findsOneWidget);
    engine.comeBack();
    await tester.pump(air.delay);
    await tester.pumpAndSettle();
    expect(find.text('Reconnecting…'), findsNothing);
  });

  testWidgets('another QR code is not a room', (tester) async {
    await start(tester, code: 'https://example.com');
    await tester.tap(find.text("Join Sara's room"));
    await tester.pumpAndSettle();
    expect(find.text('This code is not a room.'), findsOneWidget);
  });

  testWidgets('a refused microphone closes the room again', (tester) async {
    await start(tester);
    voice.nextFailure = const PermissionDeniedException({
      EnginePermission.microphone,
    });
    await create(tester);
    expect(find.text('Allow the permission in the settings.'), findsOneWidget);
    expect(engine.currentRoom, isNull);
  });
}
