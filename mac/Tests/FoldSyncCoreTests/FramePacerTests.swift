import XCTest
@testable import FoldSyncCore

// Same cases as FramePacerTest.kt.
final class FramePacerTests: XCTestCase {
    private let frame: Int64 = 16_667

    /// The measured trace: 60 fps, frames 5 ms after their pts, and once a second the next `gap`
    /// frames held and delivered together with the one after them.
    private func run(_ p: inout FramePacer, seconds: Int, gapFrames: (Int) -> Int) -> [Int64] {
        let n = seconds * 60
        var shows = [Int64](repeating: 0, count: n)
        var i = 0
        while i < n {
            let g = i % 60 == 30 ? gapFrames(i / 60) : 0
            let release = 1_000_000 + Int64(i + g) * frame + 5_000
            for k in 0...g where i + k < n { shows[i + k] = p.schedule(ptsUs: Int64(i + k) * frame, nowUs: release) }
            i += g + 1
        }
        return shows
    }

    private func gaps(_ s: [Int64], from: Int) -> [Int64] { (from + 1..<s.count).map { s[$0] - s[$0 - 1] } }

    func testSteadyStreamKeepsCadenceAndShrinksToMargin() {
        var p = FramePacer(startBufferUs: 120_000)
        let s = run(&p, seconds: 10) { _ in 0 }
        XCTAssertEqual(s[0], 1_125_000)
        XCTAssertTrue(gaps(s, from: 0).allSatisfy { (15_000...18_000).contains($0) })
        XCTAssertEqual(s[599], 1_000_000 + 599 * frame + 5_000 + 8_000)
    }

    func testMeasured100msGapsAreHidden() {
        var p = FramePacer(startBufferUs: 120_000)
        let s = run(&p, seconds: 20) { _ in 6 }
        let g = gaps(s, from: 0)
        XCTAssertTrue(g.allSatisfy { (15_000...18_000).contains($0) }, "show gaps \(g.min()!)..\(g.max()!)")
        let delay = s[1199] - (1_000_000 + 1199 * frame + 5_000)
        XCTAssertTrue((100_000...130_000).contains(delay), "delay \(delay)")
    }

    func testGapLongerThanTheDelayStretchesOnceThenIsHidden() {
        var p = FramePacer(startBufferUs: 60_000)
        let s = run(&p, seconds: 12) { _ in 9 }
        let g = gaps(s, from: 0)
        XCTAssertLessThanOrEqual(g.max()!, 115_000)
        XCTAssertLessThanOrEqual(g.filter { $0 > 20_000 }.count, 2)
        XCTAssertTrue(gaps(s, from: 240).allSatisfy { (15_000...18_000).contains($0) })
        XCTAssertTrue(g.allSatisfy { $0 >= 15_000 })
    }

    func testDelayNeverExceedsMax() {
        var p = FramePacer(startBufferUs: 120_000, maxUs: 150_000)
        let s = run(&p, seconds: 12) { _ in 14 }
        let delay = s[700] - (1_000_000 + 700 * frame + 5_000)
        XCTAssertLessThanOrEqual(delay, 150_000 + 18_000, "delay \(delay)")
    }

    func testShowTimesNeverGoBackwards() {
        var p = FramePacer(startBufferUs: 120_000)
        let t0 = p.schedule(ptsUs: 50_000, nowUs: 1_000_000)
        XCTAssertEqual(p.schedule(ptsUs: 40_000, nowUs: 1_000_100), t0 + 1)
    }
}
