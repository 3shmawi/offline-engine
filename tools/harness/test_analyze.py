"""Tests for analyze.py and the reference packet codec. Run: python3 -m pytest tools/harness"""
import csv
import io
import json
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))
import analyze  # noqa: E402
from probe_packet import Packet, decode  # noqa: E402

HEADER = ("ts_iso,elapsed_s,platform,device,transport,role,app_state,peers,sent,echo_recv,rtt_p50_ms,"
          "rtt_p95_ms,rtt_max_ms,echo_loss_pct,fwd_recv,fwd_loss_pct,fwd_jitter_ms,rx_bytes,tx_bytes,"
          "rssi_dbm,battery_pct,headset_load").split(",")


def metrics_csv(seconds: int, loss: float = 1.0, p95: float = 80.0, battery_start: int = 90) -> str:
    out = io.StringIO()
    w = csv.DictWriter(out, HEADER)
    w.writeheader()
    for t in range(seconds):
        w.writerow({
            "ts_iso": "2026-11-28T10:00:00Z", "elapsed_s": t, "platform": "android", "device": "Pixel 8",
            "transport": "ble", "role": "member", "app_state": "locked", "peers": 1, "sent": 50,
            "echo_recv": 49, "rtt_p50_ms": 40, "rtt_p95_ms": p95, "rtt_max_ms": p95 + 20,
            "echo_loss_pct": loss, "fwd_recv": 50, "fwd_loss_pct": loss, "fwd_jitter_ms": 3,
            "rx_bytes": 3500, "tx_bytes": 3500, "rssi_dbm": -60,
            "battery_pct": battery_start - t // 360, "headset_load": 1,
        })
    return out.getvalue()


EVENTS = ("ts_iso,elapsed_s,event,detail\n"
          "x,0,start,\nx,1,peer_connected,a\nx,100,peer_disconnected,a\nx,104.5,peer_connected,a\n")


def write_session(dir_: Path, **kw) -> Path:
    dir_.mkdir(parents=True)
    (dir_ / "metrics.csv").write_text(metrics_csv(**kw))
    (dir_ / "events.csv").write_text(EVENTS)
    return dir_


def test_pass_for_good_30_minute_run(tmp_path):
    write_session(tmp_path / "s1", seconds=3601)  # battery steps 1 % every 6 min -> 10 %/h
    sm = analyze.summarise(analyze.load([str(tmp_path)])[0])
    assert sm["echo_loss_pct"] == 1.0
    assert sm["rtt_p95_ms"] == 80.0
    assert sm["disconnects"] == 1
    assert sm["reconnect_s_max"] == 4.5
    assert sm["battery_pct_per_h"] == 10.0
    assert analyze.verdict(sm, 30)[0] == "PASS"


def test_fail_on_loss_and_latency(tmp_path):
    write_session(tmp_path / "s1", seconds=1900, loss=8.0, p95=400.0)
    sm = analyze.summarise(analyze.load([str(tmp_path / "s1")])[0])
    v, reasons = analyze.verdict(sm, 30)
    assert v == "FAIL"
    assert any("loss" in r for r in reasons) and any("RTT" in r for r in reasons)


def test_short_run_is_incomplete(tmp_path):
    write_session(tmp_path / "s1", seconds=120)
    sm = analyze.summarise(analyze.load([str(tmp_path / "s1")])[0])
    assert analyze.verdict(sm, 10)[0] == "INCOMPLETE"


def test_reads_exported_zip(tmp_path):
    z = tmp_path / "logs.zip"
    with zipfile.ZipFile(z, "w") as f:
        f.writestr("20261128-100000-BLE-MEMBER-a/metrics.csv", metrics_csv(60))
        f.writestr("20261128-100000-BLE-MEMBER-a/events.csv", EVENTS)
        f.writestr("20261128-110000-BLE-HOST-a/metrics.csv", metrics_csv(60))
    sessions = analyze.load([str(z)])
    assert len(sessions) == 2
    table = analyze.to_markdown([analyze.summarise(s) for s in sessions], 10)
    assert table.count("| INCOMPLETE | Pixel 8 |") == 2


def test_reference_codec_matches_vectors():
    vectors = json.loads((Path(__file__).parents[2] / "spikes/test-vectors/packets.json").read_text())
    for v in vectors["valid"]:
        p = Packet(v["type"], v["origin"], v["seq"], v["sentMicros"], v["padLen"])
        assert p.encode().hex() == v["hex"]
        assert decode(bytes.fromhex(v["hex"])) == p
    for v in vectors["invalid"]:
        try:
            decode(bytes.fromhex(v["hex"]))
        except ValueError:
            continue
        raise AssertionError(f"accepted {v['name']}")
