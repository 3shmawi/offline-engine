import XCTest
@testable import SpikeCore

private func snap(rx: Int = 4600, rtt: Double? = 20) -> Snapshot {
    var s = Snapshot()
    s.sent = 50
    s.echoRecv = 50
    s.rxBytes = rx
    if let rtt { s.rttsMs = [Double](repeating: rtt, count: 50) }
    return s
}

/// The same cases as the Android RangeTestTest: both phones must follow one timetable and one verdict.
final class RangeTestTests: XCTestCase {
    /// Feeds one second at a time until the test ends; returns the seconds that beeped. The other
    /// phone sends 50 packets a second; `delayMs` gives the delay of each by its number (nil = lost).
    @discardableResult
    private func walk(_ r: RangeTest, from: Int = 0, until: Int = 2_000,
                      second: ((Int) -> Snapshot)? = nil, delayMs: (Int) -> Int? = { _ in 10 }) -> [Int] {
        var beeps = [Int]()
        var t = from
        while !r.finished && t < until {
            for seq in max(0, (t - 1) * 50)..<max(0, t * 50) {
                guard let delay = delayMs(seq) else { continue }
                r.arrival(origin: 7, seq: UInt32(seq), sentMicros: UInt64(seq * 20_000) + 5_000_000_000,
                          arrivalMicros: UInt64(seq * 20_000 + delay * 1_000))
            }
            if r.add(second?(t) ?? snap(), peers: 1, rssi: -60, nowS: Double(t)) { beeps.append(t) }
            t += 1
        }
        return beeps
    }

    private func lines(_ r: RangeTest) -> [String] { r.result().components(separatedBy: "\n") }

    private func firstLine(copies: Int, delayMs: (Int) -> Int?) -> String {
        let r = RangeTest(copies: copies)
        walk(r, delayMs: delayMs)
        return lines(r)[0]
    }

    func testGoodLinkPassesEveryStopAndBeepsAtEachOneAndAtTheEnd() {
        let r = RangeTest(copies: 0)
        walk(r, until: 10, second: { _ in snap(rx: 0) })
        XCTAssertTrue(r.status.hasPrefix("Waiting"))
        XCTAssertEqual(walk(r, from: 10), [10, 190, 370, 550, 730])
        XCTAssertTrue(r.finished)
        XCTAssertEqual(Array(lines(r).prefix(4)), ["10 m pocket", "30 m pocket", "50 m handlebar", "50 m pocket"]
            .map { "✅ \($0): voice lost 0.0%, round trip p95 20 ms, signal -60 dBm" })
    }

    func testOnlyTheMeasuringPartOfAStopIsLabelledAndCounted() {
        let r = RangeTest(copies: 0)
        var labelled = [Int]()
        // Nothing arrives while walking and in the last 5 s, when the other phone may be ahead.
        walk(r, second: { t in
            if !r.stop.isEmpty { labelled.append(t - 1) }
            return snap()
        }, delayMs: { (39..<174).contains($0 / 50 % 180) ? 10 : nil })
        XCTAssertEqual(labelled.count, 4 * 135)
        XCTAssertEqual(labelled.first! % 180, 40)
        XCTAssertEqual(labelled.last! % 180, 174)
        XCTAssertEqual(lines(r).filter { $0.contains("voice lost 0.0%") }.count, 4)
    }

    func testBackupCopiesRepairSingleLossesNotLongGaps() {
        let everyThird: (Int) -> Int? = { $0 % 3 == 0 ? nil : 10 }
        XCTAssertTrue(firstLine(copies: 0, delayMs: everyThird).hasPrefix("❌ 10 m pocket: voice lost 33.3%"))
        XCTAssertTrue(firstLine(copies: 3, delayMs: everyThird).hasPrefix("✅ 10 m pocket: voice lost 0.0%"))
        let gaps = firstLine(copies: 3) { $0 % 50 < 8 ? nil : 10 }
        XCTAssertTrue(gaps.hasPrefix("❌ 10 m pocket: voice lost 10.0%"), gaps) // 5 of 8 stay lost
    }

    func testVoiceLaterThanTheWaitIsLost() {
        XCTAssertTrue(firstLine(copies: 0) { $0 % 10 == 0 ? 150 : 10 }.contains("voice lost 0.0%"))
        XCTAssertTrue(firstLine(copies: 0) { $0 % 10 == 0 ? 151 : 10 }.contains("voice lost 10.0%"))
    }

    func testLossTargetsAre2PercentAt10mAnd5PercentFurtherAway() {
        let r = RangeTest(copies: 0)
        walk(r, delayMs: { $0 % 25 == 0 ? nil : 10 }) // 4 %
        XCTAssertEqual(lines(r).prefix(4).map { $0.prefix(1) }, ["❌", "✅", "✅", "✅"])
    }

    func testSlowLinkFailsAndADeadStopSaysSo() {
        let r = RangeTest(copies: 0)
        walk(r, second: { $0 >= 540 ? snap(rx: 0, rtt: nil) : snap(rtt: 301) }, delayMs: { $0 >= 540 * 50 ? nil : 10 })
        XCTAssertTrue(lines(r)[0].hasPrefix("❌ 10 m pocket: voice lost 0.0%, round trip p95 301 ms"), lines(r)[0])
        XCTAssertEqual(lines(r)[3], "❌ 50 m pocket: nothing got through")
    }

    func testTimeWithoutAConnectionOrWithTheAppStoppedCountsAsLost() {
        let r = RangeTest(copies: 0)
        walk(r, until: 60)
        walk(r, from: 87) // no time at all for 27 of the 135 s
        XCTAssertTrue(lines(r)[0].hasPrefix("❌ 10 m pocket: voice lost 20.0%"), lines(r)[0])
        XCTAssertTrue(lines(r)[1].hasPrefix("✅"), lines(r)[1])
    }

    func testGivesUpWhenThePhonesNeverConnect() {
        let r = RangeTest(copies: 0)
        XCTAssertEqual(walk(r, second: { _ in snap(rx: 0) }, delayMs: { _ in nil }), [180])
        XCTAssertTrue(r.finished)
        XCTAssertTrue(r.result().contains("never connected"))
        XCTAssertFalse(r.add(snap(), peers: 1, rssi: nil, nowS: 181))
    }

    func testBeepIsAValidWavFile() {
        let d = [UInt8](Beep.wav(seconds: 0.5, sampleRate: 16_000))
        XCTAssertEqual(d.count, 44 + 2 * 8_000)
        XCTAssertEqual(String(decoding: d[0..<4] + d[8..<16] + d[36..<40], as: UTF8.self), "RIFFWAVEfmt data")
        XCTAssertEqual(Array(d[4..<8]), [0xA4, 0x3E, 0, 0]) // 36 + 16 000
        let samples = stride(from: 44, to: d.count, by: 2).map { Int16(bitPattern: UInt16(d[$0]) | UInt16(d[$0 + 1]) << 8) }
        XCTAssertEqual(samples.first, 0)
        XCTAssertGreaterThan(samples.max()!, 29_000)
    }
}
