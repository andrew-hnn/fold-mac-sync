import XCTest
@testable import FoldSyncCore

final class UniversalControlTests: XCTestCase {
    // Built-in display at the origin, an external one to its left, 1:1 points.
    private let main = CGRect(x: 0, y: 0, width: 1512, height: 982)
    private let external = CGRect(x: -1920, y: -100, width: 1920, height: 1080)

    func testPendingEdgeRequestRequiresTheOriginalEdgeBeforeItsDeadline() {
        let screen = CGRect(x: 0, y: 0, width: 1512, height: 982)
        let request = ControlEdgeRequest(display: screen, side: .right, now: 100)
        XCTAssertTrue(request.matches(display: screen, side: .right, now: 101))
        XCTAssertFalse(request.matches(display: nil, side: .right, now: 101))
        XCTAssertFalse(request.matches(display: screen.offsetBy(dx: 1512, dy: 0), side: .right, now: 101))
        XCTAssertFalse(request.matches(display: screen, side: .left, now: 101))
        XCTAssertFalse(request.matches(display: screen, side: .right, now: 100 + ScreenProto.listenTimeout))
    }

    func testPointerPayloadRoundTripMatchesAndroid() {
        let p = ControlPointer(buttons: 1, x: 0.25, y: 1)
        // Same bytes as Android ScreenProtoTest.pointerPayload.
        XCTAssertEqual(p.payload.map { String(format: "%02x", $0) }.joined(), "013e8000003f800000")
        XCTAssertEqual(ControlPointer(payload: p.payload), p)
        XCTAssertNil(ControlPointer(payload: Data([1, 2, 3])))
    }

    func testEdgeHitOuterEdgeOnly() {
        let displays = [main, external]
        // Right edge of the built-in display: nothing beyond it.
        let hit = ControlGeometry.edgeHit(CGPoint(x: 1511, y: 491), displays: displays, side: .right)
        XCTAssertEqual(hit?.display, main)
        XCTAssertEqual(hit?.fraction ?? -1, 491.0 / 981, accuracy: 1e-9)
        // Left edge of the built-in display continues onto the external one: not an edge.
        XCTAssertNil(ControlGeometry.edgeHit(CGPoint(x: 0, y: 400), displays: displays, side: .left))
        // The external display's left edge is.
        XCTAssertEqual(ControlGeometry.edgeHit(CGPoint(x: -1920, y: 400), displays: displays, side: .left)?.display, external)
        // Not at the edge.
        XCTAssertNil(ControlGeometry.edgeHit(CGPoint(x: 1400, y: 491), displays: displays, side: .right))
        // Top of the built-in display where the external one is not above it.
        XCTAssertEqual(ControlGeometry.edgeHit(CGPoint(x: 700, y: 0), displays: displays, side: .above)?.fraction ?? -1,
                       700.0 / 1511, accuracy: 1e-9)
        XCTAssertNotNil(ControlGeometry.edgeHit(CGPoint(x: 700, y: 981.5), displays: displays, side: .below))
    }

    func testEdgePointIsInsideTheDisplay() {
        let p = ControlGeometry.edgePoint(display: main, side: .right, fraction: 0.5)
        XCTAssertEqual(p.x, 1510)
        XCTAssertEqual(p.y, 490.5)
        XCTAssertNotNil(ControlGeometry.edgeHit(CGPoint(x: p.x + 1, y: p.y), displays: [main], side: .right))
    }

    func testAutomaticPlacementUsesEitherHorizontalOuterEdge() {
        let displays = [main, external]
        let left = CGPoint(x: -1920, y: 400)
        let right = CGPoint(x: 1511, y: 400)
        let top = CGPoint(x: 700, y: 0)

        XCTAssertEqual(ControlGeometry.edgeHit(left, displays: displays, placement: nil)?.side, .left)
        XCTAssertEqual(ControlGeometry.edgeHit(right, displays: displays, placement: nil)?.side, .right)
        XCTAssertNil(ControlGeometry.edgeHit(CGPoint(x: 0, y: 400), displays: displays, placement: nil))
        XCTAssertNil(ControlGeometry.edgeHit(top, displays: displays, placement: nil))
        XCTAssertNil(ControlGeometry.edgeHit(left, displays: displays, placement: .right))
        XCTAssertEqual(ControlGeometry.edgeHit(top, displays: displays, placement: .above)?.side, .above)
    }

    func testPushNeedsThresholdAndNoButton() {
        var push = EdgePush(threshold: 24)
        XCTAssertFalse(push.feed(atEdge: true, towards: 10, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: true, towards: 10, buttonHeld: false))
        XCTAssertTrue(push.feed(atEdge: true, towards: 10, buttonHeld: false))
        // Starts over; moving away or a held button resets it.
        XCTAssertFalse(push.feed(atEdge: true, towards: 20, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: true, towards: -1, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: true, towards: 20, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: true, towards: 20, buttonHeld: true))
        XCTAssertFalse(push.feed(atEdge: true, towards: 20, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: false, towards: 20, buttonHeld: false))
        XCTAssertEqual(push.pushed, 0)
        // A purely vertical move along the edge keeps the push.
        XCTAssertFalse(push.feed(atEdge: true, towards: 20, buttonHeld: false))
        XCTAssertFalse(push.feed(atEdge: true, towards: 0, buttonHeld: false))
        XCTAssertTrue(push.feed(atEdge: true, towards: 5, buttonHeld: false))
    }

