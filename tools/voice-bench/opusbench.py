from lib import *; import json,time; from multiprocessing import Pool; from pystoi import stoi
import speechmos.plcmos as P
U=[('ar',*u) for u in speech('ar',12)]+[('en',*u) for u in speech('en',12)]
OUT=B+'/outo'; os.makedirs(OUT,exist_ok=True)
def trace(n,p,burst,rng):  # Gilbert model: mean loss p, mean burst length (packets)
    r=1/burst; q=p*r/(1-p); s=0; o=[]
    for _ in range(n): s=(rng.random()<q) if s==0 else (rng.random()>=r); o.append(int(s))
    return o
def job(i):
    lang,p,txt=U[i]; s=rd(p); s=s/active_rms(s)*0.05; res=[]; N=len(s)//320+40
    def put(c,loss,y):
        y,_=align(y,s); f=f'{OUT}/{i:02d}_{c}_{loss}.wav'; sf.write(f,y/max(1,np.abs(y).max()/0.95),FS)
        res.append(dict(i=i,lang=lang,cond=c,snr=loss,file=f,estoi=stoi(s,y,FS,extended=True),plcmos=float(P.run(y.astype('f4'),FS)['plcmos'])))
    for br in (12,16,20,24,32): put(f'c{br}',0,opus(s,br*1000))
    for br in (12,16,24): put(f'c{br}_nolace',0,opus(s,br*1000,dec=7))
    for br in (16,24): put(f'c{br}_40ms',0,opus(s,br*1000,ms=40))
    for L in (5,10,20):
        rng=np.random.default_rng(1000*L+i); t=trace(N,L/100,1.5,rng)
        put('plc',L,opus(s,24000,loss=t)); put('deepplc',L,opus(s,24000,loss=t,dec=5))
        put('fec',L,opus(s,24000,loss=t,extra=('-inbandfec','-loss',str(L))))
        put('fec_deepplc',L,opus(s,24000,loss=t,dec=5,extra=('-inbandfec','-loss',str(L))))
        put('dred',L,opus(s,32000,loss=t,dec=5,extra=('-dred','20','-loss',str(L))))
        t2=[x for x in trace(N//2+1,L/100,1.5,rng) for _ in (0,1)]   # two 20 ms frames per packet
        put('pair_plc',L,opus(s,24000,loss=t2)); put('pair_deepplc',L,opus(s,24000,loss=t2,dec=5))
        put('pair_silence',L,drop(s,L/100,rng,frame=640))
    return res
if __name__=='__main__':
    t=time.time()
    with Pool(3) as p: R=[r for a in p.imap_unordered(job,range(len(U))) for r in a]
    json.dump(R,open('res_opus.json','w')); print(len(R),round(time.time()-t))
