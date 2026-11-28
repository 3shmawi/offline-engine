import Foundation

/// u16 big-endian length-prefixed framing for L2CAP streams (same as Android).
public enum Framing {
    public static let maxFrame = 0xFFFF

    public static func frame(_ payload: Data) -> Data {
        precondition(payload.count <= maxFrame, "frame too large")
        var out = Data(capacity: payload.count + 2)
        out.append(UInt8(payload.count >> 8))
        out.append(UInt8(payload.count & 0xFF))
        out.append(payload)
        return out
    }
}

/// Reassembles frames from arbitrary stream chunks (iOS InputStream reads).
public struct FrameDecoder {
    private var buffer = [UInt8]()

    public init() {}

    public mutating func push(_ chunk: Data) -> [Data] {
        buffer.append(contentsOf: chunk)
        var frames = [Data]()
        var pos = 0
        while buffer.count - pos >= 2 {
            let len = Int(buffer[pos]) << 8 | Int(buffer[pos + 1])
            if buffer.count - pos - 2 < len { break }
            frames.append(Data(buffer[(pos + 2)..<(pos + 2 + len)]))
            pos += 2 + len
        }
        if pos > 0 { buffer.removeFirst(pos) }
        return frames
    }
}
