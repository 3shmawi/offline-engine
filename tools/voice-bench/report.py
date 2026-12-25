"""Turn links.csv and score.* into report.md, voice.csv and samples.html."""
import base64, collections, csv, glob, json, subprocess, numpy as np

def find(out, name): return sorted(glob.glob(f'{out}/**/{name}', recursive=True))      # the workflow leaves each part in its own folder
def load(out):
    L = [r for f in find(out, 'links.csv')[:1] for r in csv.DictReader(open(f))]
    S = [json.loads(l) for f in find(out, 'score.*') for l in open(f)]
    return L, S

def LTR(s): return f'\u2066{s}\u2069'      # keeps "210 ms" together inside Arabic text
def calls_ar(out, S):
    """Both ends of every call, in Arabic, for the owner: what each side hears, before and after tuning."""
    import ride
    if not (find(out, 'calls.json') and any(r['cond'].startswith('call/') for r in S)): return []
    N = {(r['version'], r['link'], r['phones'], r['call']): r['sides'] for r in json.load(open(find(out, 'calls.json')[0]))}; W = collections.defaultdict(list)
    for r in S:
        if r['cond'].startswith('call/'): W[r['cond']].append(r['words'])
    clean = np.mean(W['call/clean']); w = lambda v, l, p, c, n: 100 * np.mean(W[f'call/{v}/{l}/{p}/{c}/{n}']) / clean
    def side(v, l, p, c, n):
        x = N[v, l, p, c][n]; q = w(v, l, p, c, n); m = ride.CALLS[c][3]; bad = []
        if round(q) < ride.goal(m): bad.append('الكلام')
        if x['p95'] > ride.OK['p95']: bad.append('التأخير')
        if x['loss'] > ride.OK['loss'] or x['gaps'] > ride.OK['gaps']: bad.append('التقطيع')
        return q, x, bad
    name = {'a': 'Android', 'i': 'iPhone'}; o = ['<div dir="rtl">', '', '# مكالمات بين موبايلين: كل ناحية بتسمع إيه؟', '', '**دي محاكاة على الكمبيوتر، مش موبايلات حقيقية.** الاتنين بيتكلموا في نفس الوقت، والنتيجة متحسوبة عند كل ناحية لوحدها.', '',
         f"الكلام: نسبة الكلمات اللي اتفهمت مقارنة بنفس الجمل من غير هوا ولا مكالمة. المكالمة تنجح لو الكلام {ride.goal(10)}% أو أكتر لحد 30 متر ({ride.goal(50)}% على 50 متر)، والتأخير {ride.OK['p95']} ms أو أقل، والصوت الضايع {ride.OK['loss']}% أو أقل، ومفيش أكتر من سكتة طويلة في الدقيقة.", '']
    done = tot = 0
    for l, p in ride.KINDS:
        both = p == 'ai'; o += [f'## {ride.KINDS[l, p]}', '', '| الموقف | الناحية | الكلام | التأخير | الصوت الضايع | النتيجة |' + (' قبل التحسين |' if both else ''), '|---|---|---|---|---|---|' + ('---|' if both else '')]
        for c in ride.CALLS:
            for n in (0, 1):
                q, x, bad = side('after', l, p, c, n); tot += 1; done += not bad; who = name[p[n]] + ('' if p[0] != p[1] else f' {n + 1}')
                if l == 'wifi' and p == 'ai': who = 'الأول' if n == 0 else 'التاني'
                row = f"| {ride.CALLS[c][0]} | {who} | {q:.0f}% | {x['p95']:.0f} ms | {x['loss']:.1f}% | {'ناجح' if not bad else 'فاشل: ' + ' و'.join(bad)} |"
                if both: q0, x0, b0 = side('before', l, p, c, n); row += f" الكلام {LTR(f'{q0:.0f}%')}، التأخير {LTR(f'''{x0['p95']:.0f} ms''')}، الضايع {LTR(f'''{x0['loss']:.1f}%''')}: {'ناجح' if not b0 else 'فاشل'} |"
                o.append(row)
        o.append('')
    o[8:8] = [f'**النتيجة: {done} من {tot} ناجحين.**', '']
    if ('denoised', 'wifi', 'ai', 'bare') in N:
        o += ['## منقّي الهوا المجاني (DPDFNet)', '', f'بيتركب على الموبايل اللي بيتكلم، وبيزوّد التأخير حوالي {ride.DPDF_DELAY} ms.', '', '| الموقف | الكلام من غيره | الكلام بيه |', '|---|---|---|']
        for c in ('bare', 'cover30'): f = lambda v: np.mean([w(v, 'wifi', 'ai', c, n) for n in (0, 1)]); o.append(f"| {ride.CALLS[c][0]} | {f('after'):.0f}% | {f('denoised'):.0f}% |")
        o.append('')
    if find(out, 'groups.json'):
        G = json.load(open(find(out, 'groups.json')[0])); M = {'all Android': 'كله Android', 'all iPhone': 'كله iPhone', 'mixed, Android host': 'مختلط والـ host ‏Android', 'mixed, iPhone host': 'مختلط والـ host ‏iPhone'}
        o += ['## أكتر من موبايلين', '', 'كل الموبايلات في الجيب، والـ host في النص. الأرقام: الصوت الضايع، والتأخير.', '', 'خد بالك: سرعة الإرسال لما الـ host يبقى iPhone عمرها ما اتقاست، فأرقامه هنا أحسن حالة ممكنة.', '', '| الوصلة | المجموعة | بيتكلموا سوا | البعد عن الـ host | 3 موبايلات | 5 موبايلات | 8 موبايلات |', '|---|---|---|---|---|---|---|']
        D = {(g['link'], g['mix'], g['talkers'], g['metres'], g['phones']): g for g in G}
        for k in dict.fromkeys(k[:4] for k in D):
            f = lambda g: f"{'ناجح' if g['ok'] else 'فاشل'}: {LTR(f'''{g['loss']:.0f}%''')}، {LTR(f'''{g['p95']:.0f} ms''')}"
            o.append(f"| {'Wi-Fi' if k[0] == 'wifi' else 'Bluetooth'} | {M[k[1]]} | {k[2]} | {k[3]} م | " + ' | '.join(f(D[(*k, n)]) for n in (3, 5, 8)) + ' |')
        o.append('')
    return o + ['</div>', '']

