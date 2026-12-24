import numpy as np, soundfile as sf, subprocess, tempfile, os, csv, glob
from scipy.signal import resample_poly, butter, sosfilt, correlate
import onnxruntime as ort
from numba import njit
B=os.environ.get('BENCH_HOME',os.path.dirname(os.path.abspath(__file__))); FS=16000  # BENCH_HOME: where setup.sh put data/, dl/ and models/
def rd(p):
    x,fs=sf.read(p,dtype='float64',always_2d=True); x=x[:,0]
    if fs!=FS:
        from math import gcd; g=gcd(fs,FS); x=resample_poly(x,FS//g,fs//g)
    return x
def active_rms(x):
    f=x[:len(x)//320*320].reshape(-1,320); e=np.sqrt((f**2).mean(1)); return np.sqrt((f[e>e.max()*0.05]**2).mean())
def aweight(x):
    f=np.fft.rfftfreq(len(x),1/FS)+1e-9; A=12194**2*f**4/((f**2+20.6**2)*np.sqrt((f**2+107.7**2)*(f**2+737.9**2))*(f**2+12194**2))*10**.1
    return np.fft.irfft(np.fft.rfft(x)*A,len(x))
def pcm(x): return (np.clip(x,-1,32767/32768)*32768).astype('<i2').tobytes()
def unpcm(b): return np.frombuffer(b,'<i2').astype(float)/32768
def run(cmd,inp): return subprocess.run(cmd,input=inp,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,check=True).stdout
def msbc(x):
    e=run(['ffmpeg','-f','s16le','-ar','16000','-ac','1','-i','-','-c:a','sbc','-msbc','1','-f','sbc','-'],pcm(x))
    return unpcm(run(['ffmpeg','-f','sbc','-i','-','-f','s16le','-ar','16000','-ac','1','-'],e))
@njit
def _cvsd(x):
    # Bluetooth CVSD parameters: J=K=4, step 10..1280, h=1-1/32, beta=1-1/1024, 64 kHz
    acc=0.0; step=10.0; hist=0; out=np.zeros(len(x))
    for i in range(len(x)):
        b=1 if x[i]<acc else 0
        hist=((hist<<1)|b)&15
        step=min(step+10,1280.0) if (hist==0 or hist==15) else max(step*(1-1/1024),10.0)
        v=acc+(-step if b else step)
        v=max(-32768.0,min(32767.0,v)); out[i]=v; acc=v*(1-1/32)
    return out
def cvsd(x):
    n=resample_poly(x,1,2); u=resample_poly(n,8,1)*32768
    d=resample_poly(_cvsd(u),1,8)/32768; return resample_poly(d,2,1)
def drop(x,p,rng,frame=120,plc=False):
    y=x.copy(); n=len(x)//frame
    for i in np.nonzero(rng.random(n)<p)[0]:
        y[i*frame:(i+1)*frame]= (0.7*y[(i-1)*frame:i*frame] if plc and i>0 else 0)
    return y
_h={}
def hpf(x,fc,order=4):
    s=_h.setdefault((fc,order),butter(order,fc,'highpass',fs=FS,output='sos')); return sosfilt(s,x)
def rnnoise(x):
    y=resample_poly(x,3,1)
    with tempfile.TemporaryDirectory() as d:
        open(d+'/i','wb').write(pcm(np.r_[y,np.zeros(960)])); run([B+'/dl/rnnoise/examples/rnnoise_demo',d+'/i',d+'/o'],b'')
        return resample_poly(unpcm(open(d+'/o','rb').read()),1,3)
_s=None
def gtcrn(x):
    global _s
    if _s is None:
        o=ort.SessionOptions(); o.intra_op_num_threads=1; o.inter_op_num_threads=1
        _s=ort.InferenceSession(B+'/dl/gtcrn/stream/onnx_models/gtcrn_simple.onnx',o,providers=['CPUExecutionProvider'])
    w=np.hanning(513)[:512]**.5; x=np.r_[np.zeros(256),x,np.zeros(512)]; out=np.zeros(len(x)+512)
    c=np.zeros([2,1,16,16,33],'f4'); t=np.zeros([2,3,1,1,16],'f4'); n=np.zeros([2,1,33,16],'f4')
    for i in range(0,len(x)-511,256):
        X=np.fft.rfft(x[i:i+512]*w); m=np.stack([X.real,X.imag],-1).astype('f4')[None,:,None,:]
        e,c,t,n=_s.run([],{'mix':m,'conv_cache':c,'tra_cache':t,'inter_cache':n})
        out[i:i+512]+=np.fft.irfft(e[0,:,0,0]+1j*e[0,:,0,1],512)*w
    return out[256:len(x)-256]
_r={}
def dpdf(x,model='dpdfnet2',limit=None):
    """DPDFNet (Apache-2.0). limit: the most it may turn anything down, in dB; None = as much as it wants."""
    import sys
    if B+'/dl/dpdfnet/package/src' not in sys.path: sys.path.insert(0,B+'/dl/dpdfnet/package/src')
    from dpdfnet.api import _enhance_with_runtime
    from dpdfnet.onnx_backend import build_runtime_model
    if model not in _r: _r[model]=build_runtime_model(f'{B}/dl/dpdfnet/{model}.onnx')
    return np.asarray(_enhance_with_runtime(x.astype('f4'),FS,runtime=_r[model],model_sample_rate=FS,attn_limit_db=limit),float)
def dfn(x,ll=False):
    y=resample_poly(x,3,1)
    with tempfile.TemporaryDirectory() as d:
        sf.write(d+'/a.wav',np.clip(y,-1,1),48000,subtype='PCM_16')
        m=[ '-m',B+'/dl/dfn/models/DeepFilterNet3_ll_onnx.tar.gz'] if ll else []
        subprocess.run([B+'/dl/dfn/target/release/deep-filter',*m,'-o',d+'/o',d+'/a.wav'],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        z,_=sf.read(d+'/o/a.wav'); return resample_poly(z,1,3)
def opus(x,br=24000,ms=20,loss=None,dec=0,extra=()):
    with tempfile.TemporaryDirectory() as d:
        open(d+'/i','wb').write(pcm(np.r_[x,np.zeros(3200)]))
        a=[B+'/dl/opus-1.6.1/opus_demo','voip','16000','1',str(br),'-cbr','-framesize',str(ms),'-dec_complexity',str(dec),*extra]
        if loss is not None: open(d+'/l','w').write('\n'.join(map(str,loss))); a+=['-lossfile',d+'/l']
        subprocess.run(a+[d+'/i',d+'/o'],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        return unpcm(open(d+'/o','rb').read())
def align(y,ref):
    n=min(len(y),len(ref)); a=y[:n]; b=ref[:n]
    c=correlate(a,b,mode='full',method='fft'); k=np.arange(-n+1,n); m=np.abs(k)<=1600; d=k[m][np.argmax(np.abs(c[m]))]
    y=y[d:] if d>0 else np.r_[np.zeros(-d),y]
    y=y[:len(ref)]; return np.r_[y,np.zeros(len(ref)-len(y))],int(d)
def winds():
    st={}
    for p in sorted(glob.glob(B+'/data/tum/mobilephone_wind_noise/strong_wind/*.wav')): st.setdefault(os.path.basename(p)[:3],[]).append(p)
    phone=[np.concatenate([rd(p) for p in v]) for v in st.values()]
    return dict(phone=phone,outdoor=[rd(B+'/data/aachen/outdoors/wind_strong.wav')])
def speech(lang,n):
    out=[]
    if lang=='ar':
        seen=set()
        for r in csv.reader(open(B+'/dl/ar_test.tsv',encoding='utf8'),delimiter='\t',quoting=csv.QUOTE_NONE):
            if r[0] in seen or not 5<int(r[5])/FS<11: continue
            seen.add(r[0]); out.append((B+'/data/test/'+r[1],r[3]))
    else:
        spk={}
        for t in sorted(glob.glob(B+'/data/en/LibriSpeech/dev-clean-2/*/*/*.trans.txt')):
            for l in open(t):
                k,s=l.strip().split(' ',1); p=os.path.dirname(t)+'/'+k+'.flac'; i=sf.info(p); 
                if 5<i.duration<11: spk.setdefault(k.split('-')[0],[]).append((p,s))
        for j in range(3):
            for v in spk.values():
                if len(v)>j: out.append(v[j])
    return out[:n]
