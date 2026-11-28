import XCTest
@testable import SpikeCore

final class MetricsTests: XCTestCase {
    func testPercentileUsesNearestRank() {
        let xs = (1...100).map(Double.init)
        XCTAssertEqual(Metrics.percentile(xs, 0.5), 50)
        XCTAssertEqual(Metrics.percentile(xs, 0.95), 95)
        XCTAssertNil(Metrics.percentile([], 0.5))
    }

    func testEchoLossIsJudgedAfterTheTimeout() {
        let m = Metrics(echoTimeoutMicros: 1_000)
        for seq in 0..<10 { m.onSent(peer: "p", seq: UInt32(seq), sentMicros: 0, bytes: 70) }
        for seq in 0..<8 { m.onEcho(peer: "p", seq: UInt32(seq), sentMicros: 0, nowMicros: 500) }
        let early = m.snapshot(nowMicros: 600)
        XCTAssertNil(early.echoLossPct)
        XCTAssertEqual(early.echoRecv, 8)
        XCTAssertEqual(early.rttP50Ms!, 0.5, accuracy: 1e-9)
        XCTAssertEqual(m.snapshot(nowMicros: 2_000).echoLossPct!, 20, accuracy: 1e-9)
    }

    func testLossIsTrackedPerPeer() {
        let m = Metrics(echoTimeoutMicros: 1)
        m.onSent(peer: "a", seq: 0, sentMicros: 0, bytes: 70)
        m.onSent(peer: "b", seq: 0, sentMicros: 0, bytes: 70)
        m.onEcho(peer: "a", seq: 0, sentMicros: 0, nowMicros: 0)
        XCTAssertEqual(m.snapshot(nowMicros: 10).echoLossPct!, 50, accuracy: 1e-9)
    }

    func testStreamGapsCountAsLossAndSteadyArrivalHasNoJitter() {
        let m = Metrics()
        for s: UInt64 in [0, 1, 2, 5, 6] {
            m.onStreamPacket(origin: 1, seq: UInt32(s), sentMicros: s * 20_000, arrivalMicros: s * 20_000 + 5_000)
        }
        let snap = m.snapshot(nowMicros: 1_000_000)
        XCTAssertEqual(snap.fwdRecv, 5)
        XCTAssertEqual(snap.fwdLossPct!, 100.0 * 2 / 7, accuracy: 1e-9)
        XCTAssertEqual(snap.fwdJitterMs!, 0, accuracy: 1e-9)
    }

    func testJitterWorksWhenSenderClockIsAhead() {
        let m = Metrics()
        // Sender clock far ahead of ours: transit is "negative" but jitter must still be correct.
        m.onStreamPacket(origin: 1, seq: 0, sentMicros: 9_000_000_000, arrivalMicros: 1_000)
        m.onStreamPacket(origin: 1, seq: 1, sentMicros: 9_000_020_000, arrivalMicros: 1_000 + 20_000 + 1_600)
        XCTAssertEqual(m.snapshot(nowMicros: 0).fwdJitterMs!, 0.1, accuracy: 1e-9)
    }
}
