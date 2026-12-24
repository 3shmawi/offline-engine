import sys; from lib import *; from multiprocessing import Pool; import json
from pystoi import stoi
W=winds(); WP=np.concatenate(W['phone']); WO=W['outdoor'][0]
U=[('ar',*u) for u in speech('ar',12)]+[('en',*u) for u in speech('en',12)]
OUT=B+'/out'; os.makedirs(OUT,exist_ok=True)
def norm(x): return x*(0.9/max(0.9,np.abs(x).max()))
def job(i):
    lang,p,txt=U[i]; rng=np.random.default_rng(100+i); s=rd(p); s=s/active_rms(s)*0.05; res=[]
    src=WP if i%2 else WO; w=src[(o:=rng.integers(0,len(src)-len(s))):o+len(s)]; w=w-w.mean(); w=w/np.sqrt((w**2).mean())*0.05
    def put(c,snr,y):
        y,d=align(y,s); f=f'{OUT}/{i:02d}_{c}_{snr}.wav'; sf.write(f,y/max(1,np.abs(y).max()/0.95),FS)
        r=dict(i=i,lang=lang,wind='phone' if i%2 else 'outdoor',cond=c,snr=snr,file=f,estoi=stoi(s,y,FS,extended=True))
        res.append(r)
    put('clean','inf',s); m=msbc(s); put('msbc','inf',m); put('cvsd','inf',cvsd(s))
    for q in (5,10,20,30): put(f'msbc_drop{q}','inf',drop(m,q/100,rng))
    put('msbc_drop10plc','inf',drop(m,.1,rng,plc=True))
    for br in (12,16,24): put(f'msbc_opus{br}','inf',opus(m,br*1000))
    put('gtcrn','inf',gtcrn(m)); put('rnnoise','inf',rnnoise(m)); put('dfn3','inf',dfn(m)); put('gtcrn_x2','inf',gtcrn(gtcrn(m)))
    for snr in (0,-10,-20):
        x=norm(s+w*10**(-snr/20)); put('noisy',snr,x)
        put('hpf150',snr,hpf(x,150)); put('hpf300',snr,hpf(x,300))
        put('gtcrn',snr,gtcrn(x)); put('rnnoise',snr,rnnoise(x)); put('dfn3',snr,dfn(x)); put('hpf150_gtcrn',snr,gtcrn(hpf(x,150)))
        m=msbc(x); put('msbc',snr,m); put('msbc_gtcrn',snr,gtcrn(m)); put('msbc_dfn3',snr,dfn(m)); put('msbc_hpf150_gtcrn',snr,gtcrn(hpf(m,150)))
        put('cvsd',snr,(c:=cvsd(x))); put('cvsd_gtcrn',snr,gtcrn(c))
        put('rnnoise_msbc_gtcrn',snr,gtcrn(msbc(rnnoise(x))))
        k=np.clip(s+w*10**(-snr/20),-.15,.15); put('clip',snr,k); put('clip_gtcrn',snr,gtcrn(k))
        put('msbc_drop10',snr,drop(m,.1,rng))
    return res
if __name__=='__main__':
    ids=range(len(U)) if len(sys.argv)<2 else [int(sys.argv[1])]
    with Pool(4) as p: R=[r for a in p.imap_unordered(job,ids) for r in a]
    json.dump(R,open('res.json','w')); print(len(R))
