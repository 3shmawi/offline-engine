"""Ride simulator. No phones involved: it narrows the field tests, it does not replace evidence/.

  python ride.py links OUT        tests 3, 4, 5: headset sharing, distance, pocket, riders, delay (about a minute)
  python ride.py voice OUT        tests 1, 2, 7: make the audio (needs setup.sh)
  python ride.py score OUT I N    transcribe part I of N with Whisper; run the parts at the same time
  python ride.py report OUT       OUT/report.md
  python ride.py samples OUT      OUT/samples.html, to listen
"""
import csv, json, os, sys, glob, collections, numpy as np
from multiprocessing import Pool
import net

# ---- What the ride is made of. Sources and dates: README.md, "Ride simulator". (*) = assumption, no source found
WIND_20 = 90.0        # dB(A) at an ear-level mic at 20 km/h (84-95 measured)
PER_DOUBLING = 12.0   # dB when the speed doubles
VOICE_1M = (57, 73)   # dB(A) at 1 m: normal voice, loud voice (the most a rider keeps up)
EAR_GAIN = 15.0       # (*) own voice at the ear mic minus 1 m. No measurement found; 5 dB wrong = the speeds are off by a factor of 1.33
LOMBARD = 0.6         # dB of extra voice per dB of noise above 48 dB(A)
SHIELD = {'bare': 0, 'cover': 18, 'fur': 27}   # dB less wind: hearing-aid mic cover, fur on a lavalier
WIFI = {'2.4 GHz': 8.0, '5 GHz': -4.0}   # (*) dB, link budget minus BLE 2M: one phone's transmit power, one chip's sensitivity
WIFI_BUDGET = WIFI['2.4 GHz']
OK = dict(p95=400, loss=10, gaps=1)            # a link passes when all three hold (gaps: silences > 200 ms per minute)

def wind_level(kmh, shield): return WIND_20 + PER_DOUBLING * np.log2(kmh / 20) - SHIELD[shield]
def snr(kmh, shield):
    heard = wind_level(kmh, 'bare')            # the rider raises the voice for the wind at the ear, not for the shielded mic
    return min(VOICE_1M[1], VOICE_1M[0] + LOMBARD * max(0, heard - 48)) + EAR_GAIN - wind_level(kmh, shield)

# ---------------------------------------------------------------- links
DIST = (5, 10, 15, 20, 25, 30, 40, 50, 60, 75, 100, 125, 150)
def run(kw):
    R = [net.path(seed=s, **kw) for s in range(3)]; r = {k: float(np.mean([x[k] for x in R])) for k in ('loss', 'p50', 'p95', 'gaps', 'drops')}
    r['pass'] = all(r[k] <= v for k, v in OK.items()); return r
def spike(busy, sec=300):
    """What the spike app's Bluetooth quick test (70 B x 50/s both ways) would show with that much radio time taken."""
    P = []
    for s in range(3):
        rng = np.random.default_rng(s); d = sec * 1000.; a = np.arange(0, d, 20.) + rng.random(); b = a + rng.random() * 20
        o, _, _ = net.ble_pair(a, b, net.Radio(d, rng, busy=busy), d, rng, echo=True); x = o - a; P.append(np.percentile(x[np.isfinite(x)], [50, 95]))
    return dict(zip(('rtt_p50', 'rtt_p95'), map(float, np.mean(P, 0))))
def one(j):
    """One situation, or with 'reach': the longest distance (each phone to the host) that still passes."""
    name, kw = j; row = dict(name=name, **{k: str(v) for k, v in kw.items()})
    if name == 'headset' and kw['link'] == 'ble': row.update(spike(kw['busy']))
    if name != 'reach': return dict(row, **run(kw))
    lo, hi, body = -1, len(DIST), kw['body']
    while hi - lo > 1:
        m = (lo + hi) // 2; lo, hi = (m, hi) if run(dict(kw, d=(DIST[m],) * 2, body=(body,) * 2))['pass'] else (lo, m)
    return dict(row, reach=DIST[lo] if lo >= 0 else 0)
def grid():
    g = []; W = dict(budget=WIFI_BUDGET)
    for l in ('ble', 'wifi'):
        w = W if l == 'wifi' else {}
        g += [('delay', dict(link=l, ears=e, host_talks=h, **w)) for e in ('hfp', 'wired') for h in (False, True)]
        g += [('headset', dict(link=l, busy=b, **w)) for b in (0, .05, .1, .15, .2, .3, .4, .5)]
        g += [('riders', dict(link=l, riders=n, talkers=t, host_writes=h, **w)) for n in range(3, 9) for t in (1, 2, 3) for h in ((None, 68) if l == 'ble' else (None,))]
    for body in (0, 7, 15, 20, 30):
        g += [('reach', dict(link='ble', phy=p, body=body)) for p in ('1M', '2M')]
        g += [('reach', dict(link='wifi', budget=b, body=body)) for b in (WIFI['5 GHz'], WIFI_BUDGET - 5, WIFI_BUDGET, WIFI_BUDGET + 5)]
    g += [('buffer', dict(link='ble', buf=(40, 80, h), d=(d, d), body=(b, b))) for h in (110, 150, 200) for d, b in ((1, 0), (20, 15))]
    g += [('stale', dict(link='ble', busy=.15, cap=c)) for c in (None, 100, 150, 200)]
    return g
