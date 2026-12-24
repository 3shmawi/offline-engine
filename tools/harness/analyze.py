#!/usr/bin/env python3
"""Summarise Stage 1 spike logs against the targets in docs/assessment.md.

Usage:
  python3 tools/harness/analyze.py LOGS... [--distance 30] [--markdown out.md]

LOGS can be session folders (containing metrics.csv + events.csv), parent folders, or the
.zip files exported by the spike apps' "Share logs" button.

Range tests (sessions with a `stop` column) also get one row per stop of the walk.
"""
from __future__ import annotations

import argparse
import csv
import io
import statistics
import sys
import zipfile
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

# Proposed targets (docs/assessment.md -> POC Acceptance Criteria, test T5).
LOSS_TARGET_PCT = {10: 2.0, 30: 5.0, 50: 5.0}
RTT_P95_TARGET_MS = 300.0  # p95 one-way <= 150 ms, measured as RTT
MIN_DURATION_S = 30 * 60

# Range test: which 20 ms voice frames would have been playable? The two numbers follow the
# voice library's defaults (ov_defaults in voice/src/packet.c).
VOICE_COPIES = {"wifi": 3, "ble": 0}  # older frames repeated in every packet
VOICE_WAIT_MS = 140.0  # a frame this much later than the fastest packet is too late
FRAME_MS = 20.0


@dataclass
class Session:
    name: str
    metrics: list[dict]
    events: list[dict]
    arrivals: list[dict] = field(default_factory=list)
    summary: dict = field(default_factory=dict)


def _read_csv(text: str) -> list[dict]:
    return list(csv.DictReader(io.StringIO(text)))


def load(paths: list[str]) -> list[Session]:
    sessions: list[Session] = []
    for raw in paths:
        p = Path(raw)
        if p.suffix == ".zip":
            with zipfile.ZipFile(p) as z:
                dirs = sorted({n.rsplit("/", 1)[0] for n in z.namelist() if n.endswith("metrics.csv")})
                for d in dirs:
                    prefix = f"{d}/" if d != "metrics.csv" else ""
                    m = z.read(f"{prefix}metrics.csv").decode()
                    names = set(z.namelist())
                    e = z.read(f"{prefix}events.csv").decode() if f"{prefix}events.csv" in names else ""
                    a = z.read(f"{prefix}arrivals.csv").decode() if f"{prefix}arrivals.csv" in names else ""
                    sessions.append(Session(f"{p.name}:{d}", _read_csv(m), _read_csv(e), _read_csv(a)))
        elif (p / "metrics.csv").exists():
            ev, ar = p / "events.csv", p / "arrivals.csv"
            sessions.append(Session(p.name, _read_csv((p / "metrics.csv").read_text()),
                                    _read_csv(ev.read_text()) if ev.exists() else [],
                                    _read_csv(ar.read_text()) if ar.exists() else []))
        elif p.is_dir():
            sessions += load([str(c) for c in sorted(p.iterdir()) if c.is_dir() or c.suffix == ".zip"])
    return sessions


def _f(row: dict, key: str) -> float | None:
    v = row.get(key, "")
    try:
        return float(v) if v not in ("", None) else None
    except ValueError:
        return None


def _weighted(rows: list[dict], value: str, weight: str) -> float | None:
    pairs = [(_f(r, value), _f(r, weight) or 0) for r in rows]
    pairs = [(v, w) for v, w in pairs if v is not None and w > 0]
    total = sum(w for _, w in pairs)
    return sum(v * w for v, w in pairs) / total if total else None


def _ts(s: str) -> datetime | None:
    try:
        return datetime.fromisoformat(s.replace("Z", "+00:00"))
    except ValueError:
        return None


def reconnect_times(events: list[dict]) -> list[float]:
    """Seconds from each peer_disconnected to the next peer_connected."""
    out, down_at = [], None
    for e in events:
        t = _f(e, "elapsed_s")
        if t is None:
            continue
        if e.get("event") == "peer_disconnected" and down_at is None:
            down_at = t
        elif e.get("event") == "peer_connected" and down_at is not None:
            out.append(t - down_at)
            down_at = None
    return out


