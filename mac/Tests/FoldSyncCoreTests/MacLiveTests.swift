import XCTest
@testable import FoldSyncCore

final class MacLiveTests: XCTestCase {
    private let start = Date(timeIntervalSince1970: 1_000)
    private func clock(_ text: String, _ more: String...) -> [MacLiveTracker.Reading] { [.init(key: "k", app: "Clock", texts: [text] + more)] }

    func testARunningTimerIsSentOnce() {
        var t = MacLiveTracker()
        XCTAssertEqual(t.update(clock("8:31"), at: start), [])
        XCTAssertEqual(t.update(clock("8:29"), at: start + 2), [["key": .string("k"), "app": .string("Clock"), "left": .int(509)]])
        for i in 2...60 {
            let left = 511 - i * 2
            let text = "\(left / 60):" + String(format: "%02d", left % 60)
            XCTAssertEqual(t.update(clock(text), at: start + Double(i * 2)), [], text)
        }
    }

    func testPauseResumeAndAnotherTime() {
        var t = MacLiveTracker()
        _ = t.update(clock("8:31"), at: start)
        _ = t.update(clock("8:29"), at: start + 2)
        XCTAssertEqual(t.update(clock("8:29"), at: start + 4).first?["stopped"], .int(509))
        XCTAssertEqual(t.update(clock("8:29"), at: start + 6), [])
        XCTAssertEqual(t.update(clock("8:27"), at: start + 8).first?["left"], .int(507))
        XCTAssertEqual(t.update(clock("9:25"), at: start + 10).first?["left"], .int(565), "a minute added is still a timer")
    }

    func testAPausedTimerThatIsSetAnew() {
        var t = MacLiveTracker()
        _ = t.update(clock("8:31"), at: start)
        _ = t.update(clock("8:29"), at: start + 2)
        _ = t.update(clock("8:29"), at: start + 4)
        XCTAssertEqual(t.update(clock("9:29"), at: start + 6).first?["stopped"], .int(569))
        XCTAssertEqual(t.update(clock("9:29"), at: start + 8), [])
    }

    func testATimeOfDayStaysAText() {
        var t = MacLiveTracker()
        _ = t.update(clock("14:30", "Gate 5"), at: start)
        let shown: [String: JSONValue] = ["key": .string("k"), "app": .string("Clock"), "text": .string("14:30 · Gate 5")]
        XCTAssertEqual(t.update(clock("14:30", "Gate 5"), at: start + 2), [shown])
        XCTAssertEqual(t.update(clock("14:31", "Gate 5"), at: start + 8).first?["text"], .string("14:31 · Gate 5"))
        XCTAssertNil(t.update(clock("14:31", "Gate 5"), at: start + 10).first)
    }

    func testAnEndRightAfterAnotherHelloIsStillSent() {
        var t = MacLiveTracker()
        _ = t.update([.init(key: "k", app: "Print", texts: ["Page 1"])], at: start)
        t.forgetSent()
        _ = t.update([], at: start + 2)
        XCTAssertEqual(t.update([], at: start + 4), [["key": .string("k"), "end": .bool(true)]])
    }

    func testStopwatchAndEnd() {
        var t = MacLiveTracker()
        _ = t.update(clock("1:00:01", "Lap 2"), at: start)
        XCTAssertEqual(t.update(clock("1:00:03", "Lap 2"), at: start + 2),
                       [["key": .string("k"), "app": .string("Clock"), "text": .string("Lap 2"), "passed": .int(3603)]])
        XCTAssertEqual(t.update([], at: start + 4), [], "missing once")
        XCTAssertEqual(t.update([], at: start + 6), [["key": .string("k"), "end": .bool(true)]])
        XCTAssertEqual(t.update([], at: start + 8), [])
    }

    func testTextsThatKeepChangingAreHeldBack() {
        var t = MacLiveTracker()
        func read(_ text: String, _ at: Double) -> JSONValue? { t.update([.init(key: "k", app: "Print", texts: [text])], at: start + at).first?["text"] }
        XCTAssertEqual(read("1 %", 0), .string("1 %"))
        XCTAssertNil(read("2 %", 2))
        XCTAssertNil(read("3 %", 4))
        XCTAssertEqual(read("4 %", 6), .string("4 %"))
        t.forgetSent()
        XCTAssertEqual(read("4 %", 8), .string("4 %"), "a new connection")
    }

    func testOnlyClocksAreClocks() {
        XCTAssertEqual(MacLiveTracker.seconds("0:05"), 5)
        for text in ["8", "8:3", "8:61", "-1:20", "8:31 left", "1:2:3:4", "", ":30", "+1:20"] { XCTAssertNil(MacLiveTracker.seconds(text), text) }
    }
}
