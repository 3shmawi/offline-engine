/// A pretend engine, to build and test an app without phones.
///
/// It follows the rules of the real API, but nothing leaves the app: the
/// "phones" are objects that share a [FakeAir].
library;

import 'package:offline_engine/src/fake.dart';

export 'src/fake.dart';
