# Offline Communication Engine — Technical & Product Assessment

**Date:** 2026-11-28
**Status:** Evaluation only. No code was written and no repository was changed.
**Recommendation:** **CONDITIONAL GO, with a narrower scope than proposed.** Build the Cycling Intercom on a small purpose-built engine. Gate everything on a 2–3 week native connectivity spike with hard kill criteria. Do **not** build or sell a general-purpose "Offline Communication SDK" until a second product needs it.

### How sure each claim is

| Tag | Meaning |
|---|---|
| **[OFFICIAL]** | Taken from the vendor's or platform's own documentation |
| **[CLAIM]** | A package README, store listing or marketing page says so. Not checked in source or on a device |
| **[REPORTED]** | Third-party developers report it (forums, issues). Anecdotal |
| **[INFERENCE]** | My engineering judgement from how the APIs are built. Needs a test |
| **[UNVERIFIED]** | Nobody, including us, has shown it working. It must go into the spike |

We have run **no** device experiments. Every performance number below is a target, not a measurement.

---

## Deliverable 1 — Executive Assessment

### The short answer

The idea is technically possible, but it is harder and narrower than the brief assumes. The commercial case for an intercom app is modest, and the case for a standalone SDK is weak today.

The project is worth a **bounded experiment** because nobody I found offers a clear, reliable and reusable version of this (corrected 2026-12-24: Murmur already offers the feature itself):

> Real-time group voice between **mixed Android and iPhone** devices, with **no internet and no extra hardware**, that keeps working with the **screen locked** and a **Bluetooth headset** connected.

