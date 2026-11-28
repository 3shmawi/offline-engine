import Foundation

public enum PacketError: Error, Equatable {
    case tooShort, badMagic, badVersion, unknownType, paddingTruncated
}

/// Stage 1 probe packet. Wire format: spikes/PROTOCOL.md (big-endian).
public struct Packet: Equatable, Sendable {
    public static let headerSize = 22
    public static let version: UInt8 = 1
    public static let data: UInt8 = 1
    public static let echo: UInt8 = 2
    public static let hello: UInt8 = 3

    public var type: UInt8
    public var origin: UInt32
    public var seq: UInt32
    public var sentMicros: UInt64
    public var padLen: UInt16

    public init(type: UInt8, origin: UInt32, seq: UInt32, sentMicros: UInt64, padLen: UInt16 = 0) {
        self.type = type
        self.origin = origin
        self.seq = seq
        self.sentMicros = sentMicros
        self.padLen = padLen
    }

    public func encode() -> Data {
        var out = Data(capacity: Packet.headerSize + Int(padLen))
        out.append(0x4F)
        out.append(0x45)
        out.append(Packet.version)
        out.append(type)
        out.appendBE(origin)
        out.appendBE(seq)
        out.appendBE(sentMicros)
        out.appendBE(padLen)
        out.append(Data(count: Int(padLen)))
        return out
    }

    /// ECHO reply: same origin, seq and timestamp, no padding.
    public func toEcho() -> Packet {
        Packet(type: Packet.echo, origin: origin, seq: seq, sentMicros: sentMicros, padLen: 0)
    }

    public static func decode(_ data: Data) throws -> Packet {
        let b = [UInt8](data)
        guard b.count >= headerSize else { throw PacketError.tooShort }
        guard b[0] == 0x4F, b[1] == 0x45 else { throw PacketError.badMagic }
        guard b[2] == version else { throw PacketError.badVersion }
        let type = b[3]
        guard type == Packet.data || type == Packet.echo || type == Packet.hello else { throw PacketError.unknownType }
        let origin = UInt32(be: b, at: 4)
        let seq = UInt32(be: b, at: 8)
        let sent = UInt64(be: b, at: 12)
        let pad = UInt16(be: b, at: 20)
        guard b.count >= headerSize + Int(pad) else { throw PacketError.paddingTruncated }
        return Packet(type: type, origin: origin, seq: seq, sentMicros: sent, padLen: pad)
    }

    /// Padding needed so the encoded packet is `totalSize` bytes.
    public static func padFor(_ totalSize: Int) -> UInt16 {
        UInt16(clamping: max(0, totalSize - headerSize))
    }
}

extension Data {
    mutating func appendBE<T: FixedWidthInteger>(_ value: T) {
        var be = value.bigEndian
        Swift.withUnsafeBytes(of: &be) { append(contentsOf: $0) }
    }
}

extension FixedWidthInteger {
    init(be bytes: [UInt8], at offset: Int) {
        var v: Self = 0
        for i in 0..<(Self.bitWidth / 8) {
            v = (v << 8) | Self(bytes[offset + i])
        }
        self = v
    }
}
