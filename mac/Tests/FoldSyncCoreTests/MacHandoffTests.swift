import XCTest
@testable import FoldSyncCore

final class MacHandoffTests: XCTestCase {
    func testAcceptsOnlyWebLinksWithoutCredentials() {
        XCTAssertEqual(MacHandoffProtocol.webURL("https://example.org/article?q=fold#resume"),
                       "https://example.org/article?q=fold#resume")
        for url in ["file:///tmp/private.txt", "javascript:alert(1)", "https:///article",
                    "https://name:secret@example.org", "https://example.org/" + String(repeating: "a", count: 4096)] {
            XCTAssertNil(MacHandoffProtocol.webURL(url), url.prefix(80).description)
        }
    }

    func testMapsCompanionsAndLeavesLocalDocumentsOnMac() {
        let spotify = MacHandoffProtocol.companion(for: "com.spotify.client")
        XCTAssertEqual(spotify?.package, "com.spotify.music")
        XCTAssertEqual(spotify?.url, "https://open.spotify.com")
        XCTAssertNil(MacHandoffProtocol.companion(for: "com.apple.Notes"))
        XCTAssertNil(MacHandoffProtocol.companion(for: "com.apple.finder"))
    }
}