- **Murmur** offers BLE mesh voice for up to 16 people, with hands-free kit support [CLAIM]. **Corrected 2026-12-24:** it is not iOS-only. It is on [Android too](https://play.google.com/store/apps/details?id=uk.co.hippocamp.murmur), and the owner used it between an iPhone and an Android phone. The voice was noisy and hard to understand on that ride. So the feature exists already; our advantage has to be clear, reliable voice and a reusable engine.
- **Ditto, Bridgefy and bitchat** show cross-platform offline *data* works over BLE. None of them do real-time voice.

That gap is real. It also exists for a reason: the platforms make it hard.

### The five facts that shape everything

1. **Only three radio paths link an iPhone and an Android phone directly. Each has a catch.**
   - **Bluetooth LE** (GATT or L2CAP channels): works today and can run in the background. Throughput is low: Ditto quotes about 20 kB/s typical on mobile [OFFICIAL – Ditto docs]. A backgrounded iPhone **cannot be discovered by Android**, because iOS moves its service UUIDs into an Apple-only "overflow" area [OFFICIAL – CoreBluetooth headers; REPORTED – Apple forums].
   - **Wi-Fi Aware** (iOS 26+, iPhone 12+): Apple added it under EU interoperability rules [OFFICIAL]. It requires pairing through DeviceDiscoveryUI or AccessorySetupKit. Developers report that **iPhone–Android pairing does not work reliably**, with no confirmed fix as of this research [REPORTED]. Android support depends on the chipset.
   - **Android Local-Only Hotspot + iPhone joins it** (app-controlled join via `NEHotspotConfiguration`): gives high bandwidth and plain UDP. Only an **Android** phone can host [INFERENCE – standard APIs; must be tested].
2. **Several technologies in the brief do not work across platforms.**
   - Bluetooth Classic: iOS gives no third-party access outside MFi.
   - Wi-Fi Direct: iOS does not support it.
   - Multipeer Connectivity: Apple-only, and **deprecated** in the iOS 27 SDK in favour of Network framework [OFFICIAL].
   - Google Nearby Connections: the iOS Swift package supports only **Wi-Fi LAN**, so devices need a shared access point [OFFICIAL/REPORTED].
3. **The popular Flutter "nearby" packages cannot connect iOS to Android by design.** `flutter_nearby_connections` and `_plus` use Nearby Connections on Android and Multipeer on iOS. Those are two incompatible protocols [OFFICIAL – package docs].
4. **iOS background rules force a design choice.** An iOS app cannot start recording from the background. Background push-to-talk therefore means keeping one audio session running for the whole ride and gating transmission in software. Apple's PushToTalk framework doesn't help offline: it wakes the app for incoming audio via APNs, which needs internet [OFFICIAL]. The same rule makes the "hybrid mode" requirement a hard architectural constraint. **Switching between Open Mic and PTT must never restart the audio session.**
5. **Bluetooth headsets compete for the same radio.** Using the headset microphone forces HFP: 16 kHz mSBC, or 8 kHz CVSD on older headsets. The phone's single 2.4 GHz Bluetooth radio then carries SCO voice to the headset and BLE traffic to the group at the same time. This is the **single biggest unverified risk** for a BLE-based design [INFERENCE].

### The biggest risks, ranked

| # | Risk | Likelihood | Impact | How we find out |
|---|---|---|---|---|
| R1 | BLE cannot carry 8-person voice through the host while an HFP headset is active (bandwidth, coexistence, jitter) | Medium–High | Fatal for a BLE-only design | Stage 1 spike, test T5 |
| R2 | Real range with phones in jersey pockets is 20–40 m, not 50–100 m. Group rides spread further than that | High | Product-level: users find it unreliable | Outdoor test T13 in the first month |
| R3 | Android cannot rediscover or rejoin a host iPhone that is in the background | High (platform rule) | Reconnection gaps in mixed groups | Design around it: prefer an Android host |
| R4 | Android battery killers (Xiaomi, Oppo, some Samsung) stop the foreground service | Medium | Dropouts | Device matrix testing |
| R5 | Wi-Fi Aware interop stays broken | High in the short term | Lose the best long-term transport | Track it; don't depend on it for the MVP |
| R6 | Consumer willingness to pay is low. Free internet-based options exist (Zello, WhatsApp/Discord calls, Sena RideConnected, Cardo app) | High | Weak business | Validate demand in parallel with the spike |
| R7 | Building two native stacks (Kotlin + Swift) is costly for a Flutter-centred team | Medium | Schedule | Keep the native surface small; share the protocol core |

### What existing products already solve

| Need | Already solved by | Gap |
|---|---|---|
| Group voice for riders, long range | Cardo DMC / Sena Mesh hardware: about $350–500 per rider, up to 15 riders, km-scale range | Costs money and needs hardware on every helmet |
| Group voice with cellular coverage | Zello, Sena RideConnected, Cardo app, WhatsApp/Discord, Uniq Intercom (WebRTC) | Needs internet |
| Offline voice, iPhone and Android | Murmur (BLE mesh, 16 people); corrected 2026-12-24 | Noisy and hard to understand on the owner's one ride; no SDK found |
| Offline voice, unclear platforms | EmCon, AirTalkie, Walkie Talkie Offline, DirectTalk, bitTalk | Mostly single-platform or unproven. EmCon claims split-and-rejoin |
| Offline cross-platform **data/messaging** | bitchat (public domain, BLE mesh, iOS↔Android protocol-compatible), Bridgefy SDK (commercial), Ditto SDK (enterprise sync) | No real-time audio |
| Same-platform P2P data | Nearby Connections (Android), Network framework / Multipeer (Apple) | Not cross-platform offline |

**Trailcall:** I could not find a product by this name. Please send a link if you meant a specific app. The closest matches were EmCon, Crew Relay Chat, Cupwire and TraiLink. TraiLink is a hardware tracker companion, not voice.

### What could set us apart (realistically)

1. **Clear, reliable mixed Android/iPhone offline voice with no hardware.** Corrected 2026-12-24: Murmur already connects both platforms, so the gap is quality, reliability and reuse, not the feature.
2. **Connectivity-agnostic voice.** This challenges one of your assumptions. A cyclist does not care whether audio goes over BLE, Wi-Fi or LTE; they care that it doesn't drop. Most group rides happen *with* some coverage. An intercom that uses **local radio when riders are close and a cellular relay when they spread out** beats both Murmur (offline only) and Zello (online only). The **engine** should stay offline-first. The **product** should not refuse internet when it is available. I recommend keeping cellular fallback out of the MVP but designing the transport interface so it can be added.
3. **Works with the headsets cyclists already wear** (Shokz bone conduction, AirPods), compared against $400 helmet units.

### Verdict and reasoning

**CONDITIONAL GO.** Conditions:

1. **Stage 1 must pass:** Android↔iPhone voice-grade links with the screen locked (see Gate G1). If neither BLE nor the hotspot transport passes, the result is **NO-GO**. Stop there, after about three weeks.
2. **Re-scope the "Engine/SDK" ambition.** Build it as a well-separated internal engine with a clean API. Treat external SDK productization as a *later* option. Developer-tool businesses in this space are crowded (Ditto) or thin (Bridgefy, open-source bitchat). The only defensible SDK feature would be offline cross-platform real-time voice. That needs to be proven in our own app first.
3. **Run a cheap demand check in parallel:** a landing page, cycling-club interviews, and a waitlist. This answers "will anyone pay?" before Stage 3.

---

## Deliverable 2 — Competitive & Technology Analysis

### 2.1 Apps

| Product | Platforms | iOS↔Android | Internet | Group size | Audio | Background | BT headset | Mesh | Status / licence | Evidence |
|---|---|---|---|---|---|---|---|---|---|---|
| [Murmur](https://apps.apple.com/app/id1468540385) | iOS 13+, [Android](https://play.google.com/store/apps/details?id=uk.co.hippocamp.murmur) | Yes: used by the owner (corrected 2026-12-24) | No | 16 | Yes, BLE | Implied | Yes (hands-free kits) | Yes (BLE) | Commercial. Live, low traction | [CLAIM] store listing |
| [EmCon](https://www.producthunt.com/p/emcon) | Unclear | Unknown | Claims offline | Groups | PTT + voice detection | Unknown | Unknown | Split/rejoin claimed | Commercial, new | [CLAIM] |
| [AirTalkie / Walkie Talkie Offline](https://apps.apple.com/us/app/-/id6755522390) | iOS (others unclear) | Unknown | No | Unknown | PTT | Unknown | Unknown | No | Commercial | [CLAIM] |
| [bitTalk – Mesh Voice & Chat](https://apps.apple.com/us/app/-/id6749445251) | iOS | Unknown | No | Unknown | Yes | Unknown | Unknown | Claimed | Commercial, new | [CLAIM] |
| [Crew Relay Chat](https://apps.apple.com/us/app/id1589626256) | iOS | Unknown | Mixed | Group | Yes | Unknown | Yes | No | Commercial | [CLAIM] |
| [Uniq Intercom](https://apps.apple.com/app/id6760282840) | iOS | — | **Required** (WebRTC) | Group | Yes | Yes | Yes | No | Commercial | [CLAIM] |
| Zello, Sena RideConnected, Cardo Connect | iOS + Android | Yes | **Required** | Large | Yes | Yes | Yes | No | Mature | [OFFICIAL] |
| [Cardo DMC](https://cardosystems.com/blogs/cardo-blog/best-motorcycle-bluetooth-intercoms) / Sena Mesh | Dedicated hardware | n/a | No | 15+ | Yes | n/a | It is the headset | Yes (proprietary) | Mature, $350–500 per unit | [OFFICIAL] |

### 2.2 SDKs, packages and open source

| Solution | Platforms | iOS↔Android offline | Multi-device | Streaming | Audio | Background | Mesh | Maintenance | Licence | Key limitations |
|---|---|---|---|---|---|---|---|---|---|---|
| [Google Nearby Connections](https://developers.google.com/nearby/connections/swift/get-started) | Android (mature); iOS/macOS Swift package | **No in practice.** iOS medium is Wi-Fi LAN only; BLE-on-iOS is an open issue | Yes (Star / Cluster / P2P strategies) | Yes (stream payloads) | No codec, bytes only | Android with foreground service | No | Active (docs updated Aug 2025) | Apache-2.0 | iOS needs a shared AP. Repo says "not an officially supported Google product" |
| [Multipeer Connectivity](https://developer.apple.com/documentation/multipeerconnectivity) | Apple only | No | Up to 8 peers | Yes | Bytes | Poor | No | **Deprecated (iOS 27 SDK)** | Proprietary | Flakiness reported on iOS 26 [REPORTED] |
| Apple Network framework (NetworkConnection / Listener / Browser, peer-to-peer over AWDL) | Apple only | No (except via Wi-Fi Aware) | Yes | Yes (UDP/TCP/QUIC) | Bytes | With audio background mode | No | Active, the strategic API | Proprietary | AWDL range about 35 m average (Ditto) |
| [Apple Wi-Fi Aware framework](https://www.heise.de/en/news/Peer-to-peer-WLAN-by-order-of-the-EU-Apple-integrates-Wi-Fi-Aware-10446649.html) | iOS 26+, iPhone 12+ | **On paper yes; reported broken** ([forum thread](https://developer.apple.com/forums/thread/790195)) | Yes | Yes | Bytes | Unknown | No | New | Proprietary | Pairing required via system UI |
| Android Wi-Fi Aware (`WifiAwareManager`) | Android 8+, hardware-dependent | See above | Yes | Yes | Bytes | Foreground service | No | Active | AOSP | Fragmented device support |
| CoreBluetooth / Android BLE (GATT + L2CAP CoC) | Both (L2CAP: iOS 11+, Android 10+) | **Yes** — the proven baseline | iOS central ~8 links; Android typically 4–7+ (varies by device) | Yes, low bandwidth | Bytes | **Yes**, with caveats (background advertising on iOS) | DIY | Platform APIs | Proprietary | ~20 kB/s typical; jitter reported on L2CAP ([Nordic thread](https://devzone.nordicsemi.com/f/nordic-q-a/129090)) |
| [flutter_nearby_connections](https://pub.dev/packages/flutter_nearby_connections) / [_plus](https://pub.dev/packages/flutter_nearby_connections_plus) | Android + iOS | **No** (Nearby on Android, Multipeer on iOS) | Yes | Messages | No | No | No | Original stale; `_plus` fork maintained | MIT | Disqualified for our core use case |
| [flutter_mesh_network](https://pub.dev/packages/flutter_mesh_network) | Android 8+ / iOS 13+ | Possibly over BLE [UNVERIFIED] | Yes | Messages | No | Unknown | Yes (claimed) | v0.1.3, unverified publisher, few downloads | MIT | Too immature to depend on. Useful as reference code. I did not audit its GitHub source |
| [airpass](https://pub.dev/packages/airpass) | Built on Nearby | No (inherits Nearby's iOS limit) | Yes | Store-and-forward | No | — | Yes | v0.0.1 | — | Experimental |
| [Bridgefy SDK](https://bridgefy.me/SDK/) | iOS, Android, RN, Flutter | **Yes** [CLAIM] | Yes | Messages | **No** | Partial | Yes (BLE) | Active, commercial | Proprietary, licence key per bundle ID, time-limited | Messaging only. Vendor lock-in |
| [Ditto](https://docs.ditto.live/sync/concepts/transports-overview) | Many | **Yes**, over BLE [OFFICIAL] | Yes | CRDT sync | **No** | Yes | Yes | Active, well-funded | Commercial, contract pricing | Built for data sync, not low-latency media |
| [bitchat](https://github.com/permissionlesstech) (iOS + Android ports) | iOS, Android | **Yes**, protocol-compatible [CLAIM] | Yes | Messages | **No** | Yes | Yes (TTL 7, store-and-forward) | Very active | **Public domain** | No external security review. Valuable as a reference for cross-platform BLE framing and background behaviour |
| WebRTC (`flutter_webrtc`, libwebrtc) | Both | Only over an IP path (e.g. hotspot) | Yes | Yes | **Yes** (Opus, AEC/NS/AGC, jitter buffer) | Yes with audio mode | No | Very active | BSD | Cannot run over BLE. Needs signaling and ICE even on a LAN. Large binary |
| libopus | Both (C) | n/a | n/a | n/a | Codec | n/a | n/a | Mature | BSD | — |

**Not covered in depth:** goTenna and Meshtastic (LoRa hardware, text only), Briar (Android only), Berkanan (BLE, iOS-centric), FireChat (dead), Hype SDK (dormant). None changes the conclusion.

**What this table means:** for our requirement (iOS↔Android, offline, real-time audio), **no existing SDK or package solves the transport plus audio problem.** The only reusable assets are the **platform BLE / Wi-Fi APIs**, **libopus**, the **platform voice-processing units**, and **reference code** from bitchat (BLE framing and background behaviour) and Nearby Connections (Android connection strategies).

---

## Deliverable 3 — Flutter Kit Audit

**Repository inspected:** [3shmawi/flutter-project-kit](https://github.com/3shmawi/flutter-project-kit), commit `d78e6ac`, 2026-11-24. Shallow clone, read-only, not modified.
**Files read:** README, LICENSE, CHANGELOG, `new_project.sh`, the generator workflows, the CI templates, `templates/base` (CLAUDE.md, bootstrap, `core/`, security tests), and the monitoring templates.

### What the Kit actually is

It is **an app generator, not a library.**
- `new_project.sh` (locally) or the *Create project* workflow (on a GitHub macOS runner) renders `templates/` into a **new store-ready Flutter app repository**.
- `scripts/kit_sync.sh` and a weekly *kit-sync* PR then 3-way merge kit changes into every generated app.

Every generated app gets:
- **Choices at creation:** flavors; `simple`/`layered` architecture; bloc/riverpod/none; Supabase/Firebase/none backend; Sentry/Clarity/none monitoring; GitHub Actions (public) or Codemagic (private) CI.
- **Built in:** PostHog analytics behind a consent sheet, go_router deep links, an update gate, Arabic/English with RTL, `very_good_analysis` lints, and golden, security and accessibility tests.
- **Release pipeline:** a merge to `main` releases to Play and App Store Connect, with conventional-commit versioning and Sentry symbols.
- **Website and agent setup:** privacy and delete-account pages, a `CLAUDE.md`, and EGM design-review rules.

So the useful question is not "use the Kit for the engine?" — it can't produce a package. It is:
- **(a)** Generate the Intercom app with it.
- **(b)** Borrow specific CI and quality pieces for the engine repo.

### Decision: Option 4 — keep the Engine separate; generate the apps with the Kit

| Option | Verdict | Why |
|---|---|---|
| Use the Kit directly for the Engine | **No** | The Kit only creates app repos: flavors, store release on merge, website, backend, analytics. An SDK needs none of that, and the release workflow would try to publish it to the stores |
| Extend the Kit with a "plugin/SDK" template now | **Not now** | Premature. We have one SDK and its shape is unknown until Stage 2. Revisit after Stage 4 |
| Use selected components in the Engine repo | **Yes, a small set** | See the table below |
| **Engine separate; Intercom app generated by the Kit** | **Chosen** | The engine stays free of Flutter-app dependencies and usable from native Kotlin/Swift. The app gets the whole store, CI and monitoring pipeline at no cost |

### Reuse map

| Kit component (path) | Intercom app (Stage 5) | Engine repo | Notes |
|---|---|---|---|
| Generator: `new_project.sh` / *Create project* | **Use** | No | Suggested answers: `ENVIRONMENTS=staging-prod`, `ARCHITECTURE=simple`, `STATE=riverpod` or `bloc` (whichever you use elsewhere), `BACKEND=none`, `API=none`, `AUTH=none`, `PAYWALL=none`, `PUSH=off`, `ONBOARDING=yes` (permissions explainer), `MONITORING=sentry`, `CI=github` |
| `templates/base/CLAUDE.md` rules ("check first", security, docs-in-PR, definition of done) | **Use** | **Adapt** into the engine's `CLAUDE.md` | Same discipline: read official docs first, evidence over memory. This matches the evidence rules of this project |
| `.claude/settings.json` (EGM design-review plugin, Dart & Flutter plugin) | **Use** | **Copy** | Use `/egm:egm-review` on `wire-protocol.md` and the voice design before coding (Stages 2 and 3) |
| `analysis_options.yaml` (`very_good_analysis`, strict casts) | **Use** | **Copy** for `flutter/offline_engine` and `flutter/offline_voice` | Turn on `public_member_api_docs: true` in the SDK. The Kit turns it off for apps |
| `.githooks/` (format + analyze, conventional commits), `pr-title.yml` | **Use** | **Copy** | Conventional commits also drive SDK versioning |
| CI `checks` job (format, analyze, `flutter test --coverage`, `coverage_check.sh`) | **Use** | **Adapt** | Raise the engine's Dart threshold to 80 %, and add native jobs (below) |
| CI `security` job (gitleaks, OSV, zizmor; actions pinned to SHAs) and `docs/security.md` CI rules | **Use** | **Copy** | Applies unchanged |
| `.github/actions/setup-flutter`, `dependabot.yml`, `.fvmrc` pinning | **Use** | **Copy** | One Flutter version across the app and the SDK |
| `release.yml` (version from commits → stores), `staging.yml`, `store-listing.yml`, `demo-video.yml` | **Use** | No | The engine needs a package release flow instead (git tags → GitHub release; pub.dev / SwiftPM / Maven later) |
| `templates/monitoring/sentry` (`Monitoring.run`, `dropOutages` beforeSend, test-device filter) | **Use** | **No** — the engine exposes `diagnostics` events; the app forwards them to `Monitoring.captureException` | Keeps vendors out of the SDK |
| `templates/monitoring/clarity` | **Don't select** | No | Session replay has little value for a screen-locked audio app, and it adds privacy surface. Choose `sentry` |
| PostHog analytics + consent (`core/analytics`, `core/privacy`) | **Use**, behind consent | No | Events queue offline. Never log audio, peer names or locations |
| `core/di/dependencies.dart` composition root | **Use** | No | Inject `OfflineEngine` / `OfflineVoice` through an app-side interface, so widget, golden and integration tests run with a **fake engine**. The CI iOS Simulator has no Bluetooth or microphone path |
| `core/network/connectivity.dart` + `OfflineBanner` in `app_shell.dart` | **Change in the app** | No | See "Conflicts" below |
| Update gate (`core/update`) | Not available | No | With `BACKEND=none` and no API, the Kit generates no update gate. That's acceptable for the MVP |
| Backends (Supabase/Firebase), `api`, `auth`, `paywall`, `push` modules | **Don't select** | No | The MVP has no server. A paywall can be added later with `scripts/add_module.sh paywall` |
| l10n EN/AR + RTL, theme, adaptive UI, goldens, website/privacy pages, store-listing tooling | **Use** | No | Free polish for the demo |
| `tool/setup_secrets.sh`, `~/.app-secrets/shared.env`, `mask_secrets.sh` | **Use** | Only `mask_secrets.sh` if the engine CI ever handles a token | The engine needs no secrets |

### Conflicts and required changes (found in the code)

These affect the **Intercom app**. Make them in the app repo, not in the Kit, unless you authorize a Kit change.

1. **The offline banner is wrong for an offline app.** `ConnectivityStatus` treats "no network" as offline, and `AppShell` wraps every screen in `OfflineBanner`. In our app, no internet is the normal state. Joining an Android local-only hotspot even reports Wi-Fi as "online". **Remove or replace the banner** with a room-link status from the engine.
2. **Export-compliance flag.** `new_project.sh` sets `ITSAppUsesNonExemptEncryption = false`, and `test/security/platform_config_test.dart` asserts it. Our app adds **app-layer encryption** (X25519, ChaCha20-Poly1305) on top of the OS.
   - Standard algorithms used this way usually still qualify for an exemption.
   - But the answer must be **reviewed**, not assumed (Apple's export-compliance questions; France has an extra declaration).
   - Update the plist value and the test together once decided.
3. **`UIBackgroundModes` is written as one whole array.** `patch_modules_ios` adds the array only for push (`remote-notification`). The app needs `audio`, `bluetooth-central` and `bluetooth-peripheral`, plus these Info.plist keys:
   - `NSMicrophoneUsageDescription`
   - `NSBluetoothAlwaysUsageDescription`
   - `NSLocalNetworkUsageDescription`
   - `NSBonjourServices` (only if Network-framework P2P is used)

   It also needs the Hotspot Configuration entitlement. Add them by hand in the app. The engine's integration guide must list them. If push is ever enabled, **merge** the arrays rather than adding a second key.
4. **Android manifest.** The app needs:
   - Permissions: `RECORD_AUDIO`, `BLUETOOTH_SCAN`/`ADVERTISE`/`CONNECT`, `NEARBY_WIFI_DEVICES`, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MICROPHONE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`.
   - A non-exported `<service android:foregroundServiceType="microphone|connectedDevice">`.

   The Kit's security test ("only the launcher activity is exported") still passes as long as the service stays `exported="false"`. Ideally the engine's plugin manifest declares these and they merge in.
5. **Privacy manifest and store forms.** Update `PrivacyInfo.xcprivacy`, the Play Data Safety answers (`store/play_app_content.json`) and the privacy page for microphone audio (processed on-device and peer-to-peer, never sent to a server) and Bluetooth/nearby devices. Explain the continuous background-audio use in `store/ios/review_information/notes.txt`: App Review checks the `audio` background mode.
6. **Integration tests on CI.** The Kit runs integration tests on an iOS Simulator. Keep them on the fake engine. Real-radio tests follow the evidence process in `IMPLEMENTATION_PROMPT.md` instead.

### Missing infrastructure (what the Kit doesn't have, and where it should go)

| Gap | Where it goes now | Kit change later? |
|---|---|---|
| Flutter **plugin/package** template (Pigeon, federated layout, example app) | Engine repo, by hand | Maybe, after Stage 4, as a `templates/package/` option — **only with your approval** |
| **Native test jobs:** `./gradlew test` (JUnit), `swift test` / `xcodebuild test` (XCTest), ktlint/detekt, SwiftLint | Engine repo CI | Same as above |
| **Package release flow:** tag → GitHub release; later pub.dev / SwiftPM / Maven Central | Engine repo | Same as above |
| **Physical-device evidence process** (device lab, metrics CSV, field tests) | Engine repo `docs/testing.md` + `evidence/` | No — project-specific |
| Background-audio / BLE / foreground-service **permission helpers** | Engine (native + `docs/integration-*.md`) | Possibly a Kit module once a second app needs it |

### A licensing point to watch

`LICENSE.md` is a **commercial licence** ("Solo"/"Team" seats). It forbids publishing the Kit, or a modified version of it, as a template, boilerplate or **public repository**, even though the GitHub repo itself is public.
- **Intercom app:** apps made with the Kit are explicitly allowed. No problem.
- **Engine repo:** if it might ever become public or open-source, copy only small generic config (lint rules, hooks, pinned-action CI jobs) or write it fresh. Don't vendor whole Kit workflows or scripts.
- You hold the copyright, so this is your call. I'm flagging it so the engine's licence stays clean if it's ever published.

---

## Deliverable 4 — Recommended Architecture

### 4.1 Guiding decisions

1. **Native-first data plane, Flutter control plane.** Audio and packet transport run entirely in Kotlin/Swift/C. Dart never touches audio frames: that avoids latency, GC pauses and background-isolate problems. Flutter only issues commands (create/join/leave, mode switches) and receives events.
2. **Star topology with a host for the MVP.** No mesh until a measured range or reliability gain justifies it.
3. **Joining by invitation (QR code / short code), not open discovery lists.** This removes the need to discover backgrounded iPhones, gives us the room key for encryption, and is simpler UX.
4. **Transport-pluggable, one transport per room at a time.** Stage 1 decides whether BLE or Android-hotspot carries voice in mixed groups. The interface also allows Network-framework P2P (all-iPhone groups), Nearby (all-Android groups) and a future cellular relay.
5. **Audio is a separate package on top of the engine.** Games and chat must not inherit microphone permissions, background audio modes or a codec dependency.

### 4.2 System diagram

```mermaid
flowchart TB
  subgraph App["Apps (Flutter, built with Flutter Kit)"]
    IC[Cycling Intercom app]
    EX[Example / game apps]
  end

  subgraph FlutterSDK["Flutter bindings (thin)"]
    FE[offline_engine — Dart API, Pigeon channels]
    FV[offline_voice — Dart API]
  end

  subgraph Native["Native SDKs (Kotlin AAR / Swift Package)"]
    direction TB
    subgraph Core["Engine Core (shared protocol logic)"]
      RM[Room & Participant state machine]
      PR[Wire protocol: framing, channels, reliability]
      SEC[Security: PSK join, AEAD, replay window]
      RC[Reconnection & host succession]
      EV[Event bus / diagnostics]
    end
    subgraph Transports["Transport adapters (platform-specific)"]
      BLE[BLE GATT + L2CAP CoC]
      HS[Wi-Fi: Android LocalOnlyHotspot / iOS NEHotspotConfiguration + UDP]
      NF[Apple Network framework P2P — iOS-only groups]
      NC[Nearby Connections — Android-only groups, optional]
      WA[Wi-Fi Aware — future, when interop works]
    end
    subgraph Voice["Voice module (separate package)"]
      CAP[Capture: AVAudioEngine voiceProcessing / AAudio-Oboe VOICE_COMMUNICATION]
      VAD[VAD / noise gate, PTT gate]
      OPUS[libopus encode/decode + FEC/PLC]
      JB[Per-speaker jitter buffer]
      MIX[Client-side mixer]
      RT[Route mgmt: HFP headset, speaker, earpiece]
    end
  end

  IC --> FE & FV
  EX --> FE
  FE --> Core
  FV --> Voice
  Voice -- "unreliable 'voice' channel" --> Core
  Core --> Transports
```

### 4.3 Module responsibilities (merged and trimmed from the brief's 11 modules)

| Module | Responsibility | Notes |
|---|---|---|
| **Transport adapters** | Discovery advertisement/scan, link setup, MTU, datagram send/receive, link-quality metrics | One interface: `Link { send(bytes, reliable), onReceive, mtu, rssi, state }` |
| **Room & participants** | Create/join/leave, membership roster, host role, max participants, host-succession list | Host owns the roster; members replicate it |
| **Wire protocol** | Versioned binary framing; logical channels (`control`, `data`, `voice`); reliable (ack/retransmit) vs unreliable; fragmentation for BLE MTU | Kept as a written spec with test vectors |
| **Routing / relay** | MVP: host forwards member frames to the other members (SFU-style). Later: optional 2-hop relay | No mesh in MVP |
| **Security** | Join token from QR (room ID + 256-bit PSK); per-member session keys via HKDF; ChaCha20-Poly1305 or AES-GCM per frame; nonce = sender ID + counter; replay window | Platform crypto (CryptoKit / Tink or libsodium) |
| **Reconnection** | Detect link loss; rejoin with backoff; host succession (next in list takes over and starts advertising) | Android preferred as host |
| **Events / diagnostics** | Typed events, per-link stats (RTT, loss, jitter), structured logs for the test harness | Apps forward to Sentry |
| **Voice (separate)** | Capture → VAD/PTT gate → Opus → send; receive → jitter buffer → decode/PLC → mix → playout; route management | One continuous session; mode switch is just a gate |

Discovery, connection management and data transport merge into **Transport adapters**. The event system merges into **Diagnostics**. Fewer, cohesive modules.

### 4.4 Data flow (voice, star topology)

```
Speaker phone                     Host phone                      Listener phones
mic → AEC/NS → VAD/PTT gate       receives N voice streams        jitter buffer per speaker
→ Opus 20 ms @ 16–24 kbps  ──►    forwards each active stream ──► Opus decode / PLC
→ encrypt → 'voice' channel       (no decode, no re-encode)        → mix → HFP / speaker
(unreliable datagram)             host also speaks & listens
```

- **Bandwidth per active speaker:** about 40–50 B Opus payload plus about 20 B headers/crypto at 50 packets/s ≈ **3–3.5 kB/s**.
- **Host egress (worst case):** active speakers × (N−1) recipients. With open mic + VAD, usually 1–2 people talk at once. 2 speakers × 7 recipients × 3.5 kB/s ≈ **49 kB/s aggregate on the host radio**. That is above typical BLE figures. Mitigations, in order:
  1. Cap simultaneous forwarded speakers at 2–3 (loudest / first-come).
  2. Use 40 ms frames (halves packet overhead).
  3. Lower bitrate to 10–12 kbps.
  4. **Host-side mixing (MCU):** decode, mix N−1, encode one stream per member. Bounds egress at about 7 × 3.5 kB/s, costs host CPU and adds about 20–40 ms. Use only if Stage 1 shows forwarding cannot fit.
- **On the hotspot transport**, bandwidth is not a concern. Forward everything.

### 4.5 Connectivity architecture

| Group composition | Primary transport (hypothesis — Stage 1 decides) | Control / discovery |
|---|---|---|
| Mixed Android + iPhone | **A:** BLE L2CAP star with Android host, **or B:** Android LocalOnlyHotspot host + UDP | BLE (GATT) for join handshake and hotspot credential exchange; QR for invite |
| All Android | Hotspot/UDP or Nearby Connections (P2P_STAR) | Nearby or BLE |
| All iPhone | Network framework P2P (AWDL) or BLE | Bonjour over AWDL |
| Future | Wi-Fi Aware on both, once interop is verified; cellular relay when spread out | — |

**Why an Android host:**
- Android can advertise BLE in the background (with a foreground service).
- Android can create a local-only hotspot programmatically. iPhones can do neither for us.
- **If the group is all-iPhone,** the iPhone host stays foregrounded during setup. Reconnection relies on existing connections and iOS-to-iOS overflow-area discovery, which does work between iPhones.

**Host failure:**
- Each member holds an ordered successor list (Android first, then by join order).
- On host loss, the successor becomes host. Members reconnect to it within the reconnection budget.
- Audio shows a short gap. No user action is needed.

### 4.6 Architecture choices per use case

| Use case | Architecture | Why |
|---|---|---|
| 8-device group (MVP) | Star with host forwarding | Simplest; fits iOS's ~8-connection limit; one place to order roster and keys |
| Larger groups (>8) | Cluster of stars, or 2-hop relay | Only after measurement. Mesh multiplies airtime on BLE |
| Real-time game events | Star; unreliable channel for state, reliable for commands | Low fan-out latency |
| Audio | Star, SFU forwarding → MCU only if needed | See 4.4 |
| Intermittent connectivity (chat, location) | Store-and-forward on top of rooms (later) | Never for audio |
| Range extension (tail rider) | Optional relay hop — **v2, only if T13 shows a measurable gain** | Mesh only when it proves a benefit |

### 4.7 Audio architecture

| Concern | Android | iOS |
|---|---|---|
| Capture / playout | AAudio via **Oboe**, `VOICE_COMMUNICATION` usage (platform AEC/NS/AGC), or `AudioRecord` + `AcousticEchoCanceler` | `AVAudioEngine` input node with `setVoiceProcessingEnabled(true)` (AEC/NS/AGC) |
| Session | `AudioManager.MODE_IN_COMMUNICATION`; `setCommunicationDevice()` (API 31+) for the BT headset | `AVAudioSession` `.playAndRecord`, mode `.voiceChat`, options `.allowBluetooth` (HFP), `.defaultToSpeaker` when no headset |
| Background | Foreground service type `microphone` + `connectedDevice`, started while visible (Android 14+ rule) | `UIBackgroundModes`: `audio`, `bluetooth-central`, `bluetooth-peripheral`. Start the session in the foreground and keep it running |
| Codec | libopus (C via NDK) | libopus (C, XCFramework) |
| PTT trigger | On-screen button, headset media key (test which keys arrive while HFP is active), optional BLE handlebar remote later | On-screen, `MPRemoteCommandCenter` (verify behaviour under HFP), lock-screen controls |
| Simultaneous speakers | Client-side mix, per-speaker adaptive jitter buffer, Opus PLC. On Wi-Fi each packet repeats the 3 frames before it. No in-band FEC (corrected 2026-12-24, ADR 0005) | Same |

- **Flutter audio packages** (`record`, `flutter_sound`, `just_audio`) were rejected for the data plane: no low-latency bidirectional voice processing, and they bring background-lifecycle problems. `audio_session` is fine for app-level configuration only.
- **WebRTC** was rejected for the MVP: it cannot run over BLE, and it needs signaling and ICE even on a LAN. Reconsider it only if the hotspot transport wins **and** platform voice processing proves inadequate. WebRTC's NetEq jitter buffer is its main advantage.
- **Bluetooth headsets:** HFP is mandatory for headset microphones. A2DP music pauses. LE Audio (LC3) headsets are out of scope for the MVP.

### 4.8 Security model

- **Threats:** strangers joining or eavesdropping on a group nearby, spoofed control frames, replay. Out of scope: nation-state attackers, traffic analysis.
- **Join:** the host generates a room ID and a 256-bit PSK. Both go into the QR invite or short code. Joining proves knowledge of the PSK (Noise `NNpsk0` or a simple HKDF challenge-response). The protocol choice is documented in the spec.
- **Frames:** AEAD per frame with a per-sender key; nonce built from sender ID and counter; 64-frame replay window.
- **Hotspot transport:** randomized WPA2/WPA3 credentials passed only over the encrypted BLE control channel. App-layer encryption still applies.
- We do not rely on BLE pairing or bonding. It is UX-hostile and inconsistent across platforms.
- **Get an external review before marketing anything as "secure".** Don't repeat bitchat's mistake.

### 4.9 Platform strategy

| Option | Verdict |
|---|---|
| Flutter-first (Dart transports via generic BLE plugins) | **Rejected.** Background, L2CAP, hotspot and real-time audio all need native code. Couples the engine to Flutter |
| **Native-first core + thin Flutter bindings** | **Chosen.** Native Kotlin and Swift SDKs are usable directly by native apps. Flutter is one consumer |
| Shared protocol core | **Decide at Gate G2.** Default: **Kotlin Multiplatform** for the control-plane protocol (rooms, framing, security state machines) compiled into the Android AAR and an iOS XCFramework. Alternative: **Rust + UniFFI**. The real-time audio path stays platform-native/C in both cases. Stage 1 spikes are written directly in Kotlin and Swift, so this decision is not urgent |

### 4.10 Proposed public API (Dart; mirrored in Kotlin and Swift)

Changes from the brief's conceptual API, and why:
- **No global `send`:** messages belong to a room.
- **Bytes, not maps:** apps bring their own codec. This keeps the protocol efficient for BLE.
- **Invite-based join:** fits iOS discovery limits and carries the key.
- **Explicit reliability per channel.**
- **One voice session with a mode switch:** iOS can't restart the mic in the background.

```dart
final engine = await OfflineEngine.initialize(
  EngineConfig(appId: 'com.example.intercom', displayName: 'Mo'),
);

// Host
final hosted = await engine.createRoom(RoomOptions(maxParticipants: 8));
showQr(hosted.invite.encode());               // room id + PSK + transport hints

// Member
final room = await engine.joinRoom(RoomInvite.decode(scannedQr));

room.state.listen((s) => ...);                // connecting / connected / reconnecting / closed
room.participants.listen((list) => ...);      // id, name, platform, linkQuality, isHost

final game = room.channel('game', reliability: Reliability.unreliable);
await game.send(Uint8List.fromList(encodeMove(120, 80)));
game.messages.listen((m) => handle(m.from, m.bytes));

// Voice — separate package
final voice = await OfflineVoice.start(room, mode: VoiceMode.openMic);
voice.mode = VoiceMode.pushToTalk;            // no session restart
voice.setTransmitting(true);                  // PTT press
voice.speakers.listen((ids) => ...);          // who is talking
voice.route.listen((r) => ...);               // headset / speaker / earpiece

await voice.stop();
await room.leave();
```

### 4.11 Future extensibility

- New transports plug in behind `Link`: Wi-Fi Aware, cellular relay, LoRa accessory.
- Store-and-forward messaging and location-sharing channels sit on rooms.
- Relay or cluster topologies for larger groups.
- Native-only consumers use the Kotlin/Swift SDKs directly.
- The wire spec plus test vectors let third parties interoperate if the SDK is ever productized.

---

## Deliverable 5 — Technology Selection

| Area | Selection | Why | Rejected alternatives | Remaining limits | Must verify experimentally |
|---|---|---|---|---|---|
| Cross-platform transport (A) | **BLE GATT for control + L2CAP CoC for data** (iOS 11+, Android 10+) | Only proven iOS↔Android offline radio; background-capable | Bluetooth Classic (no iOS access); Wi-Fi Direct (no iOS); Multipeer (Apple-only, deprecated); Nearby on iOS (LAN only) | ~20 kB/s typical; jitter; iOS background advertising invisible to Android; connection limits | Throughput and jitter with 7 links; coexistence with HFP; range in pockets |
| Cross-platform transport (B) | **Android `LocalOnlyHotspot` + iOS `NEHotspotConfiguration` + UDP** | High bandwidth, low latency, plain sockets, good range | Shared external router (not available on a ride) | Android-only host; iOS system join prompt; max client count per device; iPhone may deprioritise no-internet Wi-Fi | iOS keeps association when locked; 7-client limit; reconnection; battery |
| Future transport | Wi-Fi Aware (both platforms) | Standard, high bandwidth, symmetric | — | Interop reported broken; iPhone 12+; pairing UI | Re-test each iOS release |
| Same-platform groups | Apple Network framework P2P; Nearby Connections (optional) | Best-in-class on their own platform | Multipeer (deprecated) | AWDL range ~35 m | Only after mixed groups work |
| Codec | **libopus** 1.6.1, 16 kHz wideband, 20 ms, 24 kbps on Wi-Fi and 16 kbps on BLE, in-band FEC off (corrected 2026-12-24: at 12–16 kbps libopus never uses it, ADR 0005) | Industry standard; PLC; BSD licence | AAC-ELD (no FEC, licensing), Codec2 (quality), LC3 (no mobile encoder API) | CPU on host if MCU used | Intelligibility with wind noise |
| Voice processing | Platform: iOS voiceProcessing I/O; Android `VOICE_COMMUNICATION` + AEC/NS | Hardware-tuned, free, low latency | WebRTC APM standalone (heavier; keep as fallback); RNNoise (later, for wind) | Quality varies by Android OEM | AEC with open-mic speakerphone; wind |
| Audio I/O | **Oboe** (Android), **AVAudioEngine** (iOS) | Lowest latency, native background support | Flutter audio plugins; WebRTC ADM | — | Mouth-to-ear latency |
| Jitter buffer / mixer | Small custom adaptive buffer per speaker + simple summing mixer with limiter | Small and testable; tuned to our packet pattern | WebRTC NetEq (heavy to extract) | Must be well tested | Behaviour at 5–10 % loss |
| Crypto | CryptoKit (iOS) / Tink or libsodium (Android): X25519, HKDF, ChaCha20-Poly1305 | Audited primitives | Custom crypto | Needs external review before claims | Throughput overhead on BLE |
| Shared core | KMP (default) or Rust + UniFFI, decided at G2 | One protocol implementation | Duplicate Kotlin + Swift logic (drift); Dart core (Flutter coupling) | KMP/Native interop overhead on iOS | Build tooling in CI |
| Flutter binding | **Pigeon** (typed platform channels) + `EventChannel` streams | Typed, officially maintained | Hand-written channels; FFI for control plane (unnecessary) | — | — |
| Background (Android) | Foreground service `microphone|connectedDevice` | Required by Android 14+ | WorkManager (not real-time) | OEM battery killers | Xiaomi / Samsung behaviour over 2 h |
| Background (iOS) | `audio` + `bluetooth-central/peripheral` background modes, continuous audio session | Only offline-capable option | PushToTalk framework (needs APNs for receive) | App Review must accept continuous audio use | 2 h locked session; App Review |

---

## Deliverable 6 — Development Roadmap

Estimates assume **one senior engineer who is comfortable in Kotlin and Swift, plus part-time help for field tests.** Two engineers cut calendar time by about 35–40 %, not 50 %.

| Stage | Scope | Estimate | Depends on | Key risks | Exit gate |
|---|---|---|---|---|---|
| **0. Setup and demand check** | Device lab, measurement harness (log RTT, loss, jitter, battery to CSV), landing page and interviews | 1 week (parallel) | Hardware | — | Harness produces repeatable metrics |
| **1. Connectivity spike** (native Kotlin and Swift test apps, **no Flutter**) | BLE L2CAP star and hotspot/UDP; A↔A, i↔i, A↔i; screen locked; 8 mixed devices; synthetic 3.5 kB/s voice-like traffic; HFP headset active during tests | 3 weeks | Stage 0 | R1, R2, R3 | **G1**, then **G2** |
| **2. Rooms, messaging, security** | Native core: wire spec, rooms, roster, channels, reliability, PSK join, AEAD, reconnection, host succession; choose KMP or Rust | 3–4 weeks | G2 | Protocol complexity | **G3** |
| **3. Voice POC** | Capture → Opus → transport → jitter buffer → mix → playout; HFP routing; Open Mic + VAD; PTT; mode switch; locked screen | 4–5 weeks | G3 | Coexistence, AEC, OEM audio quirks | **G4** |
| **4. Flutter SDK** | Pigeon bindings, Dart API, lifecycle and errors, docs, example app, tests | 3 weeks | G4 | Lifecycle edge cases | API review, example app on 8 devices |
| **5. Cycling Intercom demo** | App from Flutter Kit: create/join by QR, roster, PTT/Open Mic, headset, reconnect UI; TestFlight / internal testing | 3–4 weeks | Stage 4 | App Review (background audio) | Field ride test: 8 riders, 60 minutes |
| **Total to field-tested beta** | | **≈ 17–20 weeks** (one engineer) | | | |

### Stage gates (must pass to continue)

| Gate | Required tests (see POC Acceptance Criteria) | If it fails |
|---|---|---|
| **G1 — Cross-platform link** (end of week 2 of Stage 1) | T1, T2, T3 pass on at least one transport; T5 sustains synthetic voice load between 1 Android and 1 iPhone with **screen locked and HFP headset active** for 30 min at 30 m | No transport passes → **NO-GO**. Stop and write up the findings |
| **G2 — Group scale** | T4 (8 mixed devices, 30 min, synthetic voice load from 2 concurrent speakers) and T11 (recovery) on the chosen transport | Reduce scope to 4–5 participants, or move to MCU mixing, then retest. Still failing → NO-GO for 8 people |
| **G3 — Protocol** | Rooms, reliability and security unit/integration tests green; conformance vectors pass on both platforms; T11 under the real protocol | Fix before audio |
| **G4 — Voice** | T6, T7, T8, T9, T10, T14 pass; latency and loss targets met at 30 m; T12 battery within target | No Flutter SDK work until voice passes |
| **Field gate** | T13 at 50 m with ≤5 % loss; 100 m measured and documented | If 50 m fails: ship as "close-group" intercom, or add relay/cellular fallback in v2 |

### Required hardware

| Category | Devices (minimum) | Why |
|---|---|---|
| Android (4–5) | Pixel 8 or newer; Samsung Galaxy S23/S24; Samsung A-series mid-range (A54/A55); Xiaomi/Redmi (aggressive battery management); one Android 10–11 device (lowest L2CAP API level) | OEM BLE stack and battery-killer variance |
| iPhone (4–5) | iPhone 12 or 13 (oldest Wi-Fi Aware-capable, older BT radio); iPhone 15; iPhone 16/17; one iPhone SE (2nd/3rd gen) | Radio and iOS version variance |
| Headsets (4) | Shokz OpenRun Pro (bone conduction, popular with cyclists); AirPods Pro; a generic cheap HFP headset (CVSD-only); a Sena or Cardo cycling headset | HFP codec variance (mSBC vs CVSD) |
| Field kit | Bike or jersey mounts, tape measure / GPS for distance, USB power meter, a laptop to collect logs | Repeatable outdoor tests |

Budget: you probably own some of these. Buying everything new costs roughly **US$6–9k**, or much less with used and mid-range devices.

---

## POC Acceptance Criteria (proposed engineering targets)

_Deliverable 7, the implementation prompt, is a separate file: [`implementation-prompt.md`](implementation-prompt.md)._

Unless stated otherwise, every test runs **with the screen locked**, phones **in pockets or jersey**, and **outdoors line-of-sight** for range tests.

| # | Test | Pass criteria (target) | Gate |
|---|---|---|---|
| T1 | Android ↔ Android connect and exchange | Join ≤ 10 s from QR scan; 0 errors in 10 trials | G1 |
| T2 | iPhone ↔ iPhone | Same as T1 | G1 |
| T3 | Android ↔ iPhone (both host roles) | Same as T1; document which host roles work | G1 |
| T4 | 8 mixed devices (≥3 iPhones) | All joined ≤ 30 s; 30 min session; ≤ 1 unplanned drop per device | G2 |
| T5 | Continuous binary streaming | 3.5 kB/s per sender sustained for 30 min; loss ≤ 2 % at 10 m and ≤ 5 % at 30 m; p95 one-way transport latency ≤ 150 ms | G1/G2 |
| T6 | Continuous audio | Mouth-to-ear latency: **target ≤ 250 ms, max 400 ms** p95; no audible dropouts > 200 ms more than once per minute at 30 m | G4 |
| T7 | Open Mic | VAD opens within 100 ms of speech onset; does not open on steady wind/road noise in > 90 % of a 10-minute ride recording | G4 |
| T8 | Push-to-Talk | Transmit starts ≤ 150 ms after press; mode switch Open Mic ↔ PTT with no session restart, works while locked | G4 |
| T9 | BT headset mic + speaker | Works on all 4 test headsets on both platforms; route changes (connect/disconnect mid-session) recover ≤ 3 s | G4 |
| T10 | Screen locked | 2-hour locked session on each platform with no OS kill (including the Xiaomi device) | G4 |
| T11 | Loss and recovery | Member out of range then back: rejoin ≤ 5 s (foreground) / ≤ 15 s (background). Host killed: successor takes over and audio resumes ≤ 15 s | G2/G3 |
| T12 | Battery | Member ≤ 10 %/h (stretch ≤ 7 %/h), host ≤ 15 %/h, on a mid-range device, open mic, locked, headset connected | G4 |
| T13 | Range | 50 m: loss ≤ 5 %, audio intelligible. 100 m: measured and documented (not a gate) | Field |
| T14 | Simultaneous speakers | 3 people talking at once: all 3 intelligible on every listener; 4th speaker handled gracefully (capped/ducked) | G4 |

**Audio quality criterion:** in a word-list test (50 phonetically balanced words read while riding at 15–25 km/h), listeners correctly identify **≥ 90 %** of words at 30 m and **≥ 80 %** at 50 m.

---

## Questions for you

1. **Kit licence vs engine licence:** will the engine ever be public or open-source? (See Deliverable 3.)
2. **Trailcall:** which app did you mean? A link would help.
3. Are you open to a **cellular fallback** in the intercom *product* (with the engine staying offline-first)? It changes the competitive position a lot.
4. Team: who would write the Kotlin and Swift code? It decides the KMP vs Rust choice and the estimate.

---

## Sources

- Murmur — https://apps.apple.com/app/id1468540385
- EmCon — https://www.producthunt.com/p/emcon
- Other offline voice apps — https://apps.apple.com/us/app/-/id6755522390 , https://apps.apple.com/app/id6717587923 , https://apps.apple.com/us/app/-/id6749445251 , https://apps.apple.com/us/app/id1589626256 , https://apps.apple.com/app/id6760282840
- Apple Wi-Fi Aware (Heise) — https://www.heise.de/en/news/Peer-to-peer-WLAN-by-order-of-the-EU-Apple-integrates-Wi-Fi-Aware-10446649.html
- Wi-Fi Aware iOS↔Android interop reports — https://developer.apple.com/forums/thread/790195 , https://developer.apple.com/forums/thread/801280 , https://developer.apple.com/forums/thread/791628
- react-native-wifi-aware (interop unproven) — https://github.com/mahdidavoodi7/react-native-wifi-aware
- Multipeer deprecation — https://developer.apple.com/documentation/multipeerconnectivity , https://developer.apple.com/forums/thread/829633
- Nearby Connections Swift — https://developers.google.com/nearby/connections/swift/get-started , https://www.github.com/google/nearby/issues
- iOS background BLE overflow area — https://developer.apple.com/forums/thread/837516 , https://developer.apple.com/forums/thread/702022
- BLE L2CAP jitter report — https://devzone.nordicsemi.com/f/nordic-q-a/129090
- Ditto transports and pricing — https://docs.ditto.live/sync/concepts/transports-overview , https://www.ditto.com/pricing/p2p-sync
- Bridgefy — https://bridgefy.me/SDK/ , https://pub.dev/packages/bridgefy
- bitchat — https://github.com/permissionlesstech , https://sourceforge.net/projects/bitchat/
- Flutter packages — https://pub.dev/packages/flutter_nearby_connections , https://pub.dev/packages/flutter_nearby_connections_plus , https://pub.dev/packages/flutter_mesh_network , https://pub.dev/packages/airpass
- Cardo / Sena pricing — https://cardosystems.com/blogs/cardo-blog/best-motorcycle-bluetooth-intercoms

Not verified in this pass: package source code on GitHub (flutter_mesh_network, bitchat), Android LocalOnlyHotspot client limits, and iOS behaviour on no-internet Wi-Fi while locked. All of these are in the Stage 1 test plan.
