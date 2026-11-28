"""Reference implementation of wire protocol v2 (docs/wire-protocol.md), draft 0.1.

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
JOIN_REQ, JOIN_ACK, JOIN_REJECT, ROSTER, LEAVE, PING, PONG, ACK, HOST_HANDOVER = range(1, 10)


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


@dataclass
class ReplayWindow:
    """Highest seq seen plus a 64-bit bitmap of the 64 seqs below it (section 8)."""
    highest: int = 0
    bitmap: int = 0  # bit i set = (highest - 1 - i) seen
    SIZE = 64

    def check_and_update(self, seq: int) -> bool:
        if seq == 0:
            return False
        if seq > self.highest:
            shift = seq - self.highest
            if self.highest:
                self.bitmap = ((self.bitmap << shift) | (1 << (shift - 1))) & ((1 << self.SIZE) - 1) if shift <= self.SIZE else 0
            self.highest = seq
            return True
        diff = self.highest - seq
        if diff == 0 or diff > self.SIZE:
            return False
        bit = 1 << (diff - 1)
        if self.bitmap & bit:
            return False
        self.bitmap |= bit
        return True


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


@dataclass(frozen=True)
class Roster:
    members: list[Member] = field(default_factory=list)
    successors: list[int] = field(default_factory=list)

    def encode(self) -> bytes:
        out = bytes([len(self.members)])
        for m in self.members:
            out += struct.pack(">HBB", m.member_id, m.platform, 1 if m.is_host else 0) + _str(m.name)
        out += bytes([len(self.successors)]) + b"".join(struct.pack(">H", s) for s in self.successors)
        return out


def join_req(nonce16: bytes, name: str, platform: int, capabilities: int = 0) -> bytes:
    assert len(nonce16) == 16
    return bytes([JOIN_REQ]) + nonce16 + _str(name) + struct.pack(">BH", platform, capabilities)


def join_ack(nonce16: bytes, member_id: int, host_id: int, host_micros: int, roster: Roster) -> bytes:
    return bytes([JOIN_ACK]) + nonce16 + struct.pack(">HHQ", member_id, host_id, host_micros) + roster.encode()


def roster_msg(version: int, roster: Roster) -> bytes:
    return bytes([ROSTER]) + struct.pack(">I", version) + roster.encode()


def ping(ping_id: int, micros: int) -> bytes:
    return bytes([PING]) + struct.pack(">IQ", ping_id, micros)


def ack(entries: list[tuple[int, int]]) -> bytes:
    if len(entries) > 32:
        raise ValueError("at most 32 ACK entries")
    return bytes([ACK, len(entries)]) + b"".join(struct.pack(">HI", s, q) for s, q in entries)


def reliable_data(rel_seq: int, app_channel: int, data: bytes) -> bytes:
    """Payload of a channel-1 frame: u16 relSeq, then u8 appChannel and the bytes."""
    return struct.pack(">HB", rel_seq, app_channel) + data


def invite_uri(room_id: bytes, room_key: bytes, name: str, transport: str) -> str:
    import base64
    from urllib.parse import quote

    b64 = lambda b: base64.urlsafe_b64encode(b).rstrip(b"=").decode()  # noqa: E731
    return f"oe://join?v=2&r={b64(room_id)}&k={b64(room_key)}&n={quote(name, safe='')}&t={transport}"
