"""Compare the network model with the owner's desk runs: python calibrate.py [--fit]"""
import csv, sys, itertools, pathlib, numpy as np
from multiprocessing import get_context
Pool = get_context('fork').Pool      # Python 3.14 no longer forks by default
import net
E = pathlib.Path(__file__).resolve().parents[2] / 'evidence/stage-1/data'
RUNS = {  # name: (host folder, member folder, seconds, host rate, member rate, Android write batching)
    'tune: 118 B x 25/s': ('2026-12-23-quick-1/20261223-124735-BLE-HOST-CPH2565', '2026-12-23-quick-1/20261223-124739-BLE-MEMBER-iPhone', 152, 25, 25, 0),
    'check: 70 B x 50/s': ('2026-12-23-ble-2/20261223-213845-BLE-HOST-CPH2565', '2026-12-23-ble-2/20261223-213847-BLE-MEMBER-iPhone', 174, 50, 50, 40),
    'check: 12 min locked': ('2026-12-23-ble-2/20261223-214744-BLE-HOST-CPH2565', '2026-12-23-ble-2/20261223-214756-BLE-MEMBER-iPhone', 745, 50, 25, 40)}
def measured(f):
    R = [r for r in csv.DictReader(open(E / f / 'metrics.csv')) if r['rtt_p50_ms'] and int(r['peers'] or 0) > 0]
    g = lambda k: np.array([float(r[k]) for r in R]); return np.median(g('rtt_p50_ms')), np.median(g('rtt_p95_ms')), np.percentile(g('rtt_max_ms'), 99)
def stats(sent, back):
    r = back - sent; s = (sent // 1000).astype(int); P = [np.percentile(r[s == k], [50, 95, 100]) for k in np.unique(s) if np.isfinite(r[s == k]).all()]
    P = np.array(P); return np.median(P[:, 0]), np.median(P[:, 1]), np.percentile(P[:, 2], 99)
def simulated(sec, ra, rb, batch, seed=0):
    rng = np.random.default_rng(seed); d = sec * 1000.; J = lambda r: np.sort(np.arange(0, d, 1000 / r) + rng.random() * 20 + rng.normal(0, 2, int(np.ceil(d * r / 1000))))
    a, b = J(ra), J(rb); o0, o1, _ = net.ble_pair(a, b, net.Radio(d, rng), d, rng, echo=True, batch_a=batch); return stats(a, o0), stats(b, o1)
def error(g):
    net.CI, net.ANDROID_TX, net.STACK, net.DESK_PER = g; m = RUNS['tune: 118 B x 25/s']
    T = np.array([measured(m[0]), measured(m[1])]); S = np.array(simulated(*m[2:])); return (np.mean(np.abs(S - T)[:, :2] / T[:, :2]), *g)
if __name__ == '__main__':
    if '--fit' in sys.argv:
        grid = list(itertools.product((15., 22.5, 30., 45.), (0, 4, 8, 12, 16, 20), (1, 3, 6, 9), (.02, .05, .1, .15, .2)))
        with Pool() as p: best = p.map(error, grid)
        for b in sorted(best)[:8]: print('error %.3f CI %.1f android_tx %d stack %d per %.2f' % b)
        sys.exit()
    bad = 0
    for n, m in RUNS.items():
        for side, M, S in zip(('Android', 'iPhone'), (measured(m[0]), measured(m[1])), simulated(*m[2:])):
            e = [abs(s - x) / x for s, x in zip(S[:2], M[:2])]; ok = e[0] < .25 and e[1] < .15; bad += not ok  # p95 sets the jitter buffer, so it is held tighter
            print(f'{n:22s} {side:8s} measured p50 {M[0]:4.0f} p95 {M[1]:4.0f} max99 {M[2]:4.0f} | simulated {S[0]:4.0f} {S[1]:4.0f} {S[2]:4.0f} | {"ok" if ok else "OFF by %.0f%%" % (100 * max(e))}')
    sys.exit(bad > 0)
