"""Look for the link settings that give the best call on BOTH sides, for every pair of phones, then check the winner on calls it never saw.

  python tune.py OUT      writes OUT/tune-net.json
The search uses seeds 0-3, the check seeds 100-111. Score = lost audio % on the worse side + 1 per 10 ms over the
250 ms target + 2 per silence over 200 ms a minute. A delay over 400 ms is ruled out.
"""
import itertools, json, sys, numpy as np
from multiprocessing import get_context
import net

W = 8.0   # 2.4 GHz link budget, as in ride.py
SCEN = {'2 m, open': dict(d=2, body=0), '10 m, pocket': dict(d=10, body=15), '30 m, pocket': dict(d=30, body=15), '50 m, pocket': dict(d=50, body=15), '50 m, handlebar': dict(d=50, body=0), '10 m, pocket, headsets busy': dict(d=10, body=15, busy=.3)}
PAIRS = {'wifi': ('ai',), 'ble': ('aa', 'ai', 'ii')}   # the Wi-Fi model has no difference between phones: we measured none
# 10 ms Wi-Fi packets scored 0.28 against 0.34 for 20 ms, for twice the packets: left out
SPACE = {'wifi': dict(F=(20, 40), lo=(0, 10, 20, 40, 60), hi=(60, 80, 100, 140, 180), pct=(90, 95, 97, 99, 99.7), red=((), (1,), (2,), (3,), (4,), (1, 2), (2, 4), (1, 3), (2, 5), (3, 6), (1, 2, 3))),
         'ble': dict(F=(20, 40, 60), lo=(0, 20, 40, 60), hi=(80, 110, 140, 180, 240), pct=(90, 95, 97, 99), cap=(100, 150, 200, 300), phy=('2M', '1M'))}
def cost(r): return r['loss'] + max(0, r['p95'] - 250) / 10 + 2 * r['gaps'] + (1000 if r['p95'] > 400 else 0)
def one(j):
    """One call replayed with every candidate. The radio and the buffer's statistics are worked out once and reused."""
    link, pair, sc, seed, sets = j; A = {}; T = {}; out = []
    pcts = sorted({float(S['pct']) for S in sets})
    for S in sets:
        k = (S['F'], S['cap'], S['phy'], len(S['red'])); q = (k, S['red']); F = float(S['F']); n = pcts.index(float(S['pct']))
        if k not in A: A[k] = net.arrivals(link, pair, seed=seed, budget=W if link == 'wifi' else 0, F=k[0], cap=k[1], phy=k[2], extra=k[3], **SCEN[sc])
        if q not in T: T[q] = [(a, e, *net.tracks(a, e, F, np.array(pcts))) for a, e in ((a, net.recovered(e, S['red'])) for a, e in A[k][0])]
        out.append([[r[x] for x in ('loss', 'p50', 'p95', 'gaps')] for r in (net.numbers(*net.play(a, e, F, l, w[n], float(S['lo']), float(S['start']), float(S['hi'])), S['F'], 'hfp', 300, A[k][1]) for a, e, l, w in T[q])])
    return out
def run(p, link, sets, seeds):
    """-> array [setting, pair, situation, seed, side, (loss, p50, p95, gaps)]"""
    K = [(link, pr, sc, s, sets) for pr in PAIRS[link] for sc in SCEN for s in seeds]; R = np.array(p.map(one, K, chunksize=1))
    return R.reshape(len(PAIRS[link]), len(SCEN), len(seeds), len(sets), 2, 4).transpose(3, 0, 1, 2, 4, 5)
def score(R): return np.array([np.mean([max(cost(dict(zip(('loss', 'p50', 'p95', 'gaps'), s))) for s in c) for c in S.reshape(-1, 2, 4)]) for S in R])
def search(p, link):
    best = dict(net.START[link]); bc = score(run(p, link, [best], range(4)))[0]; log = [('start', float(bc))]; print(link, log[-1], flush=True)
    while True:                                              # two settings at a time, until nothing helps
        before = bc
        for ks in itertools.combinations(SPACE[link], 2):
            C = [{**best, **dict(zip(ks, v))} for v in itertools.product(*(SPACE[link][k] for k in ks))]
            C = [dict(c, start=min(max(c['start'], c['lo']), c['hi'])) for c in C if c['lo'] <= c['hi']]
            s = score(run(p, link, C, range(4))); i = int(np.argmin(s))
            if s[i] < bc - .05: best, bc = C[i], s[i]; log.append((', '.join(f'{k}={best[k]}' for k in ks), float(bc))); print(link, log[-1], flush=True)
        if before - bc < .1: return best, log
if __name__ == '__main__':
    out = sys.argv[1]; res = {}
    with get_context('fork').Pool() as p:
        for link in (sys.argv[2:] or ('wifi', 'ble')):
            best, log = search(p, link); R = run(p, link, [net.START[link], best], range(100, 112)); s = score(R); M = R.mean(3)
            res[link] = dict(best=best, log=log, score=s.tolist(), pairs=PAIRS[link], situations=list(SCEN), numbers=M.tolist()); print(f'\n{link}: unseen calls {s[0]:.1f} -> {s[1]:.1f}\n  {best}')
            for a, pr in enumerate(PAIRS[link]):
                for b, sc in enumerate(SCEN):
                    f = lambda v: ' | '.join(f'{x[0]:4.1f}% {x[2]:3.0f}ms {x[3]:4.1f}' for x in M[v, a, b]); print(f'  {pr} {sc:28s} {f(0)}   ->   {f(1)}')
            json.dump(res, open(out + f"/tune-{link}.json", 'w'), indent=1); res = {}
