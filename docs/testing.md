# Stage 1 field test plan

This is the procedure for gates **G1** (cross-platform link) and **G2** (8-device group). Targets come from `docs/assessment.md` → POC Acceptance Criteria. Every run produces an evidence record (`evidence/README.md` template) and the exported log zips.

## Quick test: 1 Android + 1 iPhone, about 10 minutes

The fastest way to answer the first question: **can these two phones talk at all?**

1. Install both apps: Android through Play internal testing ([docs/play-internal.md](play-internal.md)) or the APK from a green CI run; the iPhone app through TestFlight ([docs/testflight.md](testflight.md)) or Xcode (`spikes/README.md`). Open them once and allow every permission.
2. Put the phones about 1 m apart, Bluetooth on.
3. **Bluetooth:** tap **Quick test: Bluetooth** on the Android phone, then **Quick test: Bluetooth** on the iPhone.
4. Wait 3 minutes. Both phones stop by themselves and show **✅ PASS** or **❌ FAIL** with the reasons. You may lock the phones during the test.
5. **Wi-Fi:** tap **Quick test: Wi-Fi hotspot** on Android, wait about 5 s, then **Quick test: Wi-Fi (join Android hotspot)** on the iPhone. Approve the "Join network" prompt on the iPhone.
6. Send a photo of both results, or tap **Share logs** on each phone and send the zips.

