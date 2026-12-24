"""Packet-level model of the two candidate links, tuned on the 2026-12-23 desk runs. Times in ms.

BLE: L2CAP is reliable. A failed exchange ends the connection event, so loss becomes +1 interval of delay.
Wi-Fi: UDP over a phone hotspot. A few MAC retries, then the packet is gone.
"""
import numpy as np
from scipy.signal import lfilter

# Tuned on ONE run (118 B x 25/s, BLE) by calibrate.py; the other runs only check it.
CI = 30.0            # connection interval
ANDROID_TX = 12.0    # extra time from write() to the radio queue on Android
STACK = 3.0          # receive path, either phone
DESK_PER = 0.10      # failed exchanges per event on the desk
BATCH = 40.0         # StreamLink.BLE_WRITE_INTERVAL_MS
SUPERVISION = 4000.0 # silence that drops a BLE link (Apple's guideline allows 2-6 s)
RECONNECT = 5000.0   # assumption; the desk runs needed 4-7 s from start

R0 = {'1M': 390.0, '2M': 260.0}   # metres where a BLE link dies in the open, no body (Pixel 6, UCLouvain thesis 2026)
N = 2.2                           # path-loss exponent, open road (2.0-2.4)
POCKET = 15.0                     # dB lost by one body between the phones (measured range 7-20)


def rice(k_db, n, rng):
    """Fast fading power in dB relative to its mean."""
    k = 10 ** (k_db / 10); s = np.sqrt(1 / (2 * (k + 1))); m = np.sqrt(k / (k + 1))
    return 10 * np.log10((m + s * rng.standard_normal(n)) ** 2 + (s * rng.standard_normal(n)) ** 2 + 1e-9)


def shadow(n, step, rng, sigma=4.0, tau=1500.0):
    """Slow fading (dB): body sway and passing traffic. AR(1), correlation time tau."""
    a = np.exp(-step / tau); e = rng.standard_normal(n) * sigma * np.sqrt(1 - a * a); e[0] = rng.standard_normal() * sigma
    return lfilter([1], [1, -a], e)


def margin(d, body, r0): return 10 * N * np.log10(r0 / max(d, 0.5)) - body


class Radio:
    """Success of BLE exchange number i, for one link."""
    def __init__(s, dur, rng, d=None, body=0.0, phy="2M", busy=0.0, per=None):
        n = int(dur / CI) + 400; per = DESK_PER if per is None else per
        ok = rng.random(n) >= per
        if d is not None: ok &= margin(d, body, R0[phy]) + shadow(n, CI, rng) + rice(3 if body else 8, n, rng) > 0
        if busy: ok &= rng.random(n) >= busy          # radio taken by the phone's own headset
        s.ok = ok; s.phase = rng.random() * CI


def ble_pair(a, b, ra, dur, rng, echo=False, batch_a=BATCH, per_event=6, cap=None):
    """One link, both ways. a: Android side send times, b: iPhone side. Returns arrivals; with echo=True, round trips."""
    q = {0: [(t, i, 0) for i, t in enumerate(a)], 1: [(t, i, 0) for i, t in enumerate(b)]}
    pos = {0: 0, 1: 0}; out = {0: np.full(len(a), np.inf), 1: np.full(len(b), np.inf)}; last = -1e9; ready = {0: [], 1: []}
    import heapq
    for s in (0, 1): heapq.heapify(q[s])
    k = 0; dead_since = None; drops = 0; hold = 0.0; org = (a, b)
    while k < len(ra.ok):
        t = ra.phase + k * CI
        # Android writer: at most one burst every batch_a ms, then takes all that waits
        while q[0] and q[0][0][0] <= t:
            w = max(q[0][0][0], last + batch_a)
            if w > t: break
            while q[0] and q[0][0][0] <= w: _, i, e = heapq.heappop(q[0]); ready[0].append((w + ANDROID_TX, i, e))
            last = w
        while q[1] and q[1][0][0] <= t: x = heapq.heappop(q[1]); ready[1].append(x)
        if t < hold: k += 1; continue
        if cap is not None: ready = {s: [x for x in ready[s] if t - org[s][x[1]] <= cap] for s in (0, 1)}  # drop stale audio before sending
        if ra.ok[k]:
            dead_since = None
            for s in (0, 1):
                n = 0
                while ready[s] and ready[s][0][0] <= t and n < per_event:
                    _, i, e = ready[s].pop(0); at = t + STACK; n += 1
                    if echo and not e: heapq.heappush(q[1 - s], (at, i, 1))
                    elif echo: out[1 - s][i] = at
                    else: out[s][i] = at
        else:
            dead_since = t if dead_since is None else dead_since
            if t - dead_since > SUPERVISION: drops += 1; hold = t + RECONNECT; dead_since = None; ready = {0: [], 1: []}
        k += 1
        if k * CI > dur and not (ready[0] or ready[1] or q[0] or q[1]): break
    return out[0], out[1], drops


