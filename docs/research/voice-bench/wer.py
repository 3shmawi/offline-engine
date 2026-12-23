"""Word error rate with Whisper small: python wer.py res.json PART PARTS  (or res_opus.json). Appends JSON lines to <file>.w<PART>."""
import soundfile as sf, json, sys, re, unicodedata, jiwer
from faster_whisper import WhisperModel
from lib import speech
U=[('ar',*u) for u in speech('ar',12)]+[('en',*u) for u in speech('en',12)]
def nt(t,lang):
    t=unicodedata.normalize('NFKC',t).lower()
    if lang=='ar':
        t=re.sub('[\u064b-\u0652\u0640]','',t); t=re.sub('[إأآا]','ا',t); t=t.replace('ى','ي').replace('ة','ه')
    return ' '.join(re.sub(r"[^\w\s]",' ',t).split())
CLEAN={'clean','msbc','cvsd','msbc_opus16','msbc_opus24','msbc_drop10','msbc_drop20','msbc_drop30','gtcrn','rnnoise','dfn3','gtcrn_x2'}
WIND={'noisy','msbc','hpf300','msbc_gtcrn','msbc_dfn3','rnnoise','rnnoise_msbc_gtcrn','msbc_drop10'}
OPUS0={'c16','c24','c16_nolace'}; LOSS={'plc','deepplc','fec','fec_deepplc','dred','pair_plc','pair_deepplc'}
def scored(r,src):  # only the conditions the report uses; every condition has ESTOI
    if 'opus' in src: return r['cond'] in OPUS0 if r['snr']==0 else r['cond'] in LOSS and r['snr'] in (10,20)
    return r['cond'] in (CLEAN if str(r['snr'])=='inf' else WIND)
src,part,n=sys.argv[1],int(sys.argv[2]),int(sys.argv[3])
R=[r for r in json.load(open(src)) if scored(r,src)]
R.sort(key=lambda r:(r['i']%12)*2+(r['i']>=12)); R=R[part::n]
m=WhisperModel('small',device='cpu',compute_type='int8',download_root='models',cpu_threads=1)
for r in R:
    seg,_=m.transcribe(sf.read(r['file'],dtype='float32')[0],language=r['lang'],beam_size=1,temperature=0,condition_on_previous_text=False,without_timestamps=True)
    h=nt(' '.join(s.text for s in seg),r['lang']); ref=nt(U[r['i']][2],r['lang'])
    r['wer']=min(1.0,jiwer.wer(ref,h) if h else 1.0); r['hyp']=h
    print(json.dumps(r,ensure_ascii=False),file=open(f'{src}.w{part}','a'))
