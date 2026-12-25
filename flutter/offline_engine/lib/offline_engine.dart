/// Rooms and messages between nearby phones, without internet.
///
/// The real engine is not connected yet. Build and test against the fake one
/// in `package:offline_engine/fake.dart`.
library;

export 'src/engine.dart';
export 'src/exceptions.dart';
export 'src/invite.dart' hide newInvite;
export 'src/room.dart';