    func testTrackerEntersMovesAndLeaves() {
        var t = ControlTracker(side: .right, width: 1001, height: 2001, scale: ControlTracker.scale(dpi: 320))
        XCTAssertEqual(t.scale, 2)
        t.enter(fraction: 0.5)
        XCTAssertEqual(t.x, 0)
        XCTAssertEqual(t.y, 1000)
        XCTAssertNil(t.move(dx: 100, dy: -50))
        XCTAssertEqual(t.x, 200)
        XCTAssertEqual(t.y, 900)
        XCTAssertEqual(t.pointer(buttons: 1), ControlPointer(buttons: 1, x: 0.2, y: 0.45))
        // Clamped at the far edges.
        XCTAssertNil(t.move(dx: 10_000, dy: 10_000))
        XCTAssertEqual(t.x, 1000)
        XCTAssertEqual(t.y, 2000)
        // Back across the edge facing the Mac.
        XCTAssertNil(t.move(dx: -499, dy: -1000))
        XCTAssertEqual(t.x, 2)
        let back = t.move(dx: -2, dy: 0)
        XCTAssertEqual(back ?? -1, 0, accuracy: 1e-9)
        XCTAssertEqual(t.x, 2, "a move that leaves doesn't move the Fold pointer")
    }

    func testTrackerOtherSidesAndResize() {
        var left = ControlTracker(side: .left, width: 101, height: 101, scale: 1)
        left.enter(fraction: 0.25)
        XCTAssertEqual(left.x, 100)
        XCTAssertEqual(left.y, 25)
        XCTAssertNotNil(left.move(dx: 1, dy: 0))

        var above = ControlTracker(side: .above, width: 101, height: 101, scale: 1)
        above.enter(fraction: 1)
        XCTAssertEqual(above.x, 100)
        XCTAssertEqual(above.y, 100)
        XCTAssertNil(above.move(dx: 0, dy: -10))
        XCTAssertEqual(above.move(dx: 0, dy: 11) ?? -1, 1, accuracy: 1e-9)

        var below = ControlTracker(side: .below, width: 101, height: 101, scale: 1)
        below.enter(fraction: 0)
        XCTAssertEqual(below.y, 0)
        XCTAssertNotNil(below.move(dx: 0, dy: -1))

        var t = ControlTracker(side: .right, width: 101, height: 201, scale: 1)
        t.enter(fraction: 0.5)
        _ = t.move(dx: 50, dy: 0)
        t.resize(width: 201, height: 101)
        XCTAssertEqual(t.x, 100)
        XCTAssertEqual(t.y, 50)
    }

    func testRestoresLastFoldPositionAfterDisplaySizeChanges() {
        var before = ControlTracker(side: .right, width: 101, height: 201, scale: 1)
        before.enter(fraction: 0.25)
        _ = before.move(dx: 20, dy: 10)

        var after = ControlTracker(side: .right, width: 201, height: 101, scale: 1)
        after.restore(position: before.position)

        XCTAssertEqual(after.x, 40)
        XCTAssertEqual(after.y, 30)
        XCTAssertEqual(after.pointer(buttons: 0), before.pointer(buttons: 0))
    }

    func testSideTowards() {
        XCTAssertEqual(ControlSide.right.towards(dx: 3, dy: 9), 3)
        XCTAssertEqual(ControlSide.left.towards(dx: 3, dy: 9), -3)
        XCTAssertEqual(ControlSide.above.towards(dx: 3, dy: 9), -9)
        XCTAssertEqual(ControlSide.below.towards(dx: 3, dy: 9), 9)
    }

    func testControlMovePayloadMatchesTheFold() {
        let m = ControlMove(buttons: 1, dx: -3.5, dy: 12, side: .right)
        XCTAssertEqual([UInt8](m.payload), [1, 0xC0, 0x60, 0, 0, 0x41, 0x40, 0, 0, 1])
        XCTAssertEqual(ControlMove(buttons: 0, dx: 0, dy: 0, side: .below).payload.last, 3)
    }

    func testExitFraction() {
        XCTAssertEqual(ControlMove.exitFraction(Data([0x3F, 0, 0, 0])), 0.5)
        XCTAssertEqual(ControlMove.exitFraction(Data([0x40, 0, 0, 0])), 1) // 2.0, clamped
        XCTAssertNil(ControlMove.exitFraction(Data([0x3F])))
    }

    func testTrackStaysOnTheFold() {
        var t = ControlTracker(side: .right, width: 100, height: 200, scale: 2)
        t.enter(fraction: 0.5)
        let d = t.track(dx: -10, dy: 3)
        XCTAssertEqual(d.dx, -20)
        XCTAssertEqual(d.dy, 6)
        XCTAssertEqual(t.x, 0) // clamped at the Mac-facing edge, no exit
    }
}