def summarise(s: Session) -> dict:
    rows = s.metrics
    if not rows:
        return {"session": s.name, "rows": 0}
    first, last = rows[0], rows[-1]
    duration = (_f(last, "elapsed_s") or 0) - (_f(first, "elapsed_s") or 0)
    connected = [r for r in rows if (_f(r, "peers") or 0) > 0]
    p95s = sorted(v for r in connected if (v := _f(r, "rtt_p95_ms")) is not None)
    p50s = [v for r in connected if (v := _f(r, "rtt_p50_ms")) is not None]
    maxes = [v for r in connected if (v := _f(r, "rtt_max_ms")) is not None]
    batt = [(_f(r, "elapsed_s"), _f(r, "battery_pct")) for r in rows]
    batt = [(t, b) for t, b in batt if t is not None and b is not None]
    drain = None
    if len(batt) >= 2 and batt[-1][0] - batt[0][0] >= 600:
        drain = (batt[0][1] - batt[-1][1]) / ((batt[-1][0] - batt[0][0]) / 3600)
    states: dict[str, int] = {}
    for r in rows:
        states[r.get("app_state", "?")] = states.get(r.get("app_state", "?"), 0) + 1
    rec = reconnect_times(s.events)
    return {
        "session": s.name,
        "platform": first.get("platform"),
        "device": first.get("device"),
        "transport": first.get("transport"),
        "role": first.get("role"),
        "rows": len(rows),
        "duration_s": round(duration),
        "connected_pct": round(100 * len(connected) / len(rows), 1),
        "states": states,
        "peers_max": max(int(_f(r, "peers") or 0) for r in rows),
        "sent_per_s": round(statistics.mean(_f(r, "sent") or 0 for r in connected), 1) if connected else 0,
        "echo_loss_pct": _round(_weighted(connected, "echo_loss_pct", "sent")),
        "fwd_loss_pct": _round(_weighted(connected, "fwd_loss_pct", "fwd_recv")),
        "fwd_jitter_ms": _round(_weighted(connected, "fwd_jitter_ms", "fwd_recv")),
        "rtt_p50_ms": _round(statistics.median(p50s)) if p50s else None,
        "rtt_p95_ms": _round(p95s[int(0.95 * (len(p95s) - 1))]) if p95s else None,
        "rtt_max_ms": _round(max(maxes)) if maxes else None,
        "disconnects": sum(1 for e in s.events if e.get("event") == "peer_disconnected"),
        "reconnect_s_max": _round(max(rec)) if rec else None,
        "errors": sum(1 for e in s.events if e.get("event") == "error"),
        "battery_pct_per_h": _round(drain),
    }


def _round(v: float | None) -> float | None:
    return None if v is None else round(v, 2)


def verdict(sm: dict, distance: int | None) -> tuple[str, list[str]]:
    """PASS / FAIL / INCOMPLETE for test T5 on one session, with reasons."""
    reasons = []
    if sm.get("rows", 0) == 0:
        return "INCOMPLETE", ["no metrics"]
    if sm["duration_s"] < MIN_DURATION_S:
        reasons.append(f"duration {sm['duration_s']} s < {MIN_DURATION_S} s")
    target = LOSS_TARGET_PCT.get(distance or 0)
    losses = [v for v in (sm["echo_loss_pct"], sm["fwd_loss_pct"]) if v is not None]
    failed = False
    if target is not None and losses and max(losses) > target:
        reasons.append(f"loss {max(losses)} % > {target} % at {distance} m")
        failed = True
    if sm["rtt_p95_ms"] is not None and sm["rtt_p95_ms"] > RTT_P95_TARGET_MS:
        reasons.append(f"RTT p95 {sm['rtt_p95_ms']} ms > {RTT_P95_TARGET_MS} ms")
        failed = True
    if sm["connected_pct"] < 99:
        reasons.append(f"connected only {sm['connected_pct']} % of the time")
        failed = True
    if failed:
        return "FAIL", reasons
    if reasons or target is None:
        if target is None:
            reasons.append("no --distance given: loss not judged")
        return "INCOMPLETE", reasons
    return "PASS", reasons


def voice_lost_pct(arrivals: list[dict], start_s: float, end_s: float, copies: int) -> float | None:
    """Share of the other phone's 20 ms voice frames that could not be played on time.

    The apps' RangeTest shows the same number on the screen. A probe packet stands for a voice packet with one new frame and `copies` older ones. The
    fastest packet of the window sets the delay; a frame is played when it, or a copy of it,
    arrives at most VOICE_WAIT_MS after that. Frames never sent (no connection) count as lost.
    """
    rows = [((r["origin"], int(r["seq"])), int(r["sent_us"]) / 1000, int(r["arrival_us"]) / 1000) for r in arrivals]
    near = [(key, s, a) for key, s, a in rows if start_s * 1000 <= a < end_s * 1000 + VOICE_WAIT_MS]
    if not near:
        return 100.0
    fastest = min(a - s for _, s, a in near)
    played = set()
    for (origin, seq), sent, arrival in near:
        for back in range(copies + 1):
            due = sent - back * FRAME_MS + fastest
            if start_s * 1000 <= due < end_s * 1000 and arrival - due <= VOICE_WAIT_MS:
                played.add((origin, seq - back))
    return max(0.0, 100 * (1 - len(played) / ((end_s - start_s) * 1000 / FRAME_MS)))


