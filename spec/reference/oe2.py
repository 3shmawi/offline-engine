"""Reference implementation of wire protocol v2 (docs/wire-protocol.md), draft 0.6.

Not for production. It defines the expected bytes: spec/vectors/*.json are generated
from it, and every engine implementation must reproduce them.
"""
from __future__ import annotations

import struct
from dataclasses import dataclass, field

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

MAGIC = b"OE"
VERSION = 2
HEADER = struct.Struct(">2sBBIHBBI")  # magic, version, flags, roomTag, sender, epoch, channel, seq
assert HEADER.size == 16
TAG_LEN = 16
OVERHEAD = HEADER.size + TAG_LEN
UNASSIGNED = 0xFFFF
FLAG_ACK_REQUESTED = 0x01

# Channels (section 5)
CH_CONTROL, CH_DATA_RELIABLE, CH_DATA_UNRELIABLE, CH_VOICE, CH_SHARED_AUDIO = range(5)
RELIABLE_CHANNELS = {CH_CONTROL, CH_DATA_RELIABLE}

# Control types (section 6)
JOIN_REQ, JOIN_ACK, JOIN_REJECT, ROSTER, LEAVE, PING, PONG, ACK, HOST_HANDOVER, REL_SKIP = range(1, 11)


def hkdf(room_key: bytes, room_id: bytes, info: bytes, length: int) -> bytes:
    return HKDF(algorithm=hashes.SHA256(), length=length, salt=room_id, info=info).derive(room_key)


@dataclass(frozen=True)
class Keys:
    room_id: bytes
    room_key: bytes

    @property
    def room_tag(self) -> int:
        return struct.unpack(">I", hkdf(self.room_key, self.room_id, b"oe2 tag", 4))[0]

    @property
    def join_key(self) -> bytes:
        return hkdf(self.room_key, self.room_id, b"oe2 join", 32)

    def sender_key(self, member: int, epoch: int = 0) -> bytes:
        return hkdf(self.room_key, self.room_id, b"oe2 sender" + struct.pack(">HB", member, epoch), 32)


def nonce(epoch: int, sender: int, seq: int) -> bytes:
    return struct.pack(">BHBII", epoch, sender, 0, seq, 0)


@dataclass(frozen=True)
class Frame:
    flags: int
    room_tag: int
    sender: int
    epoch: int
    channel: int
    seq: int
    payload: bytes  # plaintext

    def header(self) -> bytes:
        return HEADER.pack(MAGIC, VERSION, self.flags, self.room_tag, self.sender, self.epoch, self.channel, self.seq)


def is_join_frame(channel: int, plaintext_type: int | None) -> bool:
    return channel == CH_CONTROL and plaintext_type in (JOIN_REQ, JOIN_ACK, JOIN_REJECT)


def seal(keys: Keys, f: Frame, use_join_key: bool = False) -> bytes:
    key = keys.join_key if use_join_key else keys.sender_key(f.sender, f.epoch)
    h = f.header()
    return h + ChaCha20Poly1305(key).encrypt(nonce(f.epoch, f.sender, f.seq), f.payload, h)


class DropError(ValueError):
    """The frame must be dropped silently (section 4)."""


def open_frame(keys: Keys, data: bytes, use_join_key: bool = False) -> Frame:
    if len(data) < OVERHEAD:
        raise DropError("short")
    magic, version, flags, tag, sender, epoch, channel, seq = HEADER.unpack_from(data)
    if magic != MAGIC:
        raise DropError("magic")
    if version != VERSION:
        raise DropError("version")
    if flags & ~FLAG_ACK_REQUESTED:
        raise DropError("flags")
    if tag != keys.room_tag:
        raise DropError("roomTag")
    if sender == UNASSIGNED and not use_join_key:
        raise DropError("unassigned sender needs joinKey")
    key = keys.join_key if use_join_key else keys.sender_key(sender, epoch)
    try:
        pt = ChaCha20Poly1305(key).decrypt(nonce(epoch, sender, seq), data[HEADER.size:], data[:HEADER.size])
    except InvalidTag as e:
        raise DropError("aead") from e
    return Frame(flags, tag, sender, epoch, channel, seq, pt)


class ReplayWindow:
    """Highest seq seen plus a bitmap of the SIZE seqs below it (section 8).
    check_and_update returns "new", "duplicate" or "too_old"."""
    SIZE = 1024

    def __init__(self):
        self.highest = 0
        self.seen = set()  # seqs in [highest - SIZE, highest) already seen (reference: clarity over speed)

    def check_and_update(self, seq: int) -> str:
        if seq <= 0 or seq > 0xFFFFFFFF:
            return "too_old"
        if seq > self.highest:
            if self.highest:
                self.seen.add(self.highest)
            self.highest = seq
            self.seen = {s for s in self.seen if self.highest - s <= self.SIZE}
            return "new"
        diff = self.highest - seq
        if diff == 0 or seq in self.seen:
            return "duplicate"
        if diff > self.SIZE:
            return "too_old"
        self.seen.add(seq)
        return "new"


