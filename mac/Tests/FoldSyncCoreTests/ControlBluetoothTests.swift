import CryptoKit
import XCTest
@testable import FoldSyncCore

final class ControlBluetoothTests: XCTestCase {
    // Same vector as the Android ScreenProtoTest.bleKey (from Python HKDF).
    func testBleKeyMatchesAndroid() {
        let k = ScreenProto.bleKey(sessionKey: SymmetricKey(data: Data((0..<32).map { UInt8($0) })))
        let hex = k.withUnsafeBytes { Data($0) }.map { String(format: "%02x", $0) }.joined()
        XCTAssertEqual(hex, "9c9c23324ec315a19a1f6803fb9efd50d4d54d3a45e592ac1027739706a10ae2")
    }

    func testQueueCollapsesPointerMovesWithSameButtons() {
        var q = ControlFrameQueue()
        q.push(.pointer, ControlPointer(buttons: 0, x: 0.1, y: 0.1).payload)
        q.push(.pointer, ControlPointer(buttons: 0, x: 0.2, y: 0.2).payload)
        q.push(.pointer, ControlPointer(buttons: 1, x: 0.2, y: 0.2).payload) // press: kept
        q.push(.pointer, ControlPointer(buttons: 1, x: 0.3, y: 0.3).payload)
        q.push(.hidReport, Data(count: 8))
        q.push(.pointer, ControlPointer(buttons: 1, x: 0.4, y: 0.4).payload) // after a key: kept
        XCTAssertEqual(q.frames.map(\.type), [.pointer, .pointer, .hidReport, .pointer])
        XCTAssertEqual(ControlPointer(payload: q.frames[0].payload), ControlPointer(buttons: 0, x: 0.2, y: 0.2))
        XCTAssertEqual(ControlPointer(payload: q.frames[1].payload), ControlPointer(buttons: 1, x: 0.3, y: 0.3))
        XCTAssertEqual(q.pop()?.type, .pointer)
        XCTAssertEqual(q.frames.count, 3)
    }

    func testQueueAddsUpScrolls() {
        var q = ControlFrameQueue()
        q.push(.scroll, ScrollEvent(x: 0.1, y: 0.1, dx: 0, dy: 1).payload)
        q.push(.scroll, ScrollEvent(x: 0.2, y: 0.2, dx: 0.5, dy: 2).payload)
        XCTAssertEqual(q.frames.count, 1)
        XCTAssertEqual(ScrollEvent(payload: q.frames[0].payload), ScrollEvent(x: 0.2, y: 0.2, dx: 0.5, dy: 3))
    }

    func testLinkQuality() {
        var q = ControlLinkQuality()
        XCTAssertFalse(q.feed(rtt: 0.01))
        XCTAssertFalse(q.feed(rtt: 0.2)) // one slow round trip is noise
        XCTAssertFalse(q.feed(rtt: 0.01))
        XCTAssertTrue(q.feed(rtt: 0.2)) // two of the last four
        var fresh = ControlLinkQuality()
        XCTAssertTrue(fresh.feed(rtt: 0.6)) // or one very slow one
    }
}
