"""Summarise the bench: python agg.py  (reads res.json, res_opus.json and the *.w? transcription files)"""
import json,glob,collections,numpy as np,sys
def load(src):
    R=[json.loads(l) for f in sorted(glob.glob(src+'.w?')) for l in open(f)]; return {(r['i'],r['cond'],str(r['snr'])):r for r in R}
def table(src,rows):
    D=load(src); E={(r['i'],r['cond'],str(r['snr'])):r for r in json.load(open(src))}
    keys=[k for k in rows]; full=[i for i in range(24) if all((i,c,s) in D for c,s in keys)]
    print(src,'complete utterances',len(full),'ar',sum(i<12 for i in full)); rng=np.random.default_rng(0)
    for c,s in keys:
        w=lambda ids: 100*np.mean([1-D[(i,c,s)]['wer'] for i in ids]) if ids else float('nan')
        a=np.array([1-D[(i,c,s)]['wer'] for i in full]); b=[100*a[rng.integers(0,len(a),len(a))].mean() for _ in range(2000)] if len(a) else [0]
        e=np.mean([E[(i,c,s)]['estoi'] for i in range(24)]); pl=[E[(i,c,s)].get('plcmos') for i in range(24)]
        print(f"{c:22s} {s:>4} ESTOI {e:.3f}  words {w(full):5.1f}% [{np.percentile(b,2.5):.0f}-{np.percentile(b,97.5):.0f}]  ar {w([i for i in full if i<12]):5.1f} en {w([i for i in full if i>=12]):5.1f}"+(f"  PLCMOS {np.mean(pl):.2f}" if pl[0] is not None else ''))
if __name__=='__main__':
    k0=[(c,'inf') for c in ('clean','msbc','cvsd','msbc_opus16','msbc_opus24','msbc_drop10','msbc_drop20','msbc_drop30','gtcrn','rnnoise','dfn3','gtcrn_x2')]
    k1=[(c,s) for s in ('0','-10','-20') for c in ('noisy','msbc','hpf300','msbc_gtcrn','msbc_dfn3','rnnoise','rnnoise_msbc_gtcrn','msbc_drop10')]
    table('res.json',k0+k1)
    import os
    if os.path.exists('res_opus.json'): table('res_opus.json',[(c,'0') for c in ('c16','c24','c16_nolace')]+[(c,s) for s in ('10','20') for c in ('plc','deepplc','fec','fec_deepplc','dred','pair_plc','pair_deepplc')])