The Android phone always hosts and the iPhone always joins: that is the setup the architecture prefers (assessment §4.5). The PASS rules are the Step 1 desk targets:
- connected within 10 s (judged on the iPhone only; the Android host's clock includes waiting for you to start the iPhone)
- stays connected ≥ 95 % of the time
- packet loss < 1 % (up to 30 s of silence at the very end is left out: the other phone finished first)
- round trip p95 < 150 ms, over all packets of the run (builds before 2026-12-24 used the p95 of the per-second p95s, which is stricter)

A quick-test PASS is **not** gate G1. G1 also needs the locked, 30-minute and headset runs in Step 2. It does show whether the cross-platform link works, in minutes.

## Range test: 2 people, about 30 minutes

It answers one question: **does Wi-Fi still carry voice at 50 m with the phones in pockets, or does Bluetooth?** Each link takes 12 minutes. The app leads the walk, so nobody has to touch a phone at a stop, except to move it between pocket and handlebar.

1. Install the same build on both phones (see Quick test, step 1). Disconnect Bluetooth headsets: this test is about the link alone.
2. Pick an open, straight stretch. Mark 10, 30 and 50 m from the person who stands still (about 13, 40 and 65 steps).
3. Stand side by side. Tap **Range test: Wi-Fi** on both phones, Android first. The Android phone hosts. For two Android phones, tick **This phone joins** on one. For two iPhones, switch on **This iPhone hosts** on one (Bluetooth only).
4. Both phones beep when they are connected. That and every later beep means **go to the next stop**. There are 40 s to get there and 2¼ minutes of measuring:

   | Stop | Distance | Both phones are |
   |---|---|---|
   | 1 | 10 m | in a pocket, locked |
   | 2 | 30 m | in a pocket, locked |
   | 3 | 50 m | on the handlebar, or held in front |
   | 4 | 50 m | in a pocket, locked |

   While measuring, both people keep walking slowly in a small circle. Standing still can hide or exaggerate a problem, because the signal changes from one step to the next and with where the body is.
5. After the last beep, tap **Share logs** on both phones and keep both zips.
6. Do the same with **Range test: Bluetooth**.

Each phone shows the voice **it** would have lost at each stop, so look at both. ✅ means at most 2 % at 10 m and 5 % further away (tests T5 and T13), and a round trip p95 of at most 300 ms.

| Result | Decision |
|---|---|
| Wi-Fi is ✅ at 50 m in a pocket, on both phones | voice goes on Wi-Fi |
| Wi-Fi is ❌ only at 50 m in a pocket | Wi-Fi, with a 30 m limit in a pocket and 50 m on the handlebar |
| Wi-Fi is ❌ at 30 m in a pocket | phones on the handlebar, or Bluetooth for two riders if it did better there |

Then run the analysis (below). It repeats the verdict from the logs of both phones and adds the signal.

What the test does not tell:
- **Signal on Wi-Fi** is only recorded by an Android phone that joins. An iPhone and an Android host can't read it, so for that pair use the loss. The Bluetooth run gives the signal at the same stops.
- **The hotspot's band** is only readable from Android 16 on the host, or by a joining Android phone. Other pairs log `band=unknown`.
- **Bluetooth looks slightly worse than it will be.** The probe sends old packets late; the voice code drops them and catches up.
- It is a walk, not a ride, and only two phones. It does not replace Step 4 or gates G1 and G2.

## Before you start

- Install the spike apps on every device (`spikes/README.md`). Grant every permission on first start.
- Label each device and use that label in the app: `A1`…`A5` for Android, `I1`…`I5` for iPhone.
- Charge everything to at least 80 %. Write down the starting battery level.
- **iPhone:** set a passcode, otherwise iOS never reports "locked". Turn off Low Power Mode.
- **Android:** allow notifications. On Xiaomi/Oppo/Samsung, also set battery usage for OE Spike to **Unrestricted**, and record in the evidence that you did so.
- Use default settings unless a step says otherwise: packet 70 B, rate 50/s, sending on.
- Start the **host first**, then the members.
- To stop: press **Stop** on every device, then **Share logs** and send yourself the zips.

## Step 1 — Pairs on a desk (≈1 day, finds blockers fast)

Use 1 m, screen on, no headset, 5 minutes each. Repeat each pair with the host role swapped.

| Run | Transport | Host | Member | Watch for |
|---|---|---|---|---|
| 1a | BLE | A1 | A2 | baseline |
| 1b | BLE | I1 | I2 | baseline |
| 1c | BLE | A1 | I1 | **the key cross-platform case** |
| 1d | BLE | I1 | A1 | iPhone host discovered by Android? |
| 1e | Wi-Fi | A1 | A2 | hotspot + join dialog |
| 1f | Wi-Fi | A1 | I1 | iPhone joins the Android hotspot (NEHotspotConfiguration prompt) |

**Pass:** join in ≤ 10 s, echo loss < 1 %, RTT p95 < 150 ms. Note any OS dialogs.

## Step 2 — Screen locked and headset (G1 core, ≈1 day)

Use the best transport from Step 1 for the Android↔iPhone pair (run both if both worked). Distance 10 m indoors or outdoors.

| Run | Setup | Duration |
|---|---|---|
| 2a | A1 host, I1 member, both locked from minute 1 | 30 min |
| 2b | Same, plus **headset load on both**, with a Bluetooth headset connected to each phone (Shokz / AirPods) | 30 min |
| 2c | I1 host, A1 member, both locked (expect discovery or rejoin trouble: record exactly what happens) | 30 min |
| 2d | During 2a: walk the member out of range for 30 s, then back. Repeat 3 times | — |

**Gate G1 passes** when, on at least one transport, Android↔iPhone runs 2a **and** 2b meet all of these at 10 m:
- echo and forwarded loss ≤ 2 % (≤ 5 % at 30 m in Step 4)
- RTT p95 ≤ 300 ms
- connected ≥ 99 % of the time
- no OS kill

If neither transport passes 2b, stop and report: this is the **NO-GO** trigger.

## Step 3 — Eight devices (G2, ≈1–2 days)

- **Topology:** 1 Android host plus 7 members, at least 3 of them iPhones. All locked. Headset load on at least 2 members.
- **Run 3a:** 2 senders (host plus one member), all others with sending off. 30 min. This is the realistic "two people talking" load.
- **Run 3b:** everyone sending. 10 min. This is the worst case; it may fail, which is acceptable if 3a passes.
- **Run 3c:** kill the host app. Record what members do. Host succession is not implemented in the spike, so this is expected to fail. We record the time until members notice.
- **Gate G2 passes** when 3a meets the G1 thresholds on every member and the host stays under 15 %/h battery.

## Step 4 — Outdoors and range (start of the T13 measurements)

Use the transport that passed G2. Pick an open space with line of sight. Phones go in jersey pockets or a handlebar mount (record which).

Measure 5 minutes each at **10 / 30 / 50 / 75 / 100 m**, then 10 minutes riding together at normal group spacing. Run the analysis with `--distance` set to each distance.

## After each run

1. Export the logs from every device.
2. Run:
   ```bash
   python3 tools/harness/analyze.py <zips> --distance <m> --markdown evidence/stage-1/data/<run>-summary.md
   ```
3. Write `evidence/stage-1/<date>-<run>.md` from the template. Commit the zips under `evidence/stage-1/data/`; they contain no personal data, only device models.

## Known limits (expected findings, not bugs)

- A **backgrounded iPhone host** is invisible to Android scanners (iOS overflow advertising). Run 2c measures how bad this is.
- **iOS only reports "locked" with a passcode set.** Without one, the column says `background`.
- **Android Wi-Fi join** shows a system approval dialog each time (`WifiNetworkSpecifier`). The product will need the same.
- Spike traffic is **not encrypted.** Encryption arrives in Stage 2.
