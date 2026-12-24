"""Turn links.csv and score.* into report.md, voice.csv and samples.html."""
import base64, collections, csv, glob, json, subprocess, numpy as np

def load(out):
    L = list(csv.DictReader(open(out + '/links.csv'))) if glob.glob(out + '/links.csv') else []
    S = [json.loads(l) for f in sorted(glob.glob(out + '/score.*')) for l in open(f)]
    return L, S

def report(out):
    import ride
    L, S = load(out); o = ['# Ride simulator report', '', '**Simulation, not device evidence.** It tells you which field tests are still needed and what they have to show.', '']
    pick = lambda n, **k: [r for r in L if r['name'] == n and all(r.get(a) == str(b) for a, b in k.items())]
    spk = lambda q: 'keeps growing' if float(q['rtt_p95']) > 2000 else f"{float(q['rtt_p50']):.0f} / {float(q['rtt_p95']):.0f} ms"
    ok = lambda r: 'pass' if r['pass'] == 'True' else 'FAIL'
    if L:
        o += [f"A link passes when delay p95 <= {ride.OK['p95']} ms, lost audio <= {ride.OK['loss']} %, and silences over 200 ms <= {ride.OK['gaps']} per minute.", '']
        o += ['## Test 3: how much radio time may the headset take?', '', '| Exchanges lost to the headset, on each phone | Bluetooth: lost audio / silences per min / p95 | Spike app would show (round trip p50 / p95) | Wi-Fi: lost audio / silences per min / p95 |', '|---|---|---|---|']
        for b in dict.fromkeys(r['busy'] for r in L if r['name'] == 'headset'):
            x, y = [f"{float(r['loss']):.0f} % / {float(r['gaps']):.1f} / {float(r['p95']):.0f} ms, {ok(r)}" for r in (pick('headset', link=l, busy=b)[0] for l in ('ble', 'wifi'))]; q = pick('headset', link='ble', busy=b)[0]; o.append(f"| {float(b):.0%} | {x} | {spk(q)} | {y} |")
        o += ['', '## Test 4: longest distance that passes, each phone to the host', '', '| Lost to bodies (dB) | Bluetooth 1M | Bluetooth 2M | Wi-Fi 5 GHz | Wi-Fi 2.4 GHz (low / expected / high guess) |', '|---|---|---|---|---|']
        name = {'0': '0, phone in the open', '7': '7, light', '15': '15, pocket', '20': '20, body fully in the way', '30': '30, two bodies'}
        for b in name:
            g = lambda **k: (lambda v: v + ('+' if v == str(ride.DIST[-1]) else '') + ' m')(pick('reach', body=b, **k)[0]['reach']); w = ride.WIFI_BUDGET
            o.append(f"| {name[b]} | {g(phy='1M')} | {g(phy='2M')} | {g(budget=ride.WIFI['5 GHz'])} | {g(budget=w - 5)} / {g(budget=w)} / {g(budget=w + 5)} |")
        o += ['', '## Group size: largest group that passes', '', '| Talking at once | Bluetooth, host limited to 68 writes/s | Bluetooth, no write limit | Wi-Fi |', '|---|---|---|---|']
        def most(**k):
            n = 0
            for r in pick('riders', **k):
                if r['pass'] != 'True': break
                n = int(r['riders'])
            return f'{n} riders' if n else 'none'
        for t in (1, 2, 3): o.append(f"| {t} | {most(link='ble', talkers=t, host_writes=68)} | {most(link='ble', talkers=t, host_writes=None)} | {most(link='wifi', talkers=t)} |")
        o += ['', '## Test 5: mouth to ear, 3 riders, phones close together', '', '| Link | Headset | Through the host, p50 / p95 | Host is talking, p50 / p95 |', '|---|---|---|---|']
        for l in ('ble', 'wifi'):
            for e in ('hfp', 'wired'): c = [pick('delay', link=l, ears=e, host_talks=h)[0] for h in (False, True)]; o.append(f"| {l} | {e} | " + ' | '.join(f"{float(r['p50']):.0f} / {float(r['p95']):.0f} ms" for r in c) + ' |')
        o.append('')
    if S:
        D = {(r['cond'], r['i']): r for r in S}; full = [i for i in range(24) if all((c, i) in D for c in ride.V)]; w = lambda c: 100 * np.mean([D[c, i]['words'] for i in full])
        from scipy.stats import wilcoxon
        def p(a, b): x = np.array([D[a, i]['words'] - D[b, i]['words'] for i in full]); return wilcoxon(x).pvalue if x.any() else 1.0
        o += [f'## Words understood (Whisper, {len(full)} of 24 sentences, half Arabic, half English)', '', 'Voice over Wi-Fi to an mSBC headset unless the row says otherwise.', '', '### Test 2: speed and microphone cover', '', '| Speed | Bare headset mic | Cover (18 dB less wind) | Fur (27 dB less wind) |', '|---|---|---|---|', f"| still | {w('still'):.0f} % | | |"]
        for k in (15, 20, 25, 30): o.append(f'| {k} km/h | ' + ' | '.join(f"{w(f'{k} km/h, {s}'):.0f} % ({ride.snr(k, s):+.0f} dB)" for s in ride.SHIELD) + ' |')
        o += ['', 'In brackets: voice minus wind, dB(A).', '', '### Test 1: what each cause does on its own', '', '| Situation | Words |', '|---|---|'] + [f'| {c} | {w(c):.0f} % |' for c in ('still', 'still, BLE', 'still, headset drops 10%', 'still, headset drops 20%', '20 km/h, bare', '20 km/h, bare, headset drops 10%', '20 km/h, bare, headset drops 20%', '20 km/h, cover, headset drops 20%', '20 km/h, cover', '20 km/h, cover, BLE')]
        o += ['', '### Test 7: does a denoiser help?', '', '| Situation | Without | With GTCRN | p |', '|---|---|---|---|'] + [f"| {c} | {w(c):.0f} % | {w(c + ', GTCRN'):.0f} % | {p(c + ', GTCRN', c):.2g} |" for c in ('20 km/h, bare', '20 km/h, cover', '30 km/h, cover')]
        with open(out + '/voice.csv', 'w', newline='') as f:
            c = csv.writer(f, lineterminator='\n'); c.writerow(['sentence', 'lang', 'cond', 'voice_minus_wind_dba', 'word_accuracy']); c.writerows([r['i'], r['lang'], r['cond'], '' if r['snr'] is None else r['snr'], r['words']] for r in sorted(S, key=lambda r: (r['i'], r['cond'])))
    open(out + '/report.md', 'w').write('\n'.join(o) + '\n'); print('\n'.join(o))