# ---- Wi-Fi hotspot, UDP. Desk shape: median 2.5 ms one way, rare stalls (power save, contention).
AIR = .45  # ms on air per voice packet at 6 Mbps, the slowest rate (used at the edge of range)
def wifi(a, dur, rng, d=None, body=0.0, budget=0.0, busy=0.0, copies=1, talkers=1):
    """Arrival times; inf = lost. budget: link-budget difference from BLE 2M in dB."""
    n = len(a); x = 1.5 + rng.exponential(1.2, n) + (rng.random(n) < .08) * rng.exponential(9, n)
    for s in np.arange(0, dur, 1000.0):                       # stalls: nothing leaves for a while, then a burst
        if rng.random() < .05: b = s + rng.random() * 1000; h = rng.uniform(20, 110); m = (a >= b) & (a < b + h); x[m] = np.maximum(x[m], b + h - a[m])
    lost = rng.random(n) < .002
    if d is not None:
        i = np.minimum((a / 15).astype(int), int(dur / 15) + 9); m = int(dur / 15) + 10      # fading constant for 15 ms: retries do not help much
        lost |= (margin(d, body, R0['2M']) + budget + shadow(m, 15.0, rng) + rice(3 if body else 8, m, rng))[i] < 0
    if busy: x += (rng.random(n) < busy) * rng.uniform(1, 6, n)   # waits for the headset's reserved slots
    rho = min(.95, talkers * (copies + 1) * AIR / 20)             # share of airtime used by the group
    x += AIR * rng.integers(0, copies, n) + rng.exponential(AIR * rho / (1 - rho), n)
    return np.where(lost, np.inf, a + x)


def jitter(a, t, frame, lo, start, hi):
    """Adaptive buffer. Returns (lost per packet, buffer+network delay per packet)."""
    n = len(a); tr = t - a; f = np.isfinite(tr); base = np.full(n, np.nan); lost = np.ones(n, bool); delay = np.empty(n)
    w = max(1, int(2000 / frame)); D = tgt = start; mn = np.min(tr[f][:w]) if f.any() else 0.0; hist = []
    for i in range(n):
        delay[i] = mn + D; now = a[i] + mn + D
        if f[i]: lost[i] = t[i] > now
        hist.append(tr[i] if f[i] else np.nan)
        if i % 4 == 3:
            h = np.array(hist[-w:]); h = h[np.isfinite(h)]
            if len(h) > 5: mn = min(mn + .008 * frame, h.min()); tgt = min(max(np.percentile(h, 97) - mn, lo), hi)
        D += np.clip(tgt - D, -.05 * frame, .5 * frame)
    return lost, delay


# ---- Mouth to ear around the network (ms), from the report's delay table
EARS = {'hfp': (65, 83), 'wired': (20, 20)}
def path(link, sec=300, seed=0, d=(1, 1), body=(0, 0), riders=3, talkers=1, busy=0.0, phy='2M', budget=0.0, cap=100, host_writes=None, ears='hfp', host_talks=False, buf=None):
    """Talker -> host -> listener. d, body, busy apply to each hop. Returns the numbers a rider would notice."""
    rng = np.random.default_rng(seed); dur = sec * 1000.; F = 40. if link == 'ble' else 20.; a = np.arange(0, dur, F) + rng.random() * F; n = len(a); drops = 0
    if link == 'ble':
        air = {'1M': 1.34, '2M': .75}[phy] * talkers                # ms per link and event at the host
        other = 1 - (1 - min(.9, 2 * air / CI)) ** max(0, riders - 2)
        mix = lambda own: 1 - (1 - other) * (1 - own)
        if host_talks: t = a.copy()
        else: _, t, k = ble_pair([], a, Radio(dur, rng, d[0], body[0], phy, mix(busy)), dur, rng, cap=cap); drops += k
        ok = np.isfinite(t); s = t[ok]
        if host_writes:                                       # one writer for the whole host; StreamLink packs all talkers into one write per link
            c = riders - 2 if talkers == 1 and not host_talks else riders - 1; T = 1000. / host_writes; free = 0.; g = np.empty(len(s))
            for i, x in enumerate(s): free = max(free, x) + T * c; g[i] = free
            keep = g - s <= cap; s2 = np.where(keep, g, np.inf)
            if not keep.all():                                # overloaded: stale audio is thrown away, the writer catches up
                free = 0.; s2 = np.full(len(s), np.inf)
                for i, x in enumerate(s):
                    if max(free, x) - x > cap: continue
                    free = max(free, x) + T * c; s2[i] = free
        else: s2 = s
        m = np.isfinite(s2); u = np.sort(s2[m]); r, _, k = ble_pair(u, [], Radio(dur, rng, d[1], body[1], phy, mix(busy)), dur, rng, batch_a=0, cap=cap); drops += k
        v = np.full(len(s), np.inf); v[m] = r; e = np.full(n, np.inf); e[ok] = v; J = buf or (40, 80, 110)
    else:
        t = a.copy() if host_talks else wifi(a, dur, rng, d[0], body[0], budget, busy); ok = np.isfinite(t); s = t[ok] + 2
        e = np.full(n, np.inf); e[ok] = wifi(s, dur, rng, d[1], body[1], budget, busy, max(1, riders - 1), talkers); J = buf or (20, 40, 100)
    lost, dl = jitter(a, e, F, *J); i, o = EARS[ears]; m2e = i + F + 6.5 + dl + 10 + o
    run = np.diff(np.flatnonzero(np.diff(np.r_[0, lost, 0]))) [::2] * F
    return dict(loss=100 * lost.mean(), p50=np.median(m2e), p95=np.percentile(m2e, 95), gaps=(run > 200).sum() / (sec / 60), drops=drops, trace=lost.astype(int), frame=int(F))