def links(out):
    with Pool() as p: R = p.map(one, grid(), chunksize=1)
    keys = list(dict.fromkeys(k for r in R for k in r))
    with open(f'{out}/links.csv', 'w', newline='') as f:
        w = csv.DictWriter(f, keys, lineterminator='\n'); w.writeheader(); w.writerows({k: (round(v, 2) if isinstance(v, float) else v) for k, v in r.items()} for r in R)
    print(len(R), 'link situations')

# ---------------------------------------------------------------- voice
# name: (km/h, shield, headset packets lost in %, denoiser, link)
V = {'still': (0, 'bare', 0, None, 'wifi'), 'still, headset drops 10%': (0, 'bare', 10, None, 'wifi'), 'still, headset drops 20%': (0, 'bare', 20, None, 'wifi')}
V.update({f'{k} km/h, {s}': (k, s, 0, None, 'wifi') for k in (15, 20, 25, 30) for s in SHIELD})
V.update({f'20 km/h, {s}, headset drops {q}%': (20, s, q, None, 'wifi') for s in ('bare', 'cover') for q in (10, 20)})
V.update({f'{k} km/h, {s}, GTCRN': (k, s, 0, 'gtcrn', 'wifi') for k, s in ((20, 'bare'), (20, 'cover'), (30, 'cover'))})
V.update({'20 km/h, cover, BLE': (20, 'cover', 0, None, 'ble'), 'still, BLE': (0, 'bare', 0, None, 'ble')})

def chain(i):
    from lib import rd, active_rms, aweight, winds, speech, msbc, drop, hpf, gtcrn, opus, align, FS
    import soundfile as sf
    U = speech('ar', 12) + speech('en', 12); W = winds(); src = np.concatenate(W['phone']) if i % 2 else W['outdoor'][0]
    rng = np.random.default_rng(500 + i); s = rd(U[i][0]); s = s / active_rms(s) * .05; o = rng.integers(0, len(src) - len(s)); w = src[o:o + len(s)] - src[o:o + len(s)].mean()
    vs = 20 * np.log10(active_rms(aweight(s))); vw = 20 * np.log10(np.sqrt((aweight(w) ** 2).mean())); w = w * 10 ** ((vs - vw) / 20)     # now 0 dB(A) apart
    T = {l: [net.path(l, sec=60, seed=900 + i, budget=WIFI_BUDGET if l == 'wifi' else 0)] for l in ('wifi', 'ble')}; res = []
    for n, (k, sh, q, dn, l) in V.items():
        x = s if not k else s + w * 10 ** (-snr(k, sh) / 20); x = x * min(1, .9 / np.abs(x).max())
        x = msbc(x); x = drop(x, q / 100, np.random.default_rng(i), plc=True) if q else x
        if dn: x = gtcrn(x)
        t = T[l][0]; a = rng.integers(0, len(t['trace']) - 600) if l == 'wifi' else rng.integers(0, len(t['trace']) - 300)
        y = opus(hpf(x, 150), 24000 if l == 'wifi' else 16000, t['frame'], t['trace'][a:a + 600], dec=5); y = msbc(y); y, _ = align(y, s)
        f = f'{OUT}/wav/{i:02d}_{n.replace(" ", "_").replace("/", "").replace("%", "").replace(",", "")}.wav'; sf.write(f, y / max(1, np.abs(y).max() / .95), FS); res.append(dict(i=i, lang='ar' if i < 12 else 'en', cond=n, snr=round(float(snr(k, sh)), 1) if k else None, file=f))
    return res
def voice(out):
    global OUT; OUT = out; os.makedirs(out + '/wav', exist_ok=True)
    with Pool() as p: R = [r for a in p.imap_unordered(chain, range(24)) for r in a]
    json.dump(R, open(out + '/voice.json', 'w')); print(len(R), 'clips')
def score(out, part, parts):
    from wer import Scorer
    S = Scorer(); R = sorted(json.load(open(out + '/voice.json')), key=lambda r: ((r['i'] % 12) * 2 + (r['i'] >= 12), r['cond']))[part::parts]
    with open(f'{out}/score.{part}', 'w') as f:
        for r in R: f.write(json.dumps(dict(i=r['i'], lang=r['lang'], cond=r['cond'], snr=r['snr'], words=round(1 - S(r['file'], r['i']), 3))) + '\n'); f.flush()

if __name__ == '__main__':
    cmd, out = sys.argv[1], os.path.abspath(sys.argv[2]); os.makedirs(out, exist_ok=True)
    if cmd == 'links': links(out)
    elif cmd == 'voice': voice(out)
    elif cmd == 'score': score(out, int(sys.argv[3]), int(sys.argv[4]))
    elif cmd == 'report': import report; report.report(out)
    elif cmd == 'samples': import report; report.samples(out)
