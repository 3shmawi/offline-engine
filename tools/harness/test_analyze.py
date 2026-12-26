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
          "rssi_dbm,battery_pct,headset_load,stop").split(",")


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


def arrivals(delay_ms, seconds: int = 20, drop=lambda seq: False) -> list[dict]:
    """One packet every 20 ms; the receiver's clock is 5 s ahead of the sender's."""
    return [{"origin": "0000000a", "seq": str(q), "sent_us": str(q * 20_000),
             "arrival_us": str(round(q * 20_000 + (5_000 + delay_ms(q)) * 1000))}
            for q in range(seconds * 50) if not drop(q)]


def test_voice_lost_counts_only_what_copies_and_waiting_cannot_repair():
    # The window is 10 s = 500 frames, in the receiver's time.
    lost = lambda rows, copies: round(analyze.voice_lost_pct(rows, 8, 18, copies), 1)  # noqa: E731
    assert lost(arrivals(lambda q: 10), 0) == 0.0
    every_tenth = arrivals(lambda q: 10, drop=lambda q: q % 10 == 0)
    assert lost(every_tenth, 0) == 10.0
    assert lost(every_tenth, 3) == 0.0
    # Gaps of 8 packets every second: 3 copies repair the last 3 frames of each.
    gaps = arrivals(lambda q: 10, drop=lambda q: q % 50 < 8)
    assert lost(gaps, 0) == 16.0
    assert lost(gaps, 3) == 10.0
    # 140 ms late is still played, 160 ms late is not (nor are its copies in even later packets).
    assert lost(arrivals(lambda q: 10 + 140 * (q % 10 == 0)), 0) == 0.0
    assert lost(arrivals(lambda q: 10 + 160 * (q % 10 == 0)), 0) == 10.0


def test_voice_lost_when_nothing_was_sent_or_nothing_arrived():
    rows = arrivals(lambda q: 10)
    half = [r for r in rows if int(r["arrival_us"]) < 13_000_000]
    assert round(analyze.voice_lost_pct(half, 8, 18, 0), 0) == 50
    assert analyze.voice_lost_pct(rows, 100, 110, 0) == 100.0


def test_range_test_gets_one_row_per_stop(tmp_path):
    d = write_session(tmp_path / "s1", seconds=20)
    rows = list(csv.DictReader(io.StringIO((d / "metrics.csv").read_text())))
    for r in rows:
        t = int(r["elapsed_s"])
        r["stop"] = "10 m pocket" if 6 <= t < 11 else "50 m pocket" if 13 <= t < 18 else ""
        if t in (13, 14):  # the link was gone: nothing sent, nothing back
            r.update(peers=0, sent=0, echo_recv=0, rtt_p95_ms="", rssi_dbm=-90)
    out = io.StringIO()
    w = csv.DictWriter(out, HEADER)
    w.writeheader()
    w.writerows(rows)
    (d / "metrics.csv").write_text(out.getvalue())
    a = arrivals(lambda q: 10, drop=lambda q: 350 <= q < 450)  # silent from 12 s to 14 s
    (d / "arrivals.csv").write_text("origin,seq,sent_us,arrival_us\n" + "".join(",".join(r.values()) + "\n" for r in a))
    session = analyze.load([str(d)])[0]
    near, far = analyze.stops(session)
    assert (near["stop"], near["voice_lost_pct"], near["round_trip_lost_pct"]) == ("10 m pocket", 0.0, 2.0)
    assert (near["signal_dbm"], near["locked_pct"]) == (-60, 100)
    assert (far["stop"], far["voice_lost_pct"]) == ("50 m pocket", 40.0)
    assert far["round_trip_lost_pct"] == 41.2  # 2 of 5 s without a link, and 1 echo in 50 missing
    assert "| 50 m pocket | 40.0 |" in analyze.stops_markdown([session])
    with zipfile.ZipFile(tmp_path / "x.zip", "w") as z:
        for f in d.iterdir():
            z.write(f, f"s1/{f.name}")
    assert analyze.stops(analyze.load([str(tmp_path / "x.zip")])[0]) == [near, far]


def test_logs_without_stops_have_no_range_table(tmp_path):
    write_session(tmp_path / "s1", seconds=5)
    assert analyze.stops_markdown(analyze.load([str(tmp_path)])) == ""