SAMPLES = (('A', 'Clean: no wind, no problems', 'still'), ('B', 'Wind on an uncovered headset mic at 20 km/h', '20 km/h, bare'), ('C', 'No wind, but the headset link drops 20% of its packets (busy radio)', 'still, headset drops 20%'),
           ('D', 'Wind and a busy radio together', '20 km/h, bare, headset drops 20%'), ('E', 'Wind with a noise remover on top', '20 km/h, bare, GTCRN'), ('F', 'Same 20 km/h wind, with a cover on the mic', '20 km/h, cover'))
def samples(out, sentences=(0, 12)):
    C = {(r['i'], r['cond']): r['file'] for r in json.load(open(out + '/voice.json'))}
    mp3 = lambda f: base64.b64encode(subprocess.run(['ffmpeg', '-v', 'error', '-i', f, '-af', 'loudnorm=I=-20:TP=-2', '-ar', '44100', '-b:a', '64k', '-f', 'mp3', '-'], stdout=subprocess.PIPE, check=True).stdout).decode()
    rows = ''.join(f'<section><h2>{k}. {t}</h2>' + ''.join(f'<p><b>{"Arabic" if i < 12 else "English"}</b><audio controls preload="none" src="data:audio/mpeg;base64,{mp3(C[i, c])}"></audio></p>' for i in sentences) + '</section>' for k, t, c in SAMPLES)
    open(out + '/samples.html', 'w').write('<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Which one sounds like your ride?</title><style>body{font:17px/1.5 system-ui,sans-serif;max-width:640px;margin:0 auto;padding:20px;color:#1b1f24;background:#fff}h1{font-size:26px;line-height:1.25}h2{font-size:18px;margin:0 0 8px}section{border-top:1px solid #d5dbe1;padding:16px 0}p{margin:8px 0;display:flex;align-items:center;gap:12px}b{min-width:62px;font-weight:600}audio{flex:1;min-width:0}small{color:#59636e}@media(prefers-color-scheme:dark){body{background:#14171a;color:#e8ebee}section{border-color:#343b42}small{color:#9aa4ae}}</style>'
        '<h1>Which one sounds like your ride with Murmur?</h1><p style="display:block">Use headphones and compare B, C, D and E with what you remember. These are simulated, not recordings of Murmur or of your headsets.</p>' + rows +
        '<small>Speech: FLEURS (Google) and LibriSpeech, CC BY 4.0, mixed with wind and processed. Wind: RWTH Aachen wind noise database (MIT) and Zenodo 6687982 (CC BY 4.0).</small></html>')
