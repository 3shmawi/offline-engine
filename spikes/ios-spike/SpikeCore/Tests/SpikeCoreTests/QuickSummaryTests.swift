import XCTest
@testable import SpikeCore

final class QuickSummaryTests: XCTestCase {
    private func snap(sent: Int = 50, echo: Int = 50, loss: Double? = 0, p95: Double? = 40, rx: Int = 4600) -> Snapshot {
        var s = Snapshot()
        s.sent = sent
        s.echoRecv = echo
        s.echoLossPct = loss
        s.rttP95Ms = p95
        s.rxBytes = rx
        s.rttsMs = p95.map { Array(repeating: $0, count: echo) } ?? []
        return s
    }

    private let idle: (Int, Int, Double?, Double?) = (0, 0, nil, nil)

    func testGoodRunPasses() {
        let q = QuickSummary()
        for _ in 0..<2 { q.add(snap(sent: 0, echo: 0, loss: nil, p95: nil), peers: 0) }
        for _ in 0..<178 { q.add(snap(), peers: 1) }
        XCTAssertTrue(q.result().pass, q.result().text)
    }

    func testNeverConnectedFails() {
        let q = QuickSummary()
        for _ in 0..<180 { q.add(snap(sent: 0, echo: 0, loss: nil, p95: nil), peers: 0) }
        XCTAssertFalse(q.result().pass)
        XCTAssertTrue(q.result().text.contains("never connected"))
    }

    func testHighLossAndLatencyFail() {
        let q = QuickSummary()
        for _ in 0..<180 { q.add(snap(loss: 5, p95: 400), peers: 1) }
        let text = q.result().text
        XCTAssertTrue(text.contains("packet loss"))
        XCTAssertTrue(text.contains("round trip"))
    }

    func testSlowConnectAndDropsFail() {
        let q = QuickSummary()
        for _ in 0..<30 { q.add(snap(sent: 0, echo: 0, loss: nil, p95: nil), peers: 0) }
        for _ in 0..<100 { q.add(snap(), peers: 1) }
        for _ in 0..<50 { q.add(snap(sent: 0, echo: 0, loss: nil, p95: nil), peers: 0) }
        let text = q.result().text
        XCTAssertTrue(text.contains("connected after 31 s"))
        XCTAssertTrue(text.contains("connected only"))
    }

    func testHostDoesNotJudgeConnectTime() {
        let q = QuickSummary(judgeConnectTime: false)
        for _ in 0..<30 { q.add(snap(sent: 0, echo: 0, loss: nil, p95: nil, rx: 0), peers: 0) }
        for _ in 0..<150 { q.add(snap(), peers: 1) }
        XCTAssertTrue(q.result().pass, q.result().text)
    }

    func testOtherPhoneFinishingFirstIsNotLoss() {
        let q = QuickSummary()
        for _ in 0..<160 { q.add(snap(), peers: 1) }
        for _ in 0..<16 { q.add(snap(echo: 0, loss: 100, p95: nil, rx: 0), peers: 1) }
        XCTAssertTrue(q.result().pass, q.result().text)
        XCTAssertTrue(q.result().text.contains("silent for the last 16 s"))
    }

    func testP95CoversAllPacketsNotPerSecondP95s() {
        let q = QuickSummary()
        var spiky = snap(p95: 160)
        spiky.rttsMs = Array(repeating: 80, count: 47) + Array(repeating: 160, count: 3)
        for _ in 0..<162 { q.add(snap(p95: 120), peers: 1) }
        for _ in 0..<18 { q.add(spiky, peers: 1) }
        XCTAssertTrue(q.result().pass, q.result().text)
        XCTAssertTrue(q.result().text.contains("round trip p95: 120 ms"))
    }

    func testMoreThanFivePercentSlowPacketsFail() {
        let q = QuickSummary()
        var slow = snap()
        slow.rttsMs = Array(repeating: 80, count: 47) + Array(repeating: 150.2, count: 3)
        for _ in 0..<180 { q.add(slow, peers: 1) }
        XCTAssertTrue(q.result().text.contains("round trip p95 151 ms (target"))
    }

    func testSilenceInTheMiddleOrALongDeadEndIsLoss() {
        let gap = QuickSummary()
        for _ in 0..<80 { gap.add(snap(), peers: 1) }
        for _ in 0..<16 { gap.add(snap(echo: 0, loss: 100, p95: nil, rx: 0), peers: 1) }
        for _ in 0..<80 { gap.add(snap(), peers: 1) }
        XCTAssertTrue(gap.result().text.contains("packet loss"))
        let dead = QuickSummary()
        for _ in 0..<120 { dead.add(snap(), peers: 1) }
        for _ in 0..<60 { dead.add(snap(echo: 0, loss: 100, p95: nil, rx: 0), peers: 1) }
        XCTAssertTrue(dead.result().text.contains("packet loss"))
    }
}
