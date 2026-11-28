import Foundation
import XCTest
@testable import SpikeCore

private final class FakeLink: Link {
    let id: String
    var sent = [Packet]()
    init(_ id: String) { self.id = id }
    func send(_ packet: Data) { sent.append(try! Packet.decode(packet)) }
}

final class NodeTests: XCTestCase {
    private var now: UInt64 = 0

    private func node(_ id: UInt32, _ role: Role, _ metrics: Metrics = Metrics(),
                      events: @escaping (String, String) -> Void = { _, _ in }) -> Node {
        Node(nodeId: id, role: role, metrics: metrics, clock: { [unowned self] in self.now }, events: events)
    }

    func testHostEchoesMemberDataAndForwardsItToOtherMembers() {
        let host = node(100, .host)
        let a = FakeLink("a"), b = FakeLink("b")
        host.onLinkUp(a)
        host.onLinkUp(b)
        a.sent.removeAll(); b.sent.removeAll()
        host.onReceive(from: a, Packet(type: Packet.data, origin: 1, seq: 5, sentMicros: 42, padLen: 48).encode())
        XCTAssertEqual(a.sent, [Packet(type: Packet.echo, origin: 1, seq: 5, sentMicros: 42)])
        XCTAssertEqual(b.sent, [Packet(type: Packet.data, origin: 1, seq: 5, sentMicros: 42, padLen: 48)])
    }

    func testMemberEchoesOnlyHostData() {
        let member = node(1, .member)
        let host = FakeLink("host")
        member.onLinkUp(host, sendHello: false)
        member.onReceive(from: host, Packet(type: Packet.hello, origin: 100, seq: 0, sentMicros: 0).encode())
        XCTAssertEqual(member.hostId, 100)
        member.onReceive(from: host, Packet(type: Packet.data, origin: 100, seq: 1, sentMicros: 7).encode())
        member.onReceive(from: host, Packet(type: Packet.data, origin: 2, seq: 1, sentMicros: 7).encode())
        XCTAssertEqual(host.sent, [Packet(type: Packet.echo, origin: 100, seq: 1, sentMicros: 7)])
    }

    func testTickSendsDataAndEchoClosesTheLoop() {
        let metrics = Metrics(echoTimeoutMicros: 1_000)
        let host = node(100, .host, metrics)
        let a = FakeLink("a")
        host.onLinkUp(a, sendHello: false)
        now = 1_000
        host.tick()
        let sent = a.sent[0]
        XCTAssertEqual(sent, Packet(type: Packet.data, origin: 100, seq: 0, sentMicros: 1_000, padLen: 48))
        now = 31_000
        host.onReceive(from: a, sent.toEcho().encode())
        let snap = metrics.snapshot(nowMicros: now)
        XCTAssertEqual(snap.sent, 1)
        XCTAssertEqual(snap.echoRecv, 1)
        XCTAssertEqual(snap.rttP50Ms!, 30, accuracy: 1e-9)
    }

    func testHostAnswersHello() {
        let host = node(100, .host)
        let a = FakeLink("udp:a")
        host.onReceive(from: a, Packet(type: Packet.hello, origin: 1, seq: 0, sentMicros: 0).encode())
        XCTAssertEqual(a.sent.map(\.type), [Packet.hello])
        XCTAssertEqual(a.sent[0].origin, 100)
        XCTAssertEqual(host.peerCount, 1)
    }

    func testGarbageIsReportedNotThrown() {
        var events = [String]()
        let n = node(1, .member, events: { e, _ in events.append(e) })
        n.onReceive(from: FakeLink("x"), Data([1, 2, 3]))
        XCTAssertEqual(events, ["error"])
    }

    func testNoTrafficWhenSendingIsOff() {
        let n = node(1, .member)
        let l = FakeLink("h")
        n.onLinkUp(l, sendHello: false)
        n.sending = false
        n.tick()
        XCTAssertTrue(l.sent.isEmpty)
    }
}
