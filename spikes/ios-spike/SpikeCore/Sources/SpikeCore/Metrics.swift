import Foundation

/// One second of measurements: one row of metrics.csv.
public struct Snapshot: Equatable, Sendable {
    public var sent = 0
    public var echoRecv = 0
    public var rttP50Ms: Double?
    public var rttP95Ms: Double?
    public var rttMaxMs: Double?
    public var echoLossPct: Double?
    public var fwdRecv = 0
    public var fwdLossPct: Double?
    public var fwdJitterMs: Double?
    public var rxBytes = 0
    public var txBytes = 0
    /// Every round trip of the window, ascending. Not written to the CSV.
    public var rttsMs = [Double]()
}

/// Probe statistics; same semantics as the Android `Metrics` class. Thread-safe.
public final class Metrics: @unchecked Sendable {
    private struct Key: Hashable { let peer: String; let seq: UInt32 }
    private final class Stream {
        var nextSeq: Int64 = -1
        var lastTransit: Int64 = 0
        var hasTransit = false
        var jitterMicros = 0.0
        var recv = 0
        var lost = 0
    }

    private let lock = NSLock()
    private let echoTimeoutMicros: UInt64
    private var pending = [Key: UInt64]()
    private var echoed = Set<Key>()
    private var rtts = [Double]()
    private var sent = 0
    private var echoRecv = 0
    private var rxBytes = 0
    private var txBytes = 0
    private var streams = [UInt32: Stream]()

    public init(echoTimeoutMicros: UInt64 = 2_000_000) {
        self.echoTimeoutMicros = echoTimeoutMicros
    }

    public func onSent(peer: String, seq: UInt32, sentMicros: UInt64, bytes: Int) {
        lock.lock(); defer { lock.unlock() }
        sent += 1
        txBytes += bytes
        pending[Key(peer: peer, seq: seq)] = sentMicros
    }

    public func onTx(_ bytes: Int) { lock.lock(); txBytes += bytes; lock.unlock() }
    public func onRx(_ bytes: Int) { lock.lock(); rxBytes += bytes; lock.unlock() }

    public func onEcho(peer: String, seq: UInt32, sentMicros: UInt64, nowMicros: UInt64) {
        lock.lock(); defer { lock.unlock() }
        let key = Key(peer: peer, seq: seq)
        guard pending[key] != nil, echoed.insert(key).inserted else { return }
        echoRecv += 1
        rtts.append(Double(Int64(nowMicros) - Int64(sentMicros)) / 1000.0)
    }

    public func onStreamPacket(origin: UInt32, seq: UInt32, sentMicros: UInt64, arrivalMicros: UInt64) {
        lock.lock(); defer { lock.unlock() }
        let s = streams[origin] ?? { let n = Stream(); streams[origin] = n; return n }()
        let seqL = Int64(seq)
        if s.nextSeq >= 0 {
            if seqL < s.nextSeq { return }
            s.lost += Int(seqL - s.nextSeq)
        }
        s.nextSeq = seqL + 1
        s.recv += 1
        // Bit-pattern difference: only differences of transit times matter (RFC 3550).
        let transit = Int64(bitPattern: arrivalMicros &- sentMicros)
        if s.hasTransit {
            let d = Double(abs(transit - s.lastTransit))
            s.jitterMicros += (d - s.jitterMicros) / 16.0
        }
        s.lastTransit = transit
        s.hasTransit = true
    }

    public func snapshot(nowMicros: UInt64) -> Snapshot {
        lock.lock(); defer { lock.unlock() }
        var matured = 0
        var lost = 0
        for (key, sentAt) in pending where nowMicros >= sentAt && nowMicros - sentAt >= echoTimeoutMicros {
            matured += 1
            if echoed.remove(key) == nil { lost += 1 }
            pending.removeValue(forKey: key)
        }
        let sorted = rtts.sorted()
        var fwdRecv = 0, fwdLost = 0
        var jitterSum = 0.0
        for s in streams.values {
            fwdRecv += s.recv
            fwdLost += s.lost
            jitterSum += s.jitterMicros
            s.recv = 0
            s.lost = 0
        }
        var snap = Snapshot()
        snap.sent = sent
        snap.echoRecv = echoRecv
        snap.rttP50Ms = Metrics.percentile(sorted, 0.50)
        snap.rttP95Ms = Metrics.percentile(sorted, 0.95)
        snap.rttMaxMs = sorted.last
        snap.echoLossPct = matured == 0 ? nil : 100.0 * Double(lost) / Double(matured)
        snap.fwdRecv = fwdRecv
        snap.fwdLossPct = fwdRecv + fwdLost == 0 ? nil : 100.0 * Double(fwdLost) / Double(fwdRecv + fwdLost)
        snap.fwdJitterMs = streams.isEmpty ? nil : jitterSum / Double(streams.count) / 1000.0
        snap.rxBytes = rxBytes
        snap.txBytes = txBytes
        snap.rttsMs = sorted
        rtts.removeAll()
        sent = 0
        echoRecv = 0
        rxBytes = 0
        txBytes = 0
        return snap
    }

    /// Nearest-rank percentile of an ascending array; nil when empty.
    public static func percentile(_ sorted: [Double], _ p: Double) -> Double? {
        guard !sorted.isEmpty else { return nil }
        let rank = min(max(Int((p * Double(sorted.count)).rounded(.up)), 1), sorted.count)
        return sorted[rank - 1]
    }
}