def report(out):
    import ride
    L, S = load(out); ar = calls_ar(out, S); S = [r for r in S if not r['cond'].startswith('call/')]; o = ar + ['# Ride simulator report', '', '**Simulation, not device evidence.** It tells you which field tests are still needed and what they have to show. Everything below uses the settings of the original plan (`START` in `net.py`), without backup copies or waiting for late audio. The calls above use the tuned ones.', '']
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

def samples(out, sentences=(0, 12)):
    """A page to listen to: the same call before and after tuning, as one side hears it."""
    import ride
    C = {(r['i'], r['cond']): r['file'] for r in json.load(open(out + '/calls-voice.json'))}
    mp3 = lambda f: base64.b64encode(subprocess.run(['ffmpeg', '-v', 'error', '-i', f, '-af', 'loudnorm=I=-20:TP=-2', '-ar', '44100', '-b:a', '64k', '-f', 'mp3', '-'], stdout=subprocess.PIPE, check=True).stdout).decode()
    clip = lambda t, c, i: f'<div class="c"><b>{t}</b><audio controls preload="none" src="data:audio/mpeg;base64,{mp3(C[i, c])}"></audio></div>'
    sec = lambda h, cs: f'<section><h2>{h}</h2>' + ''.join(f'<h3>{"جملة عربي" if i < 12 else "جملة إنجليزي"}</h3>' + ''.join(clip(t, c, i) for t, c in cs) for i in sentences) + '</section>'
    rows = sec('الكلام الأصلي، من غير هوا ولا مكالمة', [('الأصل', 'call/clean')])
    for c, v in ride.CALLS.items():
        if c in ('stand', 'bare', 'cover30', 'cover50', 'busy', 'yours'): rows += sec(v[0], [(f'{n}، {w}', f'call/{x}/{l}/ai/{c}/1') for l, n in (('wifi', 'Wi-Fi'), ('ble', 'Bluetooth')) for x, w in (('before', 'قبل'), ('after', 'بعد'))] + ([('Wi-Fi، بعد + منقّي', f'call/denoised/wifi/ai/{c}/1')] if (0, f'call/denoised/wifi/ai/{c}/1') in C else []))
    open(out + '/samples.html', 'w').write('<!doctype html><html lang="ar" dir="rtl"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>اسمع المكالمة قبل التحسين وبعده</title><style>body{font:17px/1.6 system-ui,sans-serif;max-width:680px;margin:0 auto;padding:20px;color:#1b1f24;background:#fff}h1{font-size:26px;line-height:1.35}h2{font-size:19px;margin:0}h3{font-size:15px;font-weight:500;margin:12px 0 0;color:#59636e}section{border-top:1px solid #d5dbe1;padding:18px 0}.c{margin:8px 0;display:flex;align-items:center;gap:12px}b{width:118px;flex:none;font-weight:600;font-size:15px}audio{flex:1;min-width:0}small{color:#59636e}@media(prefers-color-scheme:dark){body{background:#14171a;color:#e8ebee}section{border-color:#343b42}small,h3{color:#9aa4ae}}</style>'
        '<h1>اسمع المكالمة قبل التحسين وبعده</h1><p>ده اللي بيوصل لودن الطرف التاني. محاكاة على الكمبيوتر، مش تسجيل من موبايلات حقيقية. الأحسن تسمع بسماعة.</p>' + rows +
        '<small dir="ltr">Speech: FLEURS (Google) and LibriSpeech, CC BY 4.0, mixed with wind and processed. Wind: RWTH Aachen wind noise database (MIT) and Zenodo 6687982 (CC BY 4.0).</small></html>')