# --- control message encoding (section 6) ---

def _str(s: str) -> bytes:
    b = s.encode("utf-8")
    if len(b) > 255:
        raise ValueError("string too long")
    return bytes([len(b)]) + b


@dataclass(frozen=True)
class Member:
    member_id: int
    platform: int  # 1 android, 2 ios
    is_host: bool
    name: str
    next_rel_seq: int = 1


@dataclass(frozen=True)
class Roster:
    members: list[Member] = field(default_factory=list)
    successors: list[int] = field(default_factory=list)

    def encode(self) -> bytes:
        out = bytes([len(self.members)])
        for m in self.members:
            out += struct.pack(">HBBH", m.member_id, m.platform, 1 if m.is_host else 0, m.next_rel_seq) + _str(m.name)
        out += bytes([len(self.successors)]) + b"".join(struct.pack(">H", s) for s in self.successors)
        return out


CAP_REJOIN = 0x8000
CAP_HOST = 0x4000


def join_req(nonce16: bytes, name: str, platform: int, capabilities: int = 0, previous_member_id: int | None = None,
             host_members: int | None = None) -> bytes:
    """With host_members it is a host offer (section 6.3), which needs previous_member_id."""
    assert len(nonce16) == 16
    if capabilities & (CAP_REJOIN | CAP_HOST):
        raise ValueError("the rejoin and host bits follow from the other arguments")
    if host_members is not None and previous_member_id is None:
        raise ValueError("a host offer needs previous_member_id")
    out = b""
    if previous_member_id is not None:
        capabilities |= CAP_REJOIN
        out += struct.pack(">H", previous_member_id)
    if host_members is not None:
        capabilities |= CAP_HOST
        out += bytes([host_members])
    return bytes([JOIN_REQ]) + nonce16 + _str(name) + struct.pack(">BH", platform, capabilities) + out


def join_ack(nonce16: bytes, member_id: int, host_id: int, host_micros: int, roster: Roster) -> bytes:
    return bytes([JOIN_ACK]) + nonce16 + struct.pack(">HHQ", member_id, host_id, host_micros) + roster.encode()


def roster_msg(version: int, roster: Roster) -> bytes:
    return bytes([ROSTER]) + struct.pack(">I", version) + roster.encode()


def ping(ping_id: int, micros: int) -> bytes:
    return bytes([PING]) + struct.pack(">IQ", ping_id, micros)


def join_reject(nonce16: bytes, reason: int) -> bytes:
    return bytes([JOIN_REJECT]) + nonce16 + bytes([reason])


def leave(member_id: int, reason: int) -> bytes:
    return bytes([LEAVE]) + struct.pack(">HB", member_id, reason)


def pong(ping_id: int, echoed_micros: int) -> bytes:
    return bytes([PONG]) + struct.pack(">IQ", ping_id, echoed_micros)


def host_handover(new_host_id: int, roster_version: int) -> bytes:
    return bytes([HOST_HANDOVER]) + struct.pack(">HI", new_host_id, roster_version)


SKIP_MAX_RANGES, SKIP_MAX_COUNT = 100, 0x4000


def rel_skip(sender: int, ranges: list[tuple[int, int]]) -> bytes:
    """ranges: (first relSeq, how many), modulo 2^16."""
    if len(ranges) > SKIP_MAX_RANGES or any(not 1 <= n <= SKIP_MAX_COUNT for _, n in ranges):
        raise ValueError("at most 100 ranges of 1 to 16384")
    return struct.pack(">BHB", REL_SKIP, sender, len(ranges)) + b"".join(struct.pack(">HH", f, n) for f, n in ranges)


def ack(entries: list[tuple[int, int]]) -> bytes:
    if len(entries) > 32:
        raise ValueError("at most 32 ACK entries")
    return bytes([ACK, len(entries)]) + b"".join(struct.pack(">HI", s, q) for s, q in entries)


def reliable_data(rel_seq: int, app_channel: int, data: bytes) -> bytes:
    """Payload of a channel-1 frame: u16 relSeq, then u8 appChannel and the bytes."""
    return struct.pack(">HB", rel_seq, app_channel) + data


VOICE_MAX_BYTES, VOICE_MAX_FRAMES = 480, 8


