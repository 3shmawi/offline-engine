"""Reference encoder/decoder for the Stage 1 probe packet (spikes/PROTOCOL.md).

Used to generate spikes/test-vectors/packets.json and by the analysis tests.
"""
from __future__ import annotations

import struct
from dataclasses import dataclass

MAGIC = b"OE"
VERSION = 1
TYPES = {1: "DATA", 2: "ECHO", 3: "HELLO"}
HEADER = struct.Struct(">2sBBIIQH")  # 22 bytes
assert HEADER.size == 22


@dataclass(frozen=True)
class Packet:
    type: int
    origin: int
    seq: int
    sent_micros: int
    pad_len: int = 0

    def encode(self) -> bytes:
        return HEADER.pack(MAGIC, VERSION, self.type, self.origin, self.seq,
                           self.sent_micros, self.pad_len) + bytes(self.pad_len)


def decode(buf: bytes) -> Packet:
    if len(buf) < HEADER.size:
        raise ValueError("too short")
    magic, version, ptype, origin, seq, sent, pad = HEADER.unpack_from(buf)
    if magic != MAGIC:
        raise ValueError("bad magic")
    if version != VERSION:
        raise ValueError("bad version")
    if ptype not in TYPES:
        raise ValueError("unknown type")
    if len(buf) < HEADER.size + pad:
        raise ValueError("padding truncated")
    return Packet(ptype, origin, seq, sent, pad)
