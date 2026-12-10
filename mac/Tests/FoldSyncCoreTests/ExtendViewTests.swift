import XCTest
@testable import FoldSyncCore

final class ExtendViewTests: XCTestCase {
    func testCodec() {
        XCTAssertEqual(ExtendView(payload: ExtendView.mirror.payload), .mirror)
        XCTAssertEqual(ExtendView(payload: Data(#"{"view":"extend"}"#.utf8)), .extend)
        XCTAssertNil(ExtendView(payload: Data(#"{"view":"tv"}"#.utf8)))
        XCTAssertNil(ExtendView(payload: Data("x".utf8)))
        XCTAssertEqual(ExtendView(json: ["w": 1, "view": "mirror"]), .mirror)
        XCTAssertEqual(ScreenProto.FrameType(rawValue: 0x03), .view)
    }

    func testLetterboxLandscapeMacOnPortraitCover() {
        // 1710x1112 Mac screen on the 968x2376 cover screen: full width, centred vertically.
        let b = Letterbox(source: (1710, 1112), frame: (968, 2376))
        XCTAssertEqual(b.x, 0, accuracy: 1e-9)
        XCTAssertEqual(b.w, 1, accuracy: 1e-9)
        XCTAssertEqual(b.h, (968.0 / 1710 * 1112) / 2376, accuracy: 1e-9)
        XCTAssertEqual(b.y, (1 - b.h) / 2, accuracy: 1e-9)
        let mid = b.toSource(0.5, 0.5)
        XCTAssertEqual(mid.x, 0.5, accuracy: 1e-9)
        XCTAssertEqual(mid.y, 0.5, accuracy: 1e-9)
        XCTAssertEqual(b.toSource(0.2, 0.01).y, 0) // tap in the black bar clamps to the edge
        XCTAssertEqual(b.toSource(1, b.y + b.h).y, 1, accuracy: 1e-9)
    }

    func testLetterboxPillarbox() {
        let b = Letterbox(source: (1000, 1000), frame: (2160, 1856))
        XCTAssertEqual(b.y, 0, accuracy: 1e-9)
        XCTAssertEqual(b.w, 1856.0 / 2160, accuracy: 1e-9)
        XCTAssertEqual(b.toSource(b.x, 0).x, 0, accuracy: 1e-9)
        XCTAssertEqual(Letterbox.full.toSource(0.3, 0.7).x, 0.3, accuracy: 1e-9)
    }
}

final class AppModeMessageTests: XCTestCase {
    func testScreenStartCarriesNotificationKey() {
        let m = Message.screenStart(from: "mac", sid: "s", mode: .app, salt: Data(count: 16), port: 1234, addrs: ["10.0.0.2"],
                                    notifKey: "0|com.google.android.gm|1|null|10123", pkg: "com.google.android.gm")
        XCTAssertEqual(m.string("mode"), "app")
        XCTAssertEqual(m.string("notif_key"), "0|com.google.android.gm|1|null|10123")
        XCTAssertEqual(m.string("pkg"), "com.google.android.gm")
        let plain = Message.screenStart(from: "mac", sid: "s", mode: .mirror, salt: Data(count: 16), port: 1, addrs: [])
        XCTAssertNil(plain.string("notif_key"))
    }
}