def stops(s: Session) -> list[dict]:
    """One summary per stop of a range test, in walking order."""
    out: dict[str, list[dict]] = {}
    for r in s.metrics:
        if r.get("stop"):
            out.setdefault(r["stop"], []).append(r)
    result = []
    for label, rows in out.items():
        start, end = (_f(rows[0], "elapsed_s") or 0) - 1, _f(rows[-1], "elapsed_s") or 0
        connected = [r for r in rows if (_f(r, "peers") or 0) > 0]
        per_s = statistics.median(_f(r, "sent") or 0 for r in connected) if connected else 0
        # Nothing is sent without a connection, so those seconds are filled in as lost.
        expected = sum(_f(r, "sent") or 0 for r in connected) + per_s * (len(rows) - len(connected))
        back = sum(_f(r, "echo_recv") or 0 for r in rows)
        p95s = sorted(v for r in connected if (v := _f(r, "rtt_p95_ms")) is not None)
        signal = [v for r in connected if (v := _f(r, "rssi_dbm")) is not None]
        copies = VOICE_COPIES.get(rows[0].get("transport", ""), 0)
        voice = voice_lost_pct(s.arrivals, start, end, copies) if s.arrivals else None
        result.append({
            "device": rows[0].get("device"), "transport": rows[0].get("transport"), "stop": label,
            "voice_lost_pct": _round(voice),
            "round_trip_lost_pct": _round(max(0.0, 100 * (1 - back / expected))) if expected else 100.0,
            "rtt_p95_ms": _round(p95s[int(0.95 * (len(p95s) - 1))]) if p95s else None,
            "signal_dbm": _round(statistics.median(signal)) if signal else None,
            "locked_pct": _round(100 * sum(r.get("app_state") == "locked" for r in rows) / len(rows)),
        })
    return result


STOP_COLUMNS = ["device", "transport", "stop", "voice_lost_pct", "round_trip_lost_pct", "rtt_p95_ms",
                "signal_dbm", "locked_pct"]


def stops_markdown(sessions: list[Session]) -> str:
    rows = [r for s in sessions for r in stops(s)]
    if not rows:
        return ""
    lines = ["", "## Range test", "", "| " + " | ".join(STOP_COLUMNS) + " |", "|" + "---|" * len(STOP_COLUMNS)]
    lines += ["| " + " | ".join("" if r[c] is None else str(r[c]) for c in STOP_COLUMNS) + " |" for r in rows]
    lines += ["", "- `voice_lost_pct`: what this phone would not have heard, with the voice code's backup copies "
              f"and a {VOICE_WAIT_MS:.0f} ms wait. This is the number that decides the link (target ≤ 5 % at 50 m).",
              "- `round_trip_lost_pct`: single packets lost there or back, without any repair."]
    return "\n".join(lines) + "\n"


COLUMNS = ["device", "platform", "transport", "role", "duration_s", "connected_pct", "peers_max",
           "sent_per_s", "echo_loss_pct", "fwd_loss_pct", "rtt_p50_ms", "rtt_p95_ms", "rtt_max_ms",
           "fwd_jitter_ms", "disconnects", "reconnect_s_max", "battery_pct_per_h", "errors"]


def to_markdown(summaries: list[dict], distance: int | None) -> str:
    lines = ["| " + " | ".join(["verdict"] + COLUMNS) + " |", "|" + "---|" * (len(COLUMNS) + 1)]
    notes = []
    for sm in summaries:
        v, reasons = verdict(sm, distance)
        lines.append("| " + " | ".join([v] + ["" if sm.get(c) is None else str(sm.get(c)) for c in COLUMNS]) + " |")
        if reasons:
            notes.append(f"- **{sm.get('device')}** ({sm['session']}): {'; '.join(reasons)}")
    return "\n".join(lines + ([""] + notes if notes else [])) + "\n"


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("logs", nargs="+")
    ap.add_argument("--distance", type=int, help="test distance in metres (10, 30 or 50)")
    ap.add_argument("--markdown", help="also write the table to this file")
    args = ap.parse_args(argv)
    sessions = load(args.logs)
    if not sessions:
        print("No sessions found.", file=sys.stderr)
        return 1
    summaries = [summarise(s) for s in sessions]
    md = to_markdown(summaries, args.distance) + stops_markdown(sessions)
    print(md)
    if args.markdown:
        Path(args.markdown).write_text(md)
    return 0


if __name__ == "__main__":
    sys.exit(main())
