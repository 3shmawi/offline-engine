import Foundation
import XCTest
@testable import SpikeCore

final class PacketTests: XCTestCase {
    private struct Vectors: Decodable {
        struct Valid: Decodable {
            let name: String
            let type: UInt8
            let origin: UInt32
            let seq: UInt32
            let sentMicros: UInt64
            let padLen: UInt16
            let hex: String
        }
        struct Invalid: Decodable { let name: String; let hex: String }
        let valid: [Valid]
        let invalid: [Invalid]
    }

    /// spikes/test-vectors/packets.json, shared with the Android tests.
    private func vectors() throws -> Vectors {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { url.deleteLastPathComponent() }
        url.appendPathComponent("test-vectors/packets.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }

    private func hex(_ s: String) -> Data {
        var out = Data()
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            out.append(UInt8(s[i..<j], radix: 16)!)
            i = j
        }
        return out
    }

    func testEncodesAndDecodesEveryValidVector() throws {
        for v in try vectors().valid {
            let p = Packet(type: v.type, origin: v.origin, seq: v.seq, sentMicros: v.sentMicros, padLen: v.padLen)
            XCTAssertEqual(p.encode(), hex(v.hex), v.name)
            XCTAssertEqual(try Packet.decode(hex(v.hex)), p, v.name)
        }
    }

    func testRejectsEveryInvalidVector() throws {
        for v in try vectors().invalid {
            XCTAssertThrowsError(try Packet.decode(hex(v.hex)), v.name)
        }
    }

    func testDefaultPacketIs70BytesAndEchoKeepsIdentity() {
        let p = Packet(type: Packet.data, origin: 7, seq: 9, sentMicros: 123, padLen: Packet.padFor(70))
        XCTAssertEqual(p.encode().count, 70)
        let e = p.toEcho()
        XCTAssertEqual(e.type, Packet.echo)
        XCTAssertEqual([e.origin, e.seq], [7, 9])
        XCTAssertEqual(e.sentMicros, 123)
        XCTAssertEqual(e.encode().count, Packet.headerSize)
    }

    func testDecodeWorksOnDataSlices() throws {
        let whole = Data([0xAA]) + Packet(type: Packet.data, origin: 1, seq: 2, sentMicros: 3).encode()
        XCTAssertEqual(try Packet.decode(whole.dropFirst()).seq, 2)
    }
}
