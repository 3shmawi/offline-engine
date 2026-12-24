"""The engine's own voice code (voice/), compiled for this computer and driven by the simulator."""
import ctypes as C, functools, hashlib, os, pathlib, subprocess, tempfile, numpy as np

HERE = pathlib.Path(__file__).resolve().parent; VOICE = HERE.parents[1] / 'voice'
HOME = pathlib.Path(os.environ.get('BENCH_HOME', pathlib.Path(tempfile.gettempdir()) / 'voice-bench'))
OPUS = HOME / 'dl/opus-1.6.1'                  # built by setup.sh
class Settings(C.Structure):
    _fields_ = [('bitrate', C.c_int), ('pack', C.c_int), ('copies', C.c_int), ('lo', C.c_float), ('start', C.c_float), ('hi', C.c_float), ('percentile', C.c_float), ('wait', C.c_float), ('stale_ms', C.c_float)]
    def __init__(s, **k): super().__init__(**{**dict(bitrate=24000, pack=1, percentile=97, wait=0, stale_ms=150), **k})
class Stats(C.Structure): _fields_ = [(n, C.c_uint32) for n in ('played', 'lost', 'grown', 'shrunk', 'dropped')]

@functools.cache
def lib(audio=False):
    """Compiled once per version of the code. Without audio it needs only a C compiler."""
    src = [HERE / 'ovsim.c', VOICE / 'src/packet.c', VOICE / 'src/jitter.c'] + [VOICE / 'src/audio.c'] * audio; heads = [VOICE / 'src/internal.h', VOICE / 'include/offline_voice.h']
    so = HOME / f"engine-{'audio' if audio else 'link'}-{hashlib.sha256(b''.join(f.read_bytes() for f in src + heads)).hexdigest()[:16]}.so"
    if not so.exists():
        HOME.mkdir(parents=True, exist_ok=True); tmp = so.with_suffix(f'.{os.getpid()}')
        subprocess.run(['cc', '-std=c11', '-O2', '-fPIC', '-shared', f'-I{VOICE}/include', f'-I{VOICE}/src', *([f'-I{OPUS}/include'] if audio else ['-DOV_NO_AUDIO']), '-o', tmp, *src, *([OPUS / '.libs/libopus.a'] if audio else []), '-lm'], check=True); os.replace(tmp, so)
    l = C.CDLL(str(so)); l.ov_defaults.restype = Settings; return l
def defaults(link): return lib().ov_defaults({'wifi': 0, 'ble': 1, 'ble 2M': 2}[link])

def p(x, t): return x.ctypes.data_as(C.POINTER(t))
def replay(s, made, arrived):
    """One listener, frame decisions only -> (lost, delay in ms) per 20 ms frame, (times the delay grew, shrank)."""
    n = len(made); m = np.ascontiguousarray(made, float); a = np.ascontiguousarray(arrived, float); o = np.argsort(a, kind='stable').astype(np.int32); lost = np.ones(n * s.pack, np.uint8); delay = np.full(n * s.pack, np.nan); g = np.zeros(2, np.int32)
    lib().ovs_link(C.byref(s), p(m, C.c_double), p(a, C.c_double), p(o, C.c_int), n, p(lost, C.c_uint8), p(delay, C.c_double), p(g, C.c_int)); return lost.astype(bool), delay, tuple(g)
def talk(s, x, made, arrived, lead):
    """Sound in, sound out: Opus, packets, delay buffer, concealment. The output starts lead ms after the input."""
    pcm = np.ascontiguousarray((np.clip(x, -1, 32767 / 32768) * 32768).astype(np.int16)); m = np.ascontiguousarray(made, float); a = np.ascontiguousarray(arrived, float); o = np.argsort(a, kind='stable').astype(np.int32); y = np.zeros(len(pcm), np.int16); st = Stats()
    if lib(True).ovs_call(C.byref(s), p(pcm, C.c_int16), len(pcm), p(m, C.c_double), p(a, C.c_double), p(o, C.c_int), len(m), C.c_double(lead), p(y, C.c_int16), C.byref(st)): raise RuntimeError('ovs_call failed')
    return y / 32768, {k: getattr(st, k) for k, _ in Stats._fields_}
