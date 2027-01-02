import XCTest
@testable import FoldSyncCore

final class MacBatteryMessagesTests: XCTestCase {
    func testReport() {
        let report = MacBatteryReport(level: 55, charging: true, address: "aa-bb-cc-dd-ee-0f", mark: true)
        let message = Message.macBattery(from: "mac", report)
        XCTAssertEqual(message.t, "mac_battery")
        XCTAssertEqual(message.body, ["on": .bool(true), "level": .int(55), "charging": .bool(true),
                                      "address": .string("AA:BB:CC:DD:EE:0F"), "mark": .bool(true)])
    }

    func testOffSaysNothingElse() {
        XCTAssertEqual(Message.macBattery(from: "mac", nil).body, ["on": .bool(false)])
    }

    func testAnswer() {
        func state(_ body: [String: JSONValue]) -> MacBatteryState? {
            MacBatteryState(message: Message(t: "mac_battery_state", from: "fold", body: body))
        }
        XCTAssertEqual(state(["marked": .bool(true), "error": .null])?.marked, true)
        XCTAssertNil(state(["marked": .bool(true), "error": .null])?.error)
        XCTAssertEqual(state(["marked": .bool(false), "error": .string("shizuku")])?.error, "shizuku")
        XCTAssertNil(state(["error": .string("shizuku")]))
    }
}
