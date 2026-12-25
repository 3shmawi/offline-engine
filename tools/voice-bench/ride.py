"""Ride simulator. No phones involved: it narrows the field tests, it does not replace evidence/.

  python ride.py calls OUT        two-way calls, iPhone and Android both talking: make the audio
  python ride.py links OUT        tests 3, 4, 5: headset sharing, distance, pocket, riders, delay (about a minute)
  python ride.py voice OUT        tests 1, 2, 7: make the audio (needs setup.sh)
  python ride.py score OUT I N    transcribe part I of N with Whisper; run the parts at the same time
  python ride.py report OUT       OUT/report.md
  python ride.py samples OUT      OUT/samples.html, to listen
"""
import csv, json, os, sys, glob, collections, numpy as np
from multiprocessing import get_context
Pool = get_context('fork').Pool      # Python 3.14 no longer forks by default
import engine, net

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

def scene(i):
    """Sentence i and a piece of real wind, set 0 dB(A) apart."""
    from lib import rd, active_rms, aweight, winds, speech
    U = speech('ar', 12) + speech('en', 12); W = winds(); src = np.concatenate(W['phone']) if i % 2 else W['outdoor'][0]
    rng = np.random.default_rng(500 + i); s = rd(U[i][0]); s = s / active_rms(s) * .05; o = rng.integers(0, len(src) - len(s)); w = src[o:o + len(s)] - src[o:o + len(s)].mean()
    vs = 20 * np.log10(active_rms(aweight(s))); vw = 20 * np.log10(np.sqrt((aweight(w) ** 2).mean())); return s, w * 10 ** ((vs - vw) / 20), rng
def chain(i):
    from lib import msbc, drop, hpf, gtcrn, align, FS
    import soundfile as sf
    s, w, rng = scene(i)
    T = {l: [net.path(l, sec=60, seed=900 + i, budget=WIFI_BUDGET if l == 'wifi' else 0)] for l in ('wifi', 'ble')}; res = []
    for n, (k, sh, q, dn, l) in V.items():
        x = s if not k else s + w * 10 ** (-snr(k, sh) / 20); x = x * min(1, .9 / np.abs(x).max())
        x = msbc(x); x = drop(x, q / 100, np.random.default_rng(i), plc=True) if q else x
        if dn: x = gtcrn(x)
        t = T[l][0]; y = align(msbc(talk(t['settings'], hpf(x, 150), t['made'], t['arrived'], rng)), s)[0]
        f = f'{OUT}/wav/{i:02d}_{n.replace(" ", "_").replace("/", "").replace("%", "").replace(",", "")}.wav'; sf.write(f, y / max(1, np.abs(y).max() / .95), FS); res.append(dict(i=i, lang='ar' if i < 12 else 'en', cond=n, snr=round(float(snr(k, sh)), 1) if k else None, file=f))
    return res
# ---------------------------------------------------------------- calls: both sides talk, both sides are judged
# id: (what happens, km/h, mic cover, metres, dB lost to pocket and body, radio time taken by the headsets, headset packets lost %)
CALLS = {
    'stand': ('واقفين جنب بعض', 0, 'bare', 2, 0, 0, 0),
    'bare': ('راكبين 20 كم/س، بينكم 10 م، المايك مكشوف', 20, 'bare', 10, 15, 0, 0),
    'cover': ('نفسها، بس غطا على المايك', 20, 'cover', 10, 15, 0, 0),
    'cover30': ('غطا على المايك، بينكم 30 م، الموبايل في الجيب', 20, 'cover', 30, 15, 0, 0),
    'cover50': ('غطا على المايك، بينكم 50 م، الموبايل في الجيب', 20, 'cover', 50, 15, 0, 0),
    'open50': ('غطا على المايك، بينكم 50 م، الموبايل على الدركسيون', 20, 'cover', 50, 0, 0, 0),
    'busy': ('غطا على المايك، بينكم 10 م، والسماعات زاحمة الراديو', 20, 'cover', 10, 15, .3, 10)}
if os.environ.get('RIDE_KMH'):   # the form on the workflow's Run button
    E = os.environ; k, m, b = float(E['RIDE_KMH']), float(E['RIDE_METRES']), {'handlebar': 0, 'pocket': 15}[E['RIDE_PHONE']]
    CALLS['yours'] = (f"اختبارك: {k:g} كم/س، {m:g} م، {'الموبايل في الجيب' if b else 'الموبايل على الدركسيون'}، {'مايك مكشوف' if E['RIDE_MIC'] == 'bare' else 'غطا على المايك'}", k, E['RIDE_MIC'], m, b, 0, 0)
def goal(m): return 90 if m <= 30 else 80      # % of words, docs/assessment.md (audio quality criterion), measured against the same sentences without a call
KINDS = {('wifi', 'ai'): 'Android مع Android أو iPhone، على Wi-Fi', ('ble', 'aa'): 'Android مع Android، على Bluetooth', ('ble', 'ai'): 'Android مع iPhone، على Bluetooth', ('ble', 'ii'): 'iPhone مع iPhone، على Bluetooth'}
RUNS = [(v, l, p, c) for v in ('after', 'before') for l, p in KINDS for c in CALLS if v == 'after' or p == 'ai']      # before = the plan, after = the tuned settings
RUNS += [('denoised', 'wifi', 'ai', c) for c in ('bare', 'cover30')]                                              # after + the free wind cleaner
HEAR = [*range(0, 6), *range(12, 18)]          # both sides hear the same 6 Arabic and 6 English sentences, so only the link and the mic differ
def radio(l, pr, c, S, seed):
    _, _, _, m, b, busy, _ = CALLS[c]; return net.arrivals(l, pr, seed=seed, F=S['F'], cap=S['cap'], phy=S['phy'], extra=S['copies'], d=m, body=b, busy=busy, budget=WIFI_BUDGET if l == 'wifi' else 0)
