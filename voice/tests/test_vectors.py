"""The C packet code against spec/vectors/voice.json. Needs only a C compiler. Run: python3 -m pytest voice/tests"""
import ctypes as C
import json
import pathlib
import subprocess

import pytest

ROOT = pathlib.Path(__file__).resolve().parents[2]
DOC = json.loads((ROOT / "spec/vectors/voice.json").read_text())


class Frame(C.Structure):
    _fields_ = [("seq", C.c_uint16), ("len", C.c_int), ("data", C.POINTER(C.c_uint8))]


@pytest.fixture(scope="module")
def lib(tmp_path_factory):
    so = tmp_path_factory.mktemp("voice") / "packet.so"
    v = ROOT / "voice"
    subprocess.run(["cc", "-std=c11", "-shared", "-fPIC", f"-I{v}/include", f"-I{v}/src", "-o", so, v / "src/packet.c"], check=True)
    return C.CDLL(str(so))


def unpack(lib, h):
    b = bytes.fromhex(h)
    stream, out = C.c_uint8(), (Frame * 8)()
    n = lib.ov_unpack(b, len(b), C.byref(stream), out)
    return None if n == 0 else {"stream": stream.value, "frames": [{"seq": f.seq, "opus": bytes(f.data[:f.len]).hex()} for f in out[:n]]}


@pytest.mark.parametrize("m", DOC["valid"], ids=lambda m: m["name"])
def test_valid(lib, m):
    assert unpack(lib, m["hex"]) == {"stream": m["stream"], "frames": m["frames"]}


@pytest.mark.parametrize("m", DOC["malformed"] + DOC["ignored"], ids=lambda m: m["name"])
def test_refused(lib, m):
    assert unpack(lib, m["hex"]) is None
