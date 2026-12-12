import CryptoKit
import XCTest
@testable import FoldSyncCore

final class TransferTests: XCTestCase {
    func testTransferKeyMatchesAndroid() {
        let direction = SessionKeys(pairKey: Data(0..<32)).foldToMac
        let key = TransferProtocol.key(direction, id: "12345678-1234-4321-8000-123456789abc")
        let hex = key.withUnsafeBytes { $0.map { String(format: "%02x", $0) }.joined() }
        XCTAssertEqual(hex, "6003fe1eebff4ece1958c55fd804e4c9db78ec09145d5d8d9f72b6f6bc46ffbd")
    }

    func testClipboardImageMetadata() throws {
        let payload = Data(#"{"purpose":"clipboard","name":"Clipboard.png","mime":"image/png","length":100}"#.utf8)
        let metadata = try JSONDecoder().decode(TransferProtocol.Metadata.self, from: payload)
        XCTAssertTrue(metadata.isValid)
        XCTAssertEqual(try JSONDecoder().decode(TransferProtocol.Metadata.self,
                                                from: JSONEncoder().encode(metadata)), metadata)
        XCTAssertFalse(TransferProtocol.Metadata(purpose: .clipboard, name: "Clipboard.txt",
                                                 mime: "text/plain", length: 100).isValid)
    }

    func testFileBoundsAndPathValidation() {
        for name in [".", "..", "../outside", "dir\\outside", "file\n.txt"] {
            XCTAssertFalse(TransferProtocol.Metadata(purpose: .file, name: name,
                                                     mime: "text/plain", length: 100).isValid)
        }
        for length in [-1, TransferProtocol.Purpose.file.maxLength + 1] {
            XCTAssertFalse(TransferProtocol.Metadata(purpose: .file, name: "ok.txt",
                                                     mime: "text/plain", length: length).isValid)
        }
        XCTAssertTrue(TransferProtocol.Metadata(purpose: .file, name: "empty.txt",
                                                mime: "text/plain", length: 0).isValid)
        XCTAssertTrue(TransferProtocol.Metadata(purpose: .fileClipboard, name: "note.txt",
                                                mime: "text/plain", length: 12).isValid)
        XCTAssertFalse(TransferProtocol.Metadata(purpose: .fileClipboard, name: "../note.txt",
                                                 mime: "text/plain", length: 12).isValid)
    }
}
