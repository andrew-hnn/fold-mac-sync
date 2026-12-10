import XCTest
@testable import FoldSyncCore

final class HandoffTests: XCTestCase {
    private func msg(_ t: String, _ body: [String: JSONValue]) -> Message {
        Message(t: t, from: "fold", body: body)
    }

    func testHandoffUpdateParsing() {
        XCTAssertEqual(HandoffUpdate(message: msg("handoff", ["pkg": .null])), .nothingOpen)
        XCTAssertEqual(HandoffUpdate(message: msg("handoff", [:])), .nothingOpen)
        XCTAssertNil(HandoffUpdate(message: msg("handoff", ["pkg": .int(3)])))
        XCTAssertNil(HandoffUpdate(message: msg("clip", ["pkg": .null])))
        let open = HandoffUpdate(message: msg("handoff", [
            "pkg": .string("com.x"), "app": .string("X"), "link": .string("https://x.com/1"), "icon": .string("aWNvbg=="),
        ]))
        XCTAssertEqual(open, .open(HandoffInfo(pkg: "com.x", app: "X", link: "https://x.com/1", icon: Data("icon".utf8))))
        XCTAssertEqual(HandoffUpdate(message: msg("handoff", ["pkg": .string("com.y")])),
                       .open(HandoffInfo(pkg: "com.y", app: "com.y")))
    }

    func testTargetParsing() {
        let t = HandoffTarget(message: msg("handoff_target", [
            "pkg": .string("com.google.android.youtube"), "live": .bool(true),
            "media": .object(["title": .string("Big Buck Bunny"), "artist": .string("Blender")]),
            "web": .array([.string("youtu.be"), .string("youtube.com")]),
        ]))
        XCTAssertEqual(t?.mediaTitle, "Big Buck Bunny")
        XCTAssertEqual(t?.mediaArtist, "Blender")
        XCTAssertEqual(t?.web, ["youtu.be", "youtube.com"])
        XCTAssertNil(HandoffTarget(message: msg("handoff_target", [:])))
    }

    func testOpenMessage() {
        let m = Message.handoffOpen(from: "mac", pkg: "com.x")
        XCTAssertEqual(m.t, "handoff_open")
        XCTAssertEqual(m.string("pkg"), "com.x")
    }

    private let none: (String) -> Bool = { _ in false }

    func testBrowserURLWins() {
        let info = HandoffInfo(pkg: "com.chrome.canary", app: "Chrome Canary")
        let target = HandoffTarget(pkg: "com.chrome.canary", url: "https://en.wikipedia.org/wiki/Handover")
        XCTAssertEqual(HandoffResolver.resolve(info: info, target: target, installed: none),
                       .open(URL(string: "https://en.wikipedia.org/wiki/Handover")!))
    }

    func testDeepLinkWithoutTarget() {
        let info = HandoffInfo(pkg: "com.reddit.frontpage", app: "Reddit", link: "https://www.reddit.com/r/x/comments/1")
        XCTAssertEqual(HandoffResolver.resolve(info: info, target: nil, installed: none),
                       .open(URL(string: "https://www.reddit.com/r/x/comments/1")!))
    }

    func testPlaces() {
        let info = HandoffInfo(pkg: "com.google.android.apps.maps", app: "Maps", link: "geo:0,0?q=Hoan+Kiem+Lake,Hanoi")
        XCTAssertEqual(HandoffResolver.resolve(info: info, target: nil, installed: none),
                       .open(URL(string: "https://www.google.com/maps/search/?api=1&query=Hoan%20Kiem%20Lake,Hanoi")!))
        let target = HandoffTarget(pkg: info.pkg, place: "Hoàn Kiếm Lake")
        guard case .open(let u) = HandoffResolver.resolve(info: info, target: target, installed: none) else {
            return XCTFail("expected open")
        }
        XCTAssertTrue(u.absoluteString.hasPrefix("https://www.google.com/maps/search/?api=1&query=Ho%C3%A0n"))
        XCTAssertEqual(HandoffResolver.geoQuery("geo:21.03,105.85"), "21.03,105.85")
        XCTAssertNil(HandoffResolver.geoQuery("geo:0,0"))
    }

    func testMediaSearch() {
        let info = HandoffInfo(pkg: "com.google.android.youtube", app: "YouTube")
        let target = HandoffTarget(pkg: info.pkg, mediaTitle: "Big Buck Bunny & friends", mediaArtist: "Blender")
        XCTAssertEqual(HandoffResolver.resolve(info: info, target: target, installed: none),
                       .open(URL(string: "https://www.youtube.com/results?search_query=Big%20Buck%20Bunny%20%26%20friends%20Blender")!))
    }

    func testMacAppThenSiteThenDomains() {
        let zalo = HandoffInfo(pkg: "com.zing.zalo", app: "Zalo")
        XCTAssertEqual(HandoffResolver.resolve(info: zalo, target: nil, installed: { $0 == "com.vng.zalo" }),
                       .launchApp("com.vng.zalo"))
        XCTAssertEqual(HandoffResolver.resolve(info: zalo, target: nil, installed: none),
                       .open(URL(string: "https://chat.zalo.me")!))
        let other = HandoffInfo(pkg: "com.example.app", app: "Example")
        XCTAssertEqual(HandoffResolver.resolve(info: other, target: HandoffTarget(pkg: other.pkg, web: ["example.com"]),
                                               installed: none),
                       .open(URL(string: "https://example.com")!))
        XCTAssertEqual(HandoffResolver.resolve(info: other, target: nil, installed: none), .nothing)
    }

    func testNonWebLinksAreNotOpened() {
        let info = HandoffInfo(pkg: "com.example.app", app: "Example", link: "javascript:alert(1)")
        XCTAssertEqual(HandoffResolver.resolve(info: info, target: nil, installed: none), .nothing)
        XCTAssertEqual(HandoffResolver.resolve(info: HandoffInfo(pkg: "a", app: "a", link: "mailto:x@y.z"), target: nil,
                                               installed: none),
                       .open(URL(string: "mailto:x@y.z")!))
    }
}
