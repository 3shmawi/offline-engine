"""Merge results into CSV: python export.py OUTDIR"""
import json,csv,sys
from agg import load
for src,out,cols in (('res.json','results-wind.csv',['sentence','lang','wind','cond','snr_db','estoi','word_accuracy']),('res_opus.json','results-opus.csv',['sentence','lang','cond','loss_pct','estoi','plcmos','word_accuracy'])):
    W=load(src); R=json.load(open(src)); R.sort(key=lambda r:(r['i'],r['cond'],str(r['snr'])))
    with open(f'{sys.argv[1]}/{out}','w',newline='') as f:
        w=csv.writer(f,lineterminator='\n'); w.writerow(cols)
        for r in R:
            k=(r['i'],r['cond'],str(r['snr'])); a=f"{1-W[k]['wer']:.3f}" if k in W else ''
            w.writerow([r['i'],r['lang'],r['wind'],r['cond'],r['snr'],f"{r['estoi']:.4f}",a] if 'plcmos' not in r else [r['i'],r['lang'],r['cond'],r['snr'],f"{r['estoi']:.4f}",f"{r['plcmos']:.3f}",a])
