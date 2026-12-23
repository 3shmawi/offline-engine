# Voice bench: wind, headset codec, denoisers and packet loss (simulation)

Supports `docs/research/2026-12-23-voice-quality.ar.md`. This is a **computer simulation, not device evidence**: no phone, headset or radio was involved, so it does not belong in `evidence/`.

- **Date:** 2026-12-23
- **Question:** how much intelligibility do wind, the headset call codec, packet loss and a second denoiser each cost?

## Method

| Part | What was used |
|---|---|
| Speech | 24 sentences, 5–11 s, 16 kHz: 12 Arabic (FLEURS `ar_eg` test) and 12 English (LibriSpeech dev-clean-2), different speakers where possible. Both CC BY 4.0 |
| Wind | Real recordings. Odd sentences: phone microphones, strong wind (Zenodo 6687982, CC BY 4.0). Even sentences: outdoors, strong wind (RWTH Aachen wind noise database, MIT). Wind speed is not documented in either set |
| Mixing | Speech active level fixed, wind added at 0, −10 and −20 dB SNR (full band). `clip` conditions clip the mix at 0.15 before anything else |
| Headset codec | mSBC through ffmpeg 6.1.1; CVSD simulated at 64 kHz with Bluetooth step parameters (`lib.py`). `msbc_dropN`: N % of 7.5 ms packets replaced by silence |
| Denoisers | GTCRN streaming ONNX (`502ebfa`), RNNoise (`70f1d25`, resampled to 48 kHz), DeepFilterNet3 (`7b14b89`, resampled to 48 kHz) |
| Opus | `opus_demo` from libopus 1.6.1 built with deep PLC, DRED and OSCE. VOIP, mono, 16 kHz, CBR. Loss: two-state model, mean burst 1.5 packets |
| Scores | ESTOI (pystoi 0–1, needs the clean reference) on all conditions. Word accuracy = 100 − WER from Whisper small (faster-whisper 1.2.1, int8, greedy), WER clipped at 100 %, on the conditions in `wer.py`. PLCMOS on the Opus runs |

## Files

- `lib.py` (codecs, denoisers, alignment), `gen.py` (wind and codec), `opusbench.py` (packet loss), `wer.py` (transcription), `agg.py` (tables), `export.py` (CSV), `fec_check.c` (when does Opus really send FEC)
- `results-wind.csv`, `results-opus.csv`: one row per sentence and condition. An empty `word_accuracy` means that condition was not transcribed
- Audio, models and transcripts are not committed (size and licences).

`lib.py` expects the datasets under `data/` and the built tools under `dl/`; there is no download script. Order: `gen.py`, `opusbench.py`, then `wer.py FILE PART PARTS` (it appends, so delete old `*.w*` files first), `agg.py`, `export.py OUTDIR`. Needs numpy, scipy, soundfile, onnxruntime, numba, pystoi, speechmos, faster-whisper and jiwer.

## Main results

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

## Limits

- Speech and wind are mixed digitally. Real riders raise their voice, and real microphones overload in ways that additive mixing does not show.
- No real headset: its own noise suppression, gain control and packet concealment are missing.
- Whisper is a proxy for people. Use it to rank conditions, not as an absolute score. It is weaker on Arabic, and it writes numbers as digits, which counts as errors.
- ESTOI normalises each frequency band, so it hardly sees the benefit of a high-pass filter.
- 24 sentences: treat small differences as noise.
- DRED ran at 32 kbps and FEC at 24 kbps, so their gain is partly paid for in bitrate.