def talk(S, x, made, arrived, rng):
    """x through the engine's voice code on a random piece of a simulated link, one second into the talk."""
    x = np.r_[np.zeros(16000), x, np.zeros(3200)]; F = 20 * S.pack; n = len(x) // (16 * F) + 2; o = rng.integers(0, len(made) - n); m, a = made[o:o + n], arrived[o:o + n]; ok = np.isfinite(a)
    return engine.talk(S, x, m, a, F + (np.median((a - m)[ok]) if ok.any() else 0) + S.start)[0][16000:-3200]
def call_net(j):
    v, l, pr, c = j; S = net.START[l] if v == 'before' else net.best(l, pr); R = [net.judge(radio(l, pr, c, S, s), S, l) for s in range(200, 204)]
    return dict(version=v, link=l, phones=pr, call=c, sides=[{x: float(np.mean([r[n][x] for r in R])) for x in ('loss', 'p50', 'p95', 'gaps', 'drops', 'stretch')} for n in (0, 1)], S=S)
def call_audio(j):
    from lib import msbc, drop, align, FS
    import soundfile as sf
    i, N = j; s, w, _ = scene(i); out = []; f = f'{OUT}/wav/call_{i:02d}_clean.wav'; sf.write(f, s / np.abs(s).max() * .95, FS); out.append(dict(i=i, lang='ar' if i < 12 else 'en', cond='call/clean', snr=None, file=f)); mic = {}; done = {}
    for r in N:
        _, k, sh, m, b, busy, q = CALLS[r['call']]; key = (r['version'], k, sh, q)
        if key not in mic:                     # what leaves the talker's phone
            x = s if not k else s + w * 10 ** (-snr(k, sh) / 20); x = msbc(x * min(1, .9 / np.abs(x).max()))
            if q: x = drop(x, q / 100, np.random.default_rng(i), plc=True)
            mic[key] = CLEAN[r['version']](x)
        for n in (0, 1):                       # what each side hears
            c = f"call/{r['version']}/{r['link']}/{r['phones']}/{r['call']}/{n}"; a = radio(r['link'], r['phones'], r['call'], r['S'], 200 + i % 4)[0][n]; same = (key, r['link'], tuple(r['S'].values()), hash(a[1].tobytes()))
            if same not in done:               # the same audio over the same link is the same call: make and score it once
                y = msbc(talk(net.settings(r['link'], r['S']), mic[key], *a, np.random.default_rng(i)))
                if q: y = drop(y, q / 100, np.random.default_rng(i + 99), plc=True)
                y = align(y, s)[0]; done[same] = f"{OUT}/wav/{c.replace('/', '_')}_{i:02d}.wav"; sf.write(done[same], y / max(1, np.abs(y).max() / .95), FS)
            out.append(dict(i=i, lang='ar' if i < 12 else 'en', cond=c, snr=None, file=done[same]))
    return out
def _plan(x):
    from lib import hpf; return hpf(x, 150)
def _dpdf(x):
    from lib import align, dpdf; return _plan(align(dpdf(x), x)[0])
CLEAN = dict(before=_plan, after=_plan, denoised=_dpdf)        # microphone clean-up; tune_mic.py compares more of them
DPDF_DELAY = 40        # ms DPDFNet adds: 20 ms window + 2 frames of look-ahead (package/src/dpdfnet/audio.py removes the same 40 ms)
def calls(out):
    global OUT; OUT = out; os.makedirs(out + '/wav', exist_ok=True)
    with Pool() as p: N = p.map(call_net, RUNS, chunksize=1)
    with Pool() as p: A = [r for a in p.imap_unordered(call_audio, [(i, N) for i in HEAR]) for r in a]
    json.dump([{k: v for k, v in r.items() if k != 'S'} for r in N], open(out + '/calls.json', 'w')); json.dump(A, open(out + '/calls-voice.json', 'w')); print(len(A), 'call clips,', len({r['file'] for r in A}), 'different')

def voice(out):
    global OUT; OUT = out; os.makedirs(out + '/wav', exist_ok=True)
    with Pool() as p: R = [r for a in p.imap_unordered(chain, range(24)) for r in a]
    json.dump(R, open(out + '/voice.json', 'w')); print(len(R), 'clips')
def score(out, part, parts):
    from wer import Scorer
    S = Scorer(); D = collections.defaultdict(list)
    for f in ('calls-voice.json', 'voice.json'):
        if os.path.exists(f'{out}/{f}'):
            for r in json.load(open(f'{out}/{f}')): D[r['file']].append(r)
    with open(f'{out}/score.{part}', 'w') as f:
        for file in sorted(D, key=lambda x: ((D[x][0]['i'] % 12) * 2 + (D[x][0]['i'] >= 12), x))[part::parts]:
            words = round(1 - S(file, D[file][0]['i']), 3)
            for r in D[file]: f.write(json.dumps(dict(i=r['i'], lang=r['lang'], cond=r['cond'], snr=r['snr'], words=words)) + '\n')
            f.flush()

if __name__ == '__main__':
    cmd, out = sys.argv[1], os.path.abspath(sys.argv[2]); os.makedirs(out, exist_ok=True)
    if cmd == 'links': links(out)
    elif cmd == 'calls': calls(out)
    elif cmd == 'voice': voice(out)
    elif cmd == 'score': score(out, int(sys.argv[3]), int(sys.argv[4]))
    elif cmd == 'report': import report; report.report(out)
    elif cmd == 'samples': import report; report.samples(out)
