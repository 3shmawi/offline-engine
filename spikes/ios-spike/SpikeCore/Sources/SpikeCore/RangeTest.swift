import Foundation

/// One stop of the walk: how far apart the riders are, and where both carry the phone.
public struct RangeStop: Sendable {
    public let distanceM: Int
    public let place: String
    public var label: String { "\(distanceM) m \(place)" }
}

/// Round trips in 1 ms buckets, rounded up, so a percentile covers every packet of a run.
struct RttHistogram {
    static let maxMs = 5_000 // echoes later than 2 s already count as lost
    private var buckets = [Int](repeating: 0, count: maxMs + 1)

    mutating func add(_ rttsMs: [Double]) {
        for rtt in rttsMs { buckets[min(max(Int(rtt.rounded(.up)), 0), Self.maxMs)] += 1 }
    }

    func p95() -> Int? {
        let total = buckets.reduce(0, +)
        guard total > 0 else { return nil }
        let rank = Int((0.95 * Double(total)).rounded(.up))
        var seen = 0
        return buckets.firstIndex { seen += $0; return seen >= rank }
    }
}

/// The guided range walk (docs/testing.md → Range test). Same rules as the Android `RangeTest`.
///
/// Each phone starts its own clock when data first arrives from the other one, so both follow
/// the same timetable without talking about it. A stop is `moveS` to walk there, then
/// `measureS` of measuring; the rest of `stopS` absorbs the difference between the two clocks.
///
/// The verdict is the voice this phone would not have heard (`voiceLostPct`), not the packets
/// lost: the voice code repairs most single losses on Wi-Fi with backup copies. The other phone
/// shows the other direction. Thread-safe.
public final class RangeTest: @unchecked Sendable {
    /// From easy to hard, so a lost link spoils as few stops as possible.
    public static let stops = [
        RangeStop(distanceM: 10, place: "pocket"),
        RangeStop(distanceM: 30, place: "pocket"),
        RangeStop(distanceM: 50, place: "handlebar"),
        RangeStop(distanceM: 50, place: "pocket"),
    ]
    public static let moveS = 40.0
    public static let measureS = 135.0
    public static let stopS = 180.0
    public static let maxWaitS = 180.0

    // The voice library's defaults (ov_defaults in voice/src/packet.c).
    public static let wifiCopies = 3
    public static let bleCopies = 0
    static let waitMicros: Int64 = 140_000
    static let frameMicros: Int64 = 20_000

    // Tests T5 and T13 in docs/assessment.md (round trip = twice the one-way target).
    static let rttTargetMs = 300
    static func lossTargetPct(_ distanceM: Int) -> Double { distanceM <= 10 ? 2 : 5 }

    private struct Arrival { let origin: UInt32; let seq: UInt32; let sent: Int64; let at: Int64 }

    private struct Sum {
        var arrivals = [Arrival]()
        var rtts = RttHistogram()
        var rssi = [Int]()
    }

    private let copies: Int
    private let lock = NSLock()
    private var sums = [Sum](repeating: Sum(), count: stops.count)
    private var firstS: Double? // when the test began waiting
    private var startS: Double? // when data first arrived
    private var lastIndex = -1

    // Written by `add` and read by its caller, on one queue.
    public private(set) var finished = false
    /// Label of the stop being measured, or "" while walking or waiting (the `stop` CSV column).
    public private(set) var stop = ""
    /// What to do now, for the screen.
    public private(set) var status = "Waiting for the other phone…"

    public init(copies: Int) { self.copies = copies }

    /// One packet from the other phone, both times in µs (`arrivalMicros` on the clock of `add`).
    public func arrival(origin: UInt32, seq: UInt32, sentMicros: UInt64, arrivalMicros: UInt64) {
        lock.lock(); defer { lock.unlock() }
        guard let startS else { return }
        let t = Double(arrivalMicros) / 1e6 - startS
        let index = Int(t / Self.stopS)
        guard t >= 0, index < Self.stops.count else { return }
        let phase = t - Double(index) * Self.stopS - (Self.moveS - 1)
        guard phase >= 0, phase < Self.measureS + Double(Self.waitMicros) / 1e6 else { return }
        sums[index].arrivals.append(Arrival(origin: origin, seq: seq, sent: Int64(bitPattern: sentMicros), at: Int64(arrivalMicros)))
    }

