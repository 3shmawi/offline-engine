import Foundation
import XCTest
@testable import SpikeCore

final class FramingTests: XCTestCase {
    func testDecoderReassemblesFramesSplitAcrossChunks() {
        let stream = Framing.frame(Data([9, 8])) + Framing.frame(Data(repeating: 7, count: 5))
        var decoder = FrameDecoder()
        var frames = [Data]()
        for byte in stream { frames += decoder.push(Data([byte])) }
        XCTAssertEqual(frames, [Data([9, 8]), Data(repeating: 7, count: 5)])
    }

    func testBigEndianLengthPrefix() {
        let f = Framing.frame(Data(count: 258))
        XCTAssertEqual(f[0], 1)
        XCTAssertEqual(f[1], 2)
        XCTAssertEqual(f.count, 260)
    }

    func testManyFramesInOneChunk() {
        var decoder = FrameDecoder()
        let chunk = (0..<10).map { Framing.frame(Data([UInt8($0)])) }.reduce(Data(), +)
        XCTAssertEqual(decoder.push(chunk).count, 10)
        XCTAssertEqual(decoder.push(Data()).count, 0)
    }
}
