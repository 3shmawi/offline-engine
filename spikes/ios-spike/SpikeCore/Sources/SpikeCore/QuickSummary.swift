import Foundation

/// Accumulates one-second snapshots into a quick-test verdict shown on screen.
/// Same rules as the Android `QuickSummary`. Desk targets (docs/testing.md, Step 1):
/// connected within 10 s, stays connected, echo loss < 1 %, RTT p95 < 150 ms.
///
/// - `judgeConnectTime` is false on a host: its clock also counts the time until someone
///   starts the other phone.
/// - Silence at the very end (up to `maxTailS`) means the other phone finished first, so it
///   is left out of the loss and reported. Longer silence counts as loss.
public final class QuickSummary: @unchecked Sendable {
    public static let connectTargetS = 10
    public static let connectedTargetPct = 95.0
    public static let lossTargetPct = 1.0
    public static let rttTargetMs = 150.0
    public static let maxTailS = 30

    private let lock = NSLock()
    private var seconds = 0
    private var firstConnectS: Int?
    private var connectedSeconds = 0
    private var sent = 0
    private var echoes = 0
    private var lossWeighted = 0.0
    private var lossWeight = 0
    private var p95s = [Double]()

    private var tailS = 0
    private var tailLossWeighted = 0.0
    private var tailLossWeight = 0
    private let judgeConnectTime: Bool

    public init(judgeConnectTime: Bool = true) { self.judgeConnectTime = judgeConnectTime }

    private func keepTail() {
        lossWeighted += tailLossWeighted
        lossWeight += tailLossWeight
        tailS = 0
        tailLossWeighted = 0
        tailLossWeight = 0
    }

    public func add(_ snap: Snapshot, peers: Int) {
        lock.lock(); defer { lock.unlock() }
        seconds += 1
        if peers > 0 {
            if firstConnectS == nil { firstConnectS = seconds }
            connectedSeconds += 1
        }
        sent += snap.sent
        echoes += snap.echoRecv
        if peers > 0 && snap.rxBytes == 0 {
            tailS += 1
            if let l = snap.echoLossPct { tailLossWeighted += l * Double(snap.sent); tailLossWeight += snap.sent }
        } else {
            keepTail() // data came back, so that silence was a real gap
            if let l = snap.echoLossPct { lossWeighted += l * Double(snap.sent); lossWeight += snap.sent }
        }
        if let p = snap.rttP95Ms { p95s.append(p) }
    }

    public struct Result: Sendable {
        public let pass: Bool
        public let lines: [String]
        public var text: String { ([pass ? "✅ PASS" : "❌ FAIL"] + lines).joined(separator: "\n") }
    }

    public func result() -> Result {
        lock.lock(); defer { lock.unlock() }
        if tailS > Self.maxTailS { keepTail() }
        var reasons = [String]()
        let loss = lossWeight > 0 ? lossWeighted / Double(lossWeight) : nil
        let p95 = Metrics.percentile(p95s.sorted(), 0.95)
        let afterConnect = firstConnectS.map { seconds - $0 + 1 } ?? 0
        let connectedPct = afterConnect > 0 ? 100.0 * Double(connectedSeconds) / Double(afterConnect) : 0
        if let first = firstConnectS {
            if judgeConnectTime && first > Self.connectTargetS { reasons.append("connected after \(first) s (target ≤ \(Self.connectTargetS) s)") }
            if connectedPct < Self.connectedTargetPct { reasons.append(String(format: "connected only %.0f%% of the time", connectedPct)) }
            if echoes == 0 { reasons.append("no packets came back") }
            if let loss, loss > Self.lossTargetPct { reasons.append(String(format: "packet loss %.1f%% (target < 1%%)", loss)) }
            if let p95, p95 > Self.rttTargetMs { reasons.append(String(format: "round trip p95 %.0f ms (target < 150 ms)", p95)) }
        } else {
            reasons.append("never connected — check both phones use the same test and Bluetooth/Wi-Fi is on")
        }
        let waitNote = judgeConnectTime ? "" : " (includes waiting for the other phone)"
        var facts = [
            "connected after: \(firstConnectS.map { "\($0) s" } ?? "—")\(waitNote)",
            String(format: "connected: %.0f%% of the time", connectedPct),
            "packets sent: \(sent), came back: \(echoes)",
            "loss: \(loss.map { String(format: "%.2f%%", $0) } ?? "—")",
            "round trip p95: \(p95.map { String(format: "%.0f ms", $0) } ?? "—")",
        ]
        if tailS > 0 { facts.append("other phone silent for the last \(tailS) s (not counted as loss)") }
        return Result(pass: reasons.isEmpty, lines: reasons + [""] + facts)
    }
}
