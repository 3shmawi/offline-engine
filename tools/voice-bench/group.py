"""Calls with 3, 5 and 8 phones through one host, for every mix of phones. Bluetooth tries packet sizes and buffers for each group; Wi-Fi uses the one setting in net.BEST.

  python group.py OUT      writes OUT/groups.json
Members sit 10 or 30 m from the host, phones in pockets. Search seeds 0-1, reported numbers seeds 100-103.
"""
import itertools, json, sys, numpy as np
from multiprocessing import get_context
import net
from tune import cost, W

MIX = {'all Android': ('a', 'aa'), 'all iPhone': ('i', 'ii'), 'mixed, Android host': ('a', 'ai'), 'mixed, iPhone host': ('i', 'ai')}   # host, members
WRITES = {'a': 68, 'i': None}      # Bluetooth writes/s for the whole host. iPhone: never measured, so no limit is an upper bound
CASES = [(l, m, n, t, d) for l in ('wifi', 'ble') for m in MIX for n in (3, 5, 8) for t in (1, 2) for d in (10, 30) if l == 'ble' or MIX[m][0] == 'a']
B = net.best('wifi'); TRY = {'wifi': [dict(F=B['F'], buf=(B['lo'], B['start'], B['hi'], B['pct']), copies=B['copies'], wait=B['wait'])],      # one Wi-Fi setting for every group size
       'ble': [dict(F=F, buf=(lo, max(lo, 60), hi, 97), cap=c, phy=y, wait=net.best('ble')['wait']) for F in (20, 40, 60) for lo, hi in ((60, 80), (40, 110), (60, 140), (60, 200)) for c in (100, 150, 250) for y in ('2M', '1M')]}
def allowed(c, S): return S.get('phy') != '1M' or MIX[c[1]][1] == 'aa' or MIX[c[1]][0] == 'a'      # an app cannot choose the PHY between two iPhones
def one(j):
    (link, mix, n, talkers, d), S, seed = j; host, mem = MIX[mix]; R = []
    for a, b in {(mem[0], mem[1]), (mem[1], mem[0])}:          # both directions between the two kinds of phone
        R.append(net.path(link, sec=120, seed=seed, d=(d, d), body=(15, 15), riders=n, talkers=talkers, budget=W, host_writes=WRITES[host], phones=a + host + b, **S))
    w = max(R, key=cost); return [float(w[k]) for k in ('loss', 'p50', 'p95', 'gaps')]
def mean(R): return np.mean([cost(dict(zip(('loss', 'p50', 'p95', 'gaps'), r))) for r in R])
if __name__ == '__main__':
    with get_context('fork').Pool() as p:
        K = [(c, S, s) for c in CASES for S in TRY[c[0]] if allowed(c, S) for s in (0, 1)]; R = p.map(one, K, chunksize=8); best = {}
        for i in range(0, len(K), 2):
            c, S, _ = K[i]; s = mean(R[i:i + 2]); best = {**best, c: min(best.get(c, (1e9, None)), (s, S), key=lambda x: x[0])}
        V = p.map(one, [(c, best[c][1], s) for c in CASES for s in range(100, 104)], chunksize=1); out = []
    for i, c in enumerate(CASES):
        r = dict(zip(('loss', 'p50', 'p95', 'gaps'), np.mean(V[4 * i:4 * i + 4], 0).tolist())); ok = r['p95'] <= 400 and r['loss'] <= 10 and r['gaps'] <= 1
        out.append(dict(zip(('link', 'mix', 'phones', 'talkers', 'metres'), c), best=best[c][1], ok=bool(ok), **r)); print(*c, '|', f"lost {r['loss']:.1f}% p95 {r['p95']:.0f} ms silences {r['gaps']:.1f}", 'pass' if ok else 'FAIL', '|', best[c][1])
    json.dump(out, open(sys.argv[1] + '/groups.json', 'w'), indent=1)
