"""Tests for the v2 reference and its vectors. Run: python3 -m pytest spec/reference"""
import json
import pathlib
import sys

import pytest

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import oe2  # noqa: E402

VEC = pathlib.Path(__file__).resolve().parents[1] / "vectors"
K = json.loads((VEC / "keys.json").read_text())
keys = oe2.Keys(bytes.fromhex(K["roomId"]), bytes.fromhex(K["roomKey"]))


def test_key_vectors():
    assert f"{keys.room_tag:08x}" == K["roomTag"]
    assert keys.join_key.hex() == K["joinKey"]
    for s in K["senderKeys"]:
        assert keys.sender_key(s["member"], s["epoch"]).hex() == s["key"]
    assert len({s["key"] for s in K["senderKeys"]}) == len(K["senderKeys"])


def test_frame_vectors_round_trip():
    doc = json.loads((VEC / "frames.json").read_text())
    for v in doc["valid"]:
        f = oe2.open_frame(keys, bytes.fromhex(v["frame"]), use_join_key=v["useJoinKey"])
        assert f.payload.hex() == v["payload"], v["name"]
        assert (f.sender, f.channel, f.seq, f.flags) == (v["sender"], v["channel"], v["seq"], v["flags"])
        assert len(bytes.fromhex(v["frame"])) == len(f.payload) + doc["overhead"]


@pytest.mark.parametrize("v", json.loads((VEC / "frames.json").read_text())["invalid"], ids=lambda v: v["name"])
def test_invalid_frames_are_dropped(v):
    with pytest.raises(oe2.DropError):
        oe2.open_frame(keys, bytes.fromhex(v["frame"]), use_join_key=v["useJoinKey"])


def test_replay_window_vector():
    w = oe2.ReplayWindow()
    for step in json.loads((VEC / "replay_window.json").read_text())["steps"]:
        assert w.check_and_update(step["seq"]) == step["result"], step


def test_nonce_layout():
    for n in K["nonces"]:
        assert oe2.nonce(n["epoch"], n["sender"], n["seq"]).hex() == n["nonce"]
        assert len(bytes.fromhex(n["nonce"])) == 12


def test_ack_limit():
    with pytest.raises(ValueError):
        oe2.ack([(1, i) for i in range(33)])


def test_rel_skip_limits():
    for ranges in ([(1, 1)] * 101, [(1, 0)], [(1, 16385)]):
        with pytest.raises(ValueError):
            oe2.rel_skip(2, ranges)


def test_a_host_offer_needs_a_member_id():
    with pytest.raises(ValueError):
        oe2.join_req(bytes(16), "x", 1, host_members=2)


CONTROL = json.loads((VEC / "control.json").read_text())


@pytest.mark.parametrize("m", CONTROL["messages"], ids=lambda m: m["name"])
def test_control_vectors_decode(m):
    assert oe2.decode_control(bytes.fromhex(m["hex"])) == {"type": m["type"], "fields": m["fields"]}


@pytest.mark.parametrize("m", CONTROL["malformed"], ids=lambda m: m["name"])
def test_malformed_control_raises(m):
    with pytest.raises(oe2.Malformed):
        oe2.decode_control(bytes.fromhex(m["hex"]))


VOICE = json.loads((VEC / "voice.json").read_text())


@pytest.mark.parametrize("m", VOICE["valid"], ids=lambda m: m["name"])
def test_voice_vectors(m):
    b = bytes.fromhex(m["hex"])
    assert oe2.decode_voice(b) == {"stream": m["stream"], "frames": m["frames"]} and len(b) <= oe2.VOICE_MAX_BYTES
    assert oe2.voice(m["stream"], m["frames"][0]["seq"], [bytes.fromhex(f["opus"]) for f in m["frames"]]) == b


def test_bad_voice_payloads():
    for m in VOICE["malformed"]:
        with pytest.raises(oe2.Malformed):
            oe2.decode_voice(bytes.fromhex(m["hex"]))
    for m in VOICE["ignored"]:
        assert oe2.decode_voice(bytes.fromhex(m["hex"])) is None


def test_unknown_control_type_is_ignored():
    assert oe2.decode_control(bytes.fromhex(CONTROL["unknownType"]["hex"])) is None
