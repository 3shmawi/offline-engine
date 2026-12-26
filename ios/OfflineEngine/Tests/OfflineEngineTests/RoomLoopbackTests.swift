import Foundation
import OfflineEngine
import OfflineEngineCore
import XCTest

/// A host and a member Room (Kotlin/Native core + CryptoKit) over an in-memory link,
/// driven by a manual clock: join, roster, reliable data both ways.
final class RoomLoopbackTests: XCTestCase {
    final class Wire {
        var queue: [(to: Room, link: String, bytes: KotlinByteArray)] = []
    }

    final class Transport: NSObject, RoomTransport {
        let wire: Wire
        var peer: Room?
        var hostingTag: Int64?
        var searching = false
        init(wire: Wire) { self.wire = wire }
        func send(linkId: String, bytes: KotlinByteArray) {
            if let p = peer { wire.queue.append((p, linkId, bytes)) }
        }
        func closeLink(linkId: String) {}
        func startHosting(roomTag: Int64) { hostingTag = roomTag }
        func stopHosting() { hostingTag = nil }
        func findHost(roomTag: Int64) { searching = true }
        func stopSearching() { searching = false }
    }

    final class Listener: NSObject, RoomListener {
        var data: [String] = []
        var rosterSize = 0
        func onState(state: RoomState) {}
        func onRoster(roster: Roster) { rosterSize = roster.members.count }
        func onHostChanged(hostId: Int32) {}
        func onData(sender: Int32, appChannel: Int32, bytes: KotlinByteArray, reliable: Bool) {
            data.append(String(decoding: Bytes.data(bytes), as: UTF8.self))
        }
        func onVoice(sender: Int32, bytes: KotlinByteArray) {}
        func onDiagnostic(event: String, detail: String) {}
    }

    func testHostAndMemberJoinAndExchangeReliableData() {
        let crypto = CryptoKitProvider()
        let roomId = Bytes.kotlin(Data((0..<16).map { UInt8($0) }))
        let roomKey = crypto.randomBytes(size: 32)
        let config = RoomConfig(capacity: 8, hostTimeoutMs: 3000, linkTimeoutMs: 3000, pingIntervalMs: 1000,
                                takeoverStepMs: 3000, rejoinGraceMs: 10000, hostSearchMs: 5000,
                                hostSearchPeriodMs: 15000, handoverGraceMs: 5000)
        let wire = Wire()
        let ht = Transport(wire: wire), mt = Transport(wire: wire)
        let hl = Listener(), ml = Listener()
        let host = Room(roomId: roomId, roomKey: roomKey, crypto: crypto, name: "Host", platform: .android,
                        transport: ht, listener: hl, config: config)
        let member = Room(roomId: roomId, roomKey: roomKey, crypto: crypto, name: "iPhone", platform: .ios,
                          transport: mt, listener: ml, config: config)
        ht.peer = member
        mt.peer = host

        var now: Int64 = 0
        host.create(nowMs: now)
        member.join(nowMs: now)
        XCTAssertTrue(mt.searching)
        host.onLinkUp(linkId: "L1", nowMs: now, outgoing: false)
        member.onLinkUp(linkId: "L1", nowMs: now, outgoing: true)

        func run(_ ms: Int64) {
            let end = now + ms
            while now < end {
                now += 10
                let due = wire.queue
                wire.queue.removeAll()
                for m in due { m.to.onBytes(linkId: m.link, bytes: m.bytes, nowMs: now) }
                host.tick(nowMs: now)
                member.tick(nowMs: now)
            }
        }

        run(1000)
        XCTAssertEqual(member.state.name, "CONNECTED")
        XCTAssertEqual(host.state.name, "HOSTING")
        XCTAssertEqual(member.memberId, 2)
        XCTAssertEqual(hl.rosterSize, 2)
        XCTAssertEqual(ml.rosterSize, 2)

        for i in 0..<5 {
            member.send(appChannel: 16, bytes: Bytes.kotlin(Data("m\(i)".utf8)), reliable: true, nowMs: now)
            host.send(appChannel: 16, bytes: Bytes.kotlin(Data("h\(i)".utf8)), reliable: true, nowMs: now)
            run(50)
        }
        run(2000)
        XCTAssertEqual(hl.data, ["m0", "m1", "m2", "m3", "m4"])
        XCTAssertEqual(ml.data, ["h0", "h1", "h2", "h3", "h4"])
    }
}
