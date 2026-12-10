import XCTest
@testable import FoldSyncCore

final class VirtualDisplayPlanTests: XCTestCase {
    func testInnerScreenIsHalfSize() {
        let m = VirtualDisplayPlan.mode(1856, 2160)
        XCTAssertTrue(m.points == (928, 1080))
        XCTAssertTrue(m.pixels == (1856, 2160))
    }

    func testCoverScreenIsRaisedToTheMinimumWidth() {
        let m = VirtualDisplayPlan.mode(968, 2376)
        XCTAssertTrue(m.points == (540, 1326), "\(m.points)")
        // Same aspect within a point.
        XCTAssertEqual(Double(m.points.h) / Double(m.points.w), 2376.0 / 968.0, accuracy: 0.005)
        let l = VirtualDisplayPlan.mode(2376, 968)
        XCTAssertTrue(l.points == (1326, 540), "\(l.points)")
    }

    func testPortraitSizesShareOneDisplay() {
        let p = VirtualDisplayPlan(current: (968, 2376), others: [(1856, 2160), (2160, 1856), (968, 2376)])
        XCTAssertEqual(p.sizes.count, 2)
        XCTAssertEqual(p.modes.count, 2)
        XCTAssertTrue(p.modes[0].points == (928, 1080)) // squarest first, or macOS refuses the other
        XCTAssertTrue(p.modes[1].points == (540, 1326))
        XCTAssertTrue(p.sizes[0] == (968, 2376)) // current size first
        XCTAssertTrue(p.maxPixels == (1856, 2652), "\(p.maxPixels)")
        XCTAssertNotNil(p.mode(for: 1856, 2160))
        XCTAssertNil(p.mode(for: 2160, 1856))
        XCTAssertEqual(p.serial, VirtualDisplayPlan(current: (1856, 2160)).serial)
        XCTAssertNotEqual(p.serial, VirtualDisplayPlan(current: (2160, 1856)).serial)
    }
}