    /// Share of the other phone's 20 ms voice frames that could not be played on time. A probe
    /// packet stands for a voice packet with one new frame and `copies` older ones. The fastest
    /// packet sets the delay; a frame is played when it, or a copy of it, arrives at most
    /// `waitMicros` after that. Frames never sent (no connection) count as lost.
    /// tools/harness/analyze.py computes the same from the logs.
    private func voiceLostPct(_ index: Int) -> Double {
        let arrivals = sums[index].arrivals
        guard let startS, let fastest = arrivals.map({ $0.at &- $0.sent }).min() else { return 100 }
        let start = Int64((startS + Double(index) * Self.stopS + Self.moveS - 1) * 1e6)
        let window = start..<(start + Int64(Self.measureS * 1e6))
        var played = Set<Int64>()
        for a in arrivals {
            for back in 0...Int64(copies) {
                let due = a.sent &- back * Self.frameMicros &+ fastest
                if window.contains(due) && a.at - due <= Self.waitMicros {
                    played.insert(Int64(a.origin) << 32 + Int64(a.seq) - back)
                }
            }
        }
        return max(0, 100 * (1 - Double(Int64(played.count) * Self.frameMicros) / (Self.measureS * 1e6)))
    }

    /// Adds one second of measurements taken at `nowS`. Returns true when it is time to beep.
    public func add(_ snap: Snapshot, peers: Int, rssi: Int?, nowS: Double) -> Bool {
        lock.lock(); defer { lock.unlock() }
        if finished { return false }
        if firstS == nil { firstS = nowS }
        if startS == nil {
            if peers == 0 || snap.rxBytes == 0 {
                if nowS - firstS! >= Self.maxWaitS { finished = true }
                return finished
            }
            startS = nowS
        }
        let t = nowS - startS!
        let index = Int(t / Self.stopS)
        if index >= Self.stops.count {
            finished = true
            stop = ""
            return true
        }
        let s = Self.stops[index]
        let phase = t - Double(index) * Self.stopS
        let progress = "\(index + 1) of \(Self.stops.count)"
        if phase >= Self.moveS && phase < Self.moveS + Self.measureS {
            stop = s.label
            status = String(format: "Stop \(progress): \(s.label)\nMeasuring, %.0f s left", Self.moveS + Self.measureS - phase)
            sums[index].rtts.add(snap.rttsMs)
            if let rssi, peers > 0 { sums[index].rssi.append(rssi) }
        } else {
            stop = ""
            status = phase < Self.moveS
                ? String(format: "Go to stop \(progress): \(s.label)\nMeasuring starts in %.0f s", Self.moveS - phase)
                : "Stop \(progress) done. Wait for the beep."
        }
        let cue = index != lastIndex
        lastIndex = index
        return cue
    }

    public func result() -> String {
        lock.lock(); defer { lock.unlock() }
        if startS == nil { return "❌ The phones never connected. Start side by side, with the same test on both." }
        let lines = zip(Self.stops, sums).enumerated().map { i, pair -> String in
            let (s, sum) = pair
            guard let p95 = sum.rtts.p95() else { return "❌ \(s.label): nothing got through" }
            let lost = voiceLostPct(i)
            let signal = sum.rssi.isEmpty ? "" : ", signal \(sum.rssi.sorted()[sum.rssi.count / 2]) dBm"
            let ok = lost <= Self.lossTargetPct(s.distanceM) && p95 <= Self.rttTargetMs
            return "\(ok ? "✅" : "❌") \(s.label): voice lost \(String(format: "%.1f", lost))%, round trip p95 \(p95) ms\(signal)"
        }
        return (lines + ["", "Now tap Share logs on both phones."]).joined(separator: "\n")
    }
}

/// A plain sine beep as a WAV file in memory: the cue to walk to the next stop.
public enum Beep {
    public static func wav(hz: Double = 1_200, seconds: Double = 1.5, sampleRate: Int = 16_000) -> Data {
        let count = Int(seconds * Double(sampleRate))
        var out = Data()
        func text(_ s: String) { out.append(contentsOf: s.utf8) }
        func number<T: FixedWidthInteger>(_ v: T) { withUnsafeBytes(of: v.littleEndian) { out.append(contentsOf: $0) } }
        text("RIFF"); number(UInt32(36 + 2 * count)); text("WAVE")
        text("fmt "); number(UInt32(16)); number(UInt16(1)); number(UInt16(1)) // PCM, mono
        number(UInt32(sampleRate)); number(UInt32(2 * sampleRate)); number(UInt16(2)); number(UInt16(16))
        text("data"); number(UInt32(2 * count))
        for i in 0..<count {
            let fade = min(1, Double(min(i, count - i)) / (0.01 * Double(sampleRate))) // 10 ms, no click
            number(Int16(0.9 * 32_767 * fade * sin(2 * .pi * hz * Double(i) / Double(sampleRate))))
        }
        return out
    }
}