def voice(stream: int, seq: int, frames: list[bytes]) -> bytes:
    """Channel-3 payload (section 9). frames: newest first; b"" = not talking. Leaves out the oldest rather than exceed the size limit."""
    out = struct.pack(">BH", stream & 15, seq & 0xFFFF)
    for f in frames[:VOICE_MAX_FRAMES]:
        if len(out) + 1 + len(f) > VOICE_MAX_BYTES:
            break
        out += bytes([len(f)]) + f
    return out


def decode_voice(b: bytes) -> dict | None:
    """None = a later format, to be ignored."""
    if b and b[0] >> 4:
        return None
    if not 4 <= len(b) <= VOICE_MAX_BYTES:
        raise Malformed("size")
    seq, frames, i = struct.unpack_from(">H", b, 1)[0], [], 3
    while i < len(b):
        n = b[i]
        if i + 1 + n > len(b) or len(frames) == VOICE_MAX_FRAMES:
            raise Malformed("frames")
        frames.append({"seq": (seq - len(frames)) & 0xFFFF, "opus": b[i + 1:i + 1 + n].hex()})
        i += 1 + n
    return {"stream": b[0], "frames": frames}


def invite_uri(room_id: bytes, room_key: bytes, name: str, transport: str) -> str:
    import base64
    from urllib.parse import quote

    b64 = lambda b: base64.urlsafe_b64encode(b).rstrip(b"=").decode()  # noqa: E731
    return f"oe://join?v=2&r={b64(room_id)}&k={b64(room_key)}&n={quote(name, safe='')}&t={transport}"


# --- control message decoding (reference for the malformed vectors) ---

class Malformed(ValueError):
    pass


class _Reader:
    def __init__(self, b: bytes):
        self.b, self.i = b, 0

    def take(self, n: int) -> bytes:
        if self.i + n > len(self.b):
            raise Malformed("truncated")
        out = self.b[self.i:self.i + n]
        self.i += n
        return out

    def u8(self): return self.take(1)[0]
    def u16(self): return struct.unpack(">H", self.take(2))[0]
    def u32(self): return struct.unpack(">I", self.take(4))[0]
    def u64(self): return struct.unpack(">Q", self.take(8))[0]

    def str(self):
        try:
            return self.take(self.u8()).decode("utf-8")
        except UnicodeDecodeError as e:
            raise Malformed("utf-8") from e


def _roster(r: _Reader) -> dict:
    members = []
    for _ in range(r.u8()):
        mid, plat, flags, nrs = r.u16(), r.u8(), r.u8(), r.u16()
        members.append({"memberId": mid, "platform": plat, "isHost": bool(flags & 1), "nextRelSeq": nrs, "name": r.str()})
    return {"members": members, "successors": [r.u16() for _ in range(r.u8())]}


def decode_control(b: bytes) -> dict | None:
    """Returns {"type": t, "fields": {...}}, None for unknown types, or raises Malformed."""
    r = _Reader(b)
    t = r.u8()
    if t == JOIN_REQ:
        f = {"nonce": r.take(16).hex(), "name": r.str(), "platform": r.u8(), "capabilities": r.u16()}
        if f["capabilities"] & CAP_REJOIN:
            f["previousMemberId"] = r.u16()
        if f["capabilities"] & CAP_HOST:
            if "previousMemberId" not in f:
                raise Malformed("host offer without a memberId")
            f["hostMembers"] = r.u8()
    elif t == JOIN_ACK:
        f = {"nonce": r.take(16).hex(), "memberId": r.u16(), "hostId": r.u16(), "hostMicros": r.u64(), "roster": _roster(r)}
    elif t == JOIN_REJECT:
        f = {"nonce": r.take(16).hex(), "reason": r.u8()}
    elif t == ROSTER:
        f = {"rosterVersion": r.u32(), "roster": _roster(r)}
    elif t == LEAVE:
        f = {"memberId": r.u16(), "reason": r.u8()}
    elif t in (PING, PONG):
        f = {"pingId": r.u32(), "micros": r.u64()}
    elif t == ACK:
        n = r.u8()
        if n > 32:
            raise Malformed("too many ACK entries")
        f = {"entries": [{"sender": r.u16(), "seq": r.u32()} for _ in range(n)]}
    elif t == HOST_HANDOVER:
        f = {"newHostId": r.u16(), "rosterVersion": r.u32()}
    elif t == REL_SKIP:
        sender, n = r.u16(), r.u8()
        if n > SKIP_MAX_RANGES:
            raise Malformed("too many skip ranges")
        f = {"sender": sender, "ranges": [{"first": r.u16(), "count": r.u16()} for _ in range(n)]}
        if any(not 1 <= x["count"] <= SKIP_MAX_COUNT for x in f["ranges"]):
            raise Malformed("bad skip range")
    else:
        return None
    return {"type": t, "fields": f}
