# Voice quality research — what would make this engine better than Murmur

Researched 2026-12-23/24. Input for Stage 3; nothing here is implemented, and no dependency has been added.

**How far to trust this.** Store pages, Opus pages and papers were read through search summaries, because those hosts are blocked in the build environment. Items marked **[READ]** were read at the source. Re-check the official docs before implementing (rule 3). Claims about our own phones come from `evidence/`.

## What started this

The owner rode with Murmur (iPhone + Android, both on Bluetooth headsets, riding close together) and found the voice noisy and hard to understand. One ride, no recording. The cause is not known.

**Correction to our assessment:** Murmur is not iOS-only. It is on Google Play, and its listing claims cross-platform calls, up to 16 people, and Classic and LE Audio headsets. Mixed-platform offline voice is therefore **not** an open gap. What is left to win on is **quality, reliability and a reusable engine**.

## Where voice quality is lost

wind at the microphone → headset microphone link (HFP) → noise suppression → codec → radio link → jitter buffer → headset speaker link (HFP)

Our desk tests show the radio link can be clean (`evidence/stage-1/2026-12-23-ble-2.md`). A clean link cannot repair a signal that wind or the headset link already damaged.

## Improvements, in order of expected effect

The order is our judgement. Only step 1's measurements can confirm it.

### 1. Measure first: a ride recording set and a fixed score
- Record real rides: still, 15 km/h, 25 km/h; each headset type; raw audio as the app receives it. With consent, and **outside** the repository (rule 8).
- Score every change on the same recordings with the word test in the assessment (≥ 90 % of words at 30 m), and compare with Murmur on the same ride.
- Every later item is accepted only if it raises this score.

### 2. Microphone route
| Route | Quality | Catch |
|---|---|---|
| Headset microphone over HFP | Narrow or wideband call quality | Works everywhere; must be the baseline |
| LE Audio headset, Android 13+ | Up to 32 kHz in and out **[READ]** | Phone and headset must both support it |
| AirPods high-quality recording, iOS 26 | Better microphone **[READ, WWDC25 251]** | Documented for recording, reportedly default audio mode only and not in the EU. Use with echo cancellation is unverified; assume it does not suit live calls until tested |
| Wired headset | No Bluetooth audio link at all | Frees the radio; Murmur's developer also recommends wired |
| Phone microphone + music-quality output | Good output | Phone is usually in a pocket or bag, so poor for riding |

Also: a foam windscreen on a boom microphone is cheap and needs no code. Offer a headset check screen that records 5 seconds and plays it back.

### 3. Wind and noise suppression
Sources agree that wind overlaps much of the speech band, so a simple low-cut filter helps but is not enough.

| Candidate | Cost | Licence | Note |
|---|---|---|---|
| Platform voice processing (iOS voice processing, Android `VOICE_COMMUNICATION`) | free | platform | Baseline. Quality varies by Android phone |
| **GTCRN** | 48.2 K parameters, 33 MMAC/s **[READ]** | MIT **[READ]** | **First to try.** 16 kHz, which matches wideband HFP. Its authors report better scores than RNNoise |
| RNNoise | about 0.06 M parameters, 0.04 GMAC/s | BSD-style **[COPYING seen, full text to check]** | Fallback |
| DeepFilterNet | about 0.35 GMAC/s | MIT or Apache-2.0 **[READ]** | Heavier; compare on quality |

None of the three was shown to handle cycling wind. Expect to need fine-tuning on wind mixed with speech. Running two suppressors in a row (platform and ours) can damage speech, so test each alone.

### 4. Jitter buffer built for our link
- Bluetooth L2CAP is reliable: radio loss reaches us as **delay**, not as missing packets. We measured 0 % loss with a worst round trip of 460 ms.
- So on Bluetooth, extra redundancy (Opus FEC, DRED) buys little and costs bandwidth. What matters is an **adaptive buffer**, **dropping stale audio** at the sender, and concealing the short gap.
- On Wi-Fi/UDP real loss exists, and there FEC or DRED is worth testing.

### 5. Opus settings
- Plan for **libopus 1.6.x** instead of the 1.5.x in the assessment. 1.6 was released 2025-12-15 and 1.6.1 followed.
- **NoLACE** (decoder-side speech enhancement) and deep loss concealment improve low bitrates. Off by default, need build flags. NoLACE needs 20 ms frames and wideband.
- **Bundle two 20 ms frames into one packet on Bluetooth.** Our phones ran 25 larger packets/s at 50–62 ms typical round trip, against 84 ms at 50/s, with fewer writes. The price is 20 ms more delay at the sender. This keeps NoLACE usable, which a 40 ms frame would not.
- Raise the bitrate when few people talk; lower it before the buffer grows. The upper limit on our link has not been measured.

### 6. Riding features
- Music that lowers or pauses while someone speaks, volume per person, automatic rejoin. Matilha Intercom (MIT, Android hotspot host, iPhone members) documents all three **[READ]**. Under HFP, music drops to call quality; its README says so too.
- Spoken alerts for "rider lost" and "rider back", so nobody looks at the phone.

## Not worth doing now
| Idea | Why not |
|---|---|
| Bluetooth long range (Coded PHY) | No public CoreBluetooth way to choose it was found |
| Wi-Fi Aware between iPhone and Android | Interoperability still reported as unproven |
| Generative (diffusion) wind removal | Better in papers, too heavy to assume for live use on phones |
| WebRTC | Cannot run over our Bluetooth link |

## Proposed order of work
1. **Gate G1 first**, unchanged: 30 minutes locked at 10 m, without and with headsets. Run B shows whether the headset and our link can share the radio.
2. **Ride recordings and Murmur comparison** (item 1). Needs only the phones and headsets.
3. **Offline bench** on those recordings: platform processing vs GTCRN vs RNNoise vs DeepFilterNet, each through Opus. No app needed.
4. **Stage 3 voice** built with the winner.

## Sources
- Murmur: https://play.google.com/store/apps/details?id=uk.co.hippocamp.murmur , https://apps.apple.com/us/app/murmur-bluetooth-group-calls/id1468540385
- Matilha Intercom: https://github.com/Malthers/matilha-intercom
- Opus: https://opus-codec.org/release/stable/2025/12/15/libopus-1_6.html , https://opus-codec.org/demo/opus-1.5 , https://opus-codec.org/demo/opus-1.6
- GTCRN: https://github.com/Xiaobin-Rong/gtcrn — DeepFilterNet: https://github.com/Rikorose/DeepFilterNet — RNNoise: https://github.com/xiph/rnnoise
- Wind noise: https://arxiv.org/html/2306.12867v2 , https://arxiv.org/pdf/2507.01821v1 , https://pmc.ncbi.nlm.nih.gov/articles/PMC5949931
- iOS audio: https://developer.apple.com/videos/play/wwdc2025/251/ , https://developer.apple.com/documentation/avfaudio/avaudiosession/categoryoptions-swift.struct/bluetoothhighqualityrecording
- Android LE Audio: https://developer.android.com/develop/connectivity/bluetooth/ble-audio/overview
- Coded PHY on iOS: https://developer.apple.com/forums/thread/804458
- Wi-Fi Aware: https://github.com/mahdidavoodi7/react-native-wifi-aware
