# Voice bench and ride simulator

Supports `docs/research/2026-12-23-voice-quality.ar.md`. Everything here is a **computer simulation, not device evidence**: no phone, headset or radio was involved, so it does not belong in `evidence/` and cannot pass a gate.

## Ride simulator

`ride.py` answers the field tests in the report that do not need a phone, and works out what the remaining ones have to show. Latest result: [results-ride.md](results-ride.md).

**Run it on GitHub:** Actions → "Ride simulator" → Run workflow. It also runs when this folder changes. The report is on the run page; `samples.html` in the artifact lets you hear the situations. (The Run button only shows once the workflow is on `main`.)

**Run it on a computer** (Linux, Python 3.12+, ffmpeg, C compiler):

```bash
export BENCH_HOME=$HOME/ride-bench && tools/voice-bench/setup.sh
```
```bash
cd tools/voice-bench && $BENCH_HOME/venv/bin/python ride.py links /tmp/ride && $BENCH_HOME/venv/bin/python ride.py report /tmp/ride
```

| File | What it does |
|---|---|
| `net.py` | Bluetooth and Wi-Fi link, host forwarding, jitter buffer |
| `calibrate.py` | compares `net.py` with the runs in `evidence/stage-1`; the workflow stops if p95 is off by more than 15 % or p50 by more than 25 % |
| `ride.py`, `report.py` | the situations, the audio chain, the report and the listening page |
| `setup.sh` | downloads data and models (checksums pinned) and builds Opus |

**How far to trust the link model.** It was tuned on one desk run (118 B × 25/s) and checked on two others. p95 round trips are within 12 %. p50 is within 14 %, except one iPhone-side figure that is 21 % low (67 against 84 ms). It does not reproduce the single worst round trip (460 ms). Distance, bodies and headset sharing were never measured on our phones, so those parts rest on the inputs below.

