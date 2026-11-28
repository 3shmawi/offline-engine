import XCTest
@testable import SpikeCore

final class QuickSummaryTests: XCTestCase {
    private func snap(sent: Int = 50, echo: Int = 50, loss: Double? = 0, p95: Double? = 40) -> Snapshot {
        var s = Snapshot()
        s.sent = sent
        s.echoRecv = echo
        s.echoLossPct = loss
        s.rttP95Ms = p95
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
}
