import XCTest
@testable import FoldSyncCore

// Same cases as FramePacerTest.kt.
final class FramePacerTests: XCTestCase {
    private let b: Int64 = 120_000

    func testSteadyStreamKeepsCadence() {
        var p = FramePacer(bufferUs: b)
        for i in 0..<10 {
            let pts = Int64(i) * 16_667
            XCTAssertEqual(p.schedule(ptsUs: pts, nowUs: 1_000_000 + 5_000 + pts), 1_000_000 + 5_000 + b + pts)
        }
    }

    func testGapShorterThanBufferIsHidden() {
        var p = FramePacer(bufferUs: b)
        XCTAssertEqual(p.schedule(ptsUs: 0, nowUs: 1_000_000), 1_120_000)
        for i in 1...6 {
            let pts = Int64(i) * 16_667
            XCTAssertEqual(p.schedule(ptsUs: pts, nowUs: 1_100_000 + 16_667), 1_120_000 + pts)
        }
    }

    func testStallLongerThanBufferReanchors() {
        var p = FramePacer(bufferUs: b)
        _ = p.schedule(ptsUs: 0, nowUs: 1_000_000)
        XCTAssertEqual(p.schedule(ptsUs: 16_667, nowUs: 1_316_667), 1_316_667 + b)
        XCTAssertEqual(p.schedule(ptsUs: 33_334, nowUs: 1_320_000), 1_316_667 + b + 16_667)
    }

    func testLateFirstFrameShrinksTowardsBuffer() {
        var p = FramePacer(bufferUs: b)
        XCTAssertEqual(p.schedule(ptsUs: 0, nowUs: 1_100_000), 1_220_000)
        XCTAssertEqual(p.schedule(ptsUs: 16_667, nowUs: 1_000_000 + 16_667), 1_000_000 + 16_667 + b + 100_000 - 1_000)
    }

    func testRenderTimesNeverGoBackwards() {
        var p = FramePacer(bufferUs: b)
        let t0 = p.schedule(ptsUs: 50_000, nowUs: 1_000_000)
        XCTAssertEqual(p.schedule(ptsUs: 40_000, nowUs: 1_000_100), t0 + 1)
    }
}