| Input | Value | Source |
|---|---|---|
| Wind at an ear-level mic, 20 km/h | 90 dB(A), from 84–95 | [Sci Rep 2025](https://pmc.ncbi.nlm.nih.gov/articles/PMC11937389/), simulation checked in a wind tunnel |
| Wind growth | 12 dB per doubling of speed | [review, 2021](https://pmc.ncbi.nlm.nih.gov/articles/PMC8463128/) |
| Covers | 18 dB (hearing-aid mic cover), 27 dB (fur on a lavalier) | same review; [DPA, vendor](https://www.dpamicrophones.com/mic-university/the-audio-consequences-of-using-wind-rain-and-virus-protection-on-microphones) |
| Voice at 1 m | 57 dB(A) normal, 73 loud; +0.6 dB per dB of noise | [Pearsons, EPA, 1977](https://nonoise.org/epa/Roll2/roll2doc16.pdf) |
| **Voice at the ear mic** | 1 m level + 15 dB | **assumption, no measurement found.** 5 dB of error shifts every speed by a factor of 1.33 |
| Bluetooth range, open road, no body | 390 m on 1M, 260 m on 2M | [UCLouvain thesis, 2026](https://thesis.dial.uclouvain.be/bitstreams/b1fb2ecd-3d32-4cbd-98bd-b75078eb155b/download), Pixel 6 |
| Body or pocket | 15 dB, tried 0–30 | [Leith & Farrell, 2020](https://arxiv.org/pdf/2006.06822): 15–20 dB |
| **Wi-Fi link budget against Bluetooth 2M** | +8 dB at 2.4 GHz, −4 dB at 5 GHz, tried ±5 | **weak:** transmit power of one phone ([FCC report, 2021](https://files.pine64.org/doc/cert/PinePhonePro%20SAR%20Evaluation%20Report-S21101902806001.pdf)), sensitivity of one chip ([datasheet, 2026](https://www.espressif.com/sites/default/files/documentation/esp32-c5_datasheet_en.pdf)) |
| Fading | 4 dB slow, Rician fast | assumption |
| Bluetooth headset delay | 65 ms in, 83 ms out | [ITU-T, 2016](https://www.itu.int/en/ITU-T/C-I/Documents/HFT/Nov-16/3rd%20ITU-T%20Test%20Event%20Performance%20of%20Mobile%20Phones%20as%20Gateways%2015-16%20November%202016.pdf) |
| **Host write limit** | 68/s for the whole phone, or none | measured once; whether it is per phone or per link is unknown |

**It cannot tell you:** how Murmur behaves, how much radio time your headsets really take, whether the hotspot survives a locked screen, the real delay of your headsets, or what people (not Whisper) understand. The Wi-Fi column for headset sharing only assumes short waits, so treat it as weak.

## Voice bench

- **Date:** 2026-12-23
- **Question:** how much intelligibility do wind, the headset call codec, packet loss and a second denoiser each cost?

### Method

| Part | What was used |
|---|---|
| Speech | 24 sentences, 5–11 s, 16 kHz: 12 Arabic (FLEURS `ar_eg` test) and 12 English (LibriSpeech dev-clean-2), different speakers where possible. Both CC BY 4.0 |
| Wind | Real recordings. Odd sentences: phone microphones, strong wind (Zenodo 6687982, CC BY 4.0). Even sentences: outdoors, strong wind (RWTH Aachen wind noise database, MIT). Wind speed is not documented in either set |
| Mixing | Speech active level fixed, wind added at 0, −10 and −20 dB SNR (full band). `clip` conditions clip the mix at 0.15 before anything else |
| Headset codec | mSBC through ffmpeg 6.1.1; CVSD simulated at 64 kHz with Bluetooth step parameters (`lib.py`). `msbc_dropN`: N % of 7.5 ms packets replaced by silence |
| Denoisers | GTCRN streaming ONNX (`502ebfa`), RNNoise (`70f1d25`, resampled to 48 kHz), DeepFilterNet3 (`7b14b89`, resampled to 48 kHz) |
| Opus | `opus_demo` from libopus 1.6.1 built with deep PLC, DRED and OSCE. VOIP, mono, 16 kHz, CBR. Loss: two-state model, mean burst 1.5 packets |
| Scores | ESTOI (pystoi 0–1, needs the clean reference) on all conditions. Word accuracy = 100 − WER from Whisper small (faster-whisper 1.2.1, int8, greedy), WER clipped at 100 %, on the conditions in `wer.py`. PLCMOS on the Opus runs |

### Files

- `lib.py` (codecs, denoisers, alignment), `gen.py` (wind and codec), `opusbench.py` (packet loss), `wer.py` (transcription), `agg.py` (tables), `export.py` (CSV), `fec_check.c` (when does Opus really send FEC)
- `results-wind.csv`, `results-opus.csv`: one row per sentence and condition. An empty `word_accuracy` means that condition was not transcribed
- Audio, models and transcripts are not committed (size and licences).

`setup.sh` fetches everything except RNNoise and DeepFilterNet, which `gen.py` also needs under `$BENCH_HOME/dl`. Order: `gen.py`, `opusbench.py`, then `wer.py FILE PART PARTS` (it appends, so delete old `*.w*` files first), `agg.py`, `export.py OUTDIR`.

### Main results

Mean over 24 sentences. Word accuracy / ESTOI. p-values are paired Wilcoxon tests, **not corrected** for the number of comparisons.

| Condition | 0 dB | −10 dB | −20 dB |
|---|---|---|---|
| mSBC only | 84 % / 0.67 | 78 % / 0.48 | 50 % / 0.31 |
| mSBC, then GTCRN | 79 % / 0.74 | 65 % / 0.54 (p = 0.0005) | 37 % / 0.33 (p = 0.008) |
| mSBC, then DeepFilterNet3 | 82 % / 0.81 | 67 % / 0.65 (p = 0.004) | 31 % / 0.39 (p = 0.0002) |
| RNNoise, mSBC, GTCRN | 79 % / 0.77 | 62 % / 0.60 (p = 0.0001) | 28 % / 0.40 (p = 0.0001) |

- **Denoisers raised ESTOI but lowered word accuracy** at −10 and −20 dB. p-values are for word accuracy against mSBC only.
- mSBC and CVSD on their own cost at most 2 points without wind.
- At 20 % packet loss, deep PLC alone did not improve word accuracy (76 % against 80 %, p = 0.07). FEC with deep PLC reached 82 % and DRED 86 %.

### Limits

- Speech and wind are mixed digitally. Real riders raise their voice, and real microphones overload in ways that additive mixing does not show.
- No real headset: its own noise suppression, gain control and packet concealment are missing.
- Whisper is a proxy for people. Use it to rank conditions, not as an absolute score. It is weaker on Arabic, and it writes numbers as digits, which counts as errors.
- ESTOI normalises each frequency band, so it hardly sees the benefit of a high-pass filter.
- 24 sentences: treat small differences as noise.
- DRED ran at 32 kbps and FEC at 24 kbps, so their gain is partly paid for in bitrate.
