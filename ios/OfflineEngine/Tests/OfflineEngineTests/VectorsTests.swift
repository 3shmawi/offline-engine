import Foundation
import OfflineEngine
import OfflineEngineCore
import XCTest

/// spec/vectors through the Kotlin core with the CryptoKit provider: the same contract the
/// JVM tests check, now on Apple's crypto and Kotlin/Native.
final class VectorsTests: XCTestCase {
    private let crypto = CryptoKitProvider()

    private func load(_ name: String) throws -> [String: Any] {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<5 { url.deleteLastPathComponent() } // → repo root
        url.appendPathComponent("spec/vectors/\(name)")
        return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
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

    private func hexOf(_ k: KotlinByteArray) -> String { Bytes.data(k).map { String(format: "%02x", $0) }.joined() }
    private func kb(_ s: String) -> KotlinByteArray { Bytes.kotlin(hex(s)) }

    private func keys() throws -> RoomKeys {
        let k = try load("keys.json")
        return RoomKeys(roomId: kb(k["roomId"] as! String), roomKey: kb(k["roomKey"] as! String), crypto: crypto)
    }

    func testKeySchedule() throws {
        let k = try load("keys.json")
        let keys = try keys()
        XCTAssertEqual(String(format: "%08x", keys.roomTag), k["roomTag"] as! String)
        XCTAssertEqual(hexOf(keys.joinKey), k["joinKey"] as! String)
        for s in k["senderKeys"] as! [[String: Any]] {
            let key = keys.senderKey(member: Int32(s["member"] as! Int), epoch: Int32(s["epoch"] as! Int))
            XCTAssertEqual(hexOf(key), s["key"] as! String)
        }
    }

    func testFramesSealToExactBytesAndOpen() throws {
        let keys = try keys()
        let codec = FrameCodec(keys: keys, crypto: crypto)
        let doc = try load("frames.json")
        for v in doc["valid"] as! [[String: Any]] {
            let name = v["name"] as! String
            let useJoin = v["useJoinKey"] as! Bool
            let frame = Frame(
                flags: Int32(v["flags"] as! Int), roomTag: keys.roomTag, sender: Int32(v["sender"] as! Int),
                epoch: Int32(v["epoch"] as! Int), channel: Int32(v["channel"] as! Int),
                seq: Int64(v["seq"] as! Int), payload: kb(v["payload"] as! String)
            )
            XCTAssertEqual(hexOf(codec.seal(frame: frame, useJoinKey: useJoin)), v["frame"] as! String, name)
            let opened = codec.openOrNull(data: kb(v["frame"] as! String), useJoinKey: useJoin)
            XCTAssertNotNil(opened, name)
            XCTAssertEqual(opened.map { hexOf($0.payload) }, v["payload"] as? String, name)
        }
    }

    func testInvalidFramesAreDropped() throws {
        let codec = FrameCodec(keys: try keys(), crypto: crypto)
        for v in try load("frames.json")["invalid"] as! [[String: Any]] {
            XCTAssertNil(codec.openOrNull(data: kb(v["frame"] as! String), useJoinKey: v["useJoinKey"] as! Bool), v["name"] as! String)
        }
    }

    func testReplayWindow() throws {
        let w = ReplayWindow()
        for step in try load("replay_window.json")["steps"] as! [[String: Any]] {
            let seq = Int64(step["seq"] as! Int)
            XCTAssertEqual(w.checkAndUpdate(seq: seq).name.lowercased(), step["result"] as! String, "seq \(seq)")
        }
    }

    func testRfc8439ChaChaPolyThroughTheProvider() {
        let key = Bytes.kotlin(Data((0x80...0x9f).map { UInt8($0) }))
        let sealed = crypto.chachaSeal(
            key: key, nonce: kb("070000004041424344454647"),
            plaintext: Bytes.kotlin(Data("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".utf8)),
            aad: kb("50515253c0c1c2c3c4c5c6c7")
        )
        XCTAssertTrue(hexOf(sealed).hasSuffix("1ae10b594f09e26a7e902ecbd0600691"))
    }
}
