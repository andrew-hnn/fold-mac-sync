import XCTest
@testable import FoldSyncCore

final class HandsFreeBatteryTests: XCTestCase {
    func testStepIsTheNearestTenThePhoneCanShow() {
        for (percent, step) in [(0, 0), (5, 0), (9, 0), (10, 0), (55, 5), (99, 9), (100, 9)] {
            XCTAssertEqual(HandsFreeBattery.step(percent: percent), step, "\(percent) %")
        }
    }

    func testOutOfRangeLevelsStayInRange() {
        XCTAssertEqual(HandsFreeBattery.step(percent: -1), 0)
        XCTAssertEqual(HandsFreeBattery.step(percent: 120), 9)
    }

    func testCommands() {
        XCTAssertEqual(HandsFreeBattery.identify, "AT+XAPL=0000-0000-0100,2")
        XCTAssertEqual(HandsFreeBattery.report(percent: 55), "AT+IPHONEACCEV=1,1,5")
    }
}
