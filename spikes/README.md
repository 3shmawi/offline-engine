# Stage 1 — connectivity spike apps

Two small **native** test apps (no Flutter) that answer one question before any engine code is written:

> Can Android and iPhone exchange voice-like traffic (70-byte packets, 50/s per sender, forwarded through a host) reliably enough, with the screen locked and a Bluetooth headset in a call?

They measure; they don't try to be the product.

**Fastest start:** each app has **Quick test** buttons. Tap the same test on an Android phone (it hosts) and an iPhone (it joins). After 3 minutes both show PASS/FAIL. See `docs/testing.md` → Quick test.

**How far does each link reach?** The **Range test** buttons run a guided 12-minute walk per link (10, 30 and 50 m) and show the voice lost at each stop. See `docs/testing.md` → Range test.

The protocol is in [PROTOCOL.md](PROTOCOL.md). The field procedure is in [../docs/testing.md](../docs/testing.md).

| | Android (`android-spike/`) | iPhone (`ios-spike/`) |
|---|---|---|
| BLE L2CAP host | yes | yes (Android can't discover it while it's in the background — that is part of what we test) |
| BLE L2CAP member | yes | yes |
| Wi-Fi hotspot host | yes (local-only hotspot) | **no** (iOS apps can't create hotspots) |
| Wi-Fi member | yes | yes (joins the Android hotspot) |
| Call-mode audio load (HFP headset) | "Headset load" checkbox | "Audio session" toggle (on by default — it is also what keeps the app running when locked) |
| Keeps running locked | foreground service + wake lock | `audio` + Bluetooth background modes |
| Wi-Fi signal and band in the logs | as member only | **no** (iOS gives apps neither) |
| Logs | Share logs → zip | Share logs → zip, or the Files app → OE Spike → logs |
| Minimum OS | Android 10 (API 29) | iOS 16 |

## Build and install

### Android

**Play internal testing** (like TestFlight; installs from the Play Store): one-time setup in [docs/play-internal.md](../docs/play-internal.md), then **Actions → "Play internal testing (Android spike)" → Run workflow**.

Or sideload, either way:
- **Download the APK** from the latest *Stage 1 spike* GitHub Actions run (artifact `oe-spike-android-apk`), or
- **Build it locally:**
  ```bash
  cd spikes/android-spike
  ./gradlew assembleDebug
  ```

  The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

Install it with `adb install -r app-debug.apk`, or copy it to the phone and open it.

### iPhone: TestFlight (no Mac needed)

Do the one-time setup in [docs/testflight.md](../docs/testflight.md) (API key secrets, bundle ID, app record). Then run **Actions → "TestFlight (iOS spike)" → Run workflow** and install from the TestFlight app.

### iPhone: build locally instead (needs a Mac with Xcode 16+)

1. Install XcodeGen:
   ```bash
   brew install xcodegen
   ```
2. Generate and open the project:
   ```bash
   cd spikes/ios-spike
   xcodegen generate
   open OESpike.xcodeproj
   ```
3. In Xcode, open target **OESpike** → **Signing & Capabilities**:
   - Choose your team.
   - Change the bundle identifier to something unique (for example `com.<you>.oespike`).
   - Keep the **Hotspot Configuration** capability. It needs a paid Apple Developer account.
4. Plug in each iPhone and press Run. You can also distribute through TestFlight if you prefer.

## Tests

| What | Command |
|---|---|
| Android unit tests (packet vectors, framing, metrics, node) | `cd spikes/android-spike && ./gradlew testDebugUnitTest` |
| iOS core unit tests (same vectors; runs on macOS or Linux) | `swift test --package-path spikes/ios-spike/SpikeCore` |
| Analysis tool and reference codec | `python3 -m pytest tools/harness` |
| Regenerate the shared test vectors | `python3 tools/harness/gen_vectors.py` |

CI (`.github/workflows/spike.yml`) runs all of these, lints the Android app, and compiles the iOS app for the simulator.

**Device behaviour cannot be tested in CI.** It is tested by hand, following `docs/testing.md`, with records kept in `evidence/stage-1/`.

## Analysing logs

```bash
python3 tools/harness/analyze.py path/to/oe-spike-logs-*.zip --distance 30 --markdown evidence/stage-1/data/summary.md
```

This prints one row per device session: loss, RTT p50/p95/max, jitter, disconnects, longest reconnect, battery %/h. Each row gets a PASS / FAIL / INCOMPLETE verdict against test T5. A range test also gets one row per stop.
