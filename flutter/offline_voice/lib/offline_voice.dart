/// Live group voice in a room of `offline_engine`.
///
/// The sound itself never passes through Dart: the app starts and stops it and
/// shows who is talking.
///
/// The real voice is not connected yet. Build and test against the fake one in
/// `package:offline_voice/fake.dart`.
library;

export 'src/voice.dart';
