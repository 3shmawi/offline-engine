"""Try ways of cleaning the microphone signal in wind. Scored by ride.py score, compared by tune_mic.py show.

  python tune_mic.py make OUT          clips in OUT/wav + OUT/voice.json
  python ride.py score OUT I N         words understood
  python tune_mic.py show OUT
"""
import json, os, sys, glob, numpy as np
from multiprocessing import get_context
import ride
WIND = {'20 km/h, bare': (20, 'bare'), '30 km/h, cover': (30, 'cover')}
HP = lambda L, x: L.hpf(x, 150)
VAR = {'plan: no denoiser': lambda x, d, L: HP(L, x), 'no high-pass': lambda x, d, L: x, 'GTCRN half strength': lambda x, d, L: HP(L, .5 * x + .5 * d),
       **{f'{m} {"full" if l is None else f"max {l} dB"}': (lambda m, l: lambda x, d, L: HP(L, L.align(L.dpdf(x, m, l), x)[0]))(m, l) for m in ('dpdfnet2', 'dpdfnet8') for l in (None, 6, 12)}}
def chain(i):
    import lib as L, soundfile as sf
    s, w, _ = ride.scene(i); res = [('clean', None, s)]
    for n, (k, sh) in WIND.items():
        q = ride.snr(k, sh); x = s + w * 10 ** (-q / 20); x = L.msbc(x * min(1, .9 / np.abs(x).max())); d, _ = L.align(L.gtcrn(x), x)
        for v, f in VAR.items(): res.append((f'{n} | {v}', q, L.align(L.msbc(L.opus(f(x, d, L), 24000, 20)), s)[0]))
    out = []
    for j, (c, q, y) in enumerate(res): f = f'{OUT}/wav/{i:02d}_{j:02d}.wav'; sf.write(f, y / max(1, np.abs(y).max() / .95), L.FS); out.append(dict(i=i, lang='ar' if i < 12 else 'en', cond=c, snr=None if q is None else float(q), file=f))
    return out
if __name__ == '__main__':
    cmd, OUT = sys.argv[1:3]
    if cmd == 'make':
        os.makedirs(OUT + '/wav', exist_ok=True)
        with get_context('fork').Pool() as p: R = [r for a in p.imap_unordered(chain, range(24)) for r in a]
        json.dump(R, open(OUT + '/voice.json', 'w')); print(len(R), 'clips')
    else:
        from scipy.stats import wilcoxon
        D = {(r['cond'], r['i']): r['words'] for f in glob.glob(OUT + '/score.*') for r in map(json.loads, open(f))}; m = lambda c: np.array([D[c, i] for i in range(24)])
        print(f"clean {100 * m('clean').mean():.0f}%")
        for n in WIND:
            b = m(f'{n} | plan: no denoiser')
            for v in VAR: x = m(f'{n} | {v}'); print(f'{n:16s} {v:26s} {100 * x.mean():.0f}%', '' if (x == b).all() else f'p={wilcoxon(x, b).pvalue:.2f}')
