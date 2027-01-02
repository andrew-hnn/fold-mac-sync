import XCTest
@testable import FoldSyncCore

final class FilesTests: XCTestCase {
    private var base: URL!
    private var root: URL { base.appendingPathComponent("home") }

    override func setUpWithError() throws {
        base = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        for folder in ["home/Documents/Old", "home/Library", "home/.ssh", "outside"] {
            try FileManager.default.createDirectory(at: base.appendingPathComponent(folder), withIntermediateDirectories: true)
        }
        try Data("0123456789".utf8).write(to: root.appendingPathComponent("Documents/a.txt"))
        try Data("x".utf8).write(to: root.appendingPathComponent("Documents/.hidden"))
        try Data("x".utf8).write(to: root.appendingPathComponent(".ssh/id"))
        try Data("x".utf8).write(to: root.appendingPathComponent("Library/mail"))
        try Data("x".utf8).write(to: base.appendingPathComponent("outside/secret"))
        try FileManager.default.createSymbolicLink(at: root.appendingPathComponent("Documents/way-out"),
                                                   withDestinationURL: base.appendingPathComponent("outside"))
    }

    override func tearDown() { try? FileManager.default.removeItem(at: base) }

    func testListsWhatTheFinderShows() throws {
        let shelf = FileShelf(root: root)
        XCTAssertEqual(try shelf.list("").entries.map(\.name), ["Documents"])
        let (entries, more) = try shelf.list("Documents")
        XCTAssertEqual(entries.map(\.name), ["Old", "a.txt"])
        XCTAssertEqual(entries.map(\.dir), [true, false])
        XCTAssertEqual(entries.last?.size, 10)
        XCTAssertFalse(more)
    }

    func testNothingOutsideTheFolder() {
        let shelf = FileShelf(root: root)
        for path in ["..", "../outside/secret", "Documents/../../outside/secret", "Documents/way-out", "Documents/way-out/secret",
                     ".ssh/id", "Documents/.hidden", "Library", "library/mail", "/etc/hosts", "Documents//a.txt", "Documents/a.txt/b", "no"] {
            XCTAssertThrowsError(try shelf.stat(path), path) { XCTAssertEqual($0 as? FileShelf.Failure, .missing, path) }
            XCTAssertThrowsError(try shelf.read(path, at: 0, count: 1), path)
            XCTAssertThrowsError(try shelf.list(path), path)
        }
    }

    func testReadsParts() throws {
        let shelf = FileShelf(root: root)
        XCTAssertEqual(try shelf.read("Documents/a.txt", at: 0, count: 4), Data("0123".utf8))
        XCTAssertEqual(try shelf.read("Documents/a.txt", at: 8, count: 4), Data("89".utf8))
        XCTAssertEqual(try shelf.read("Documents/a.txt", at: 10, count: 4), Data())
        XCTAssertThrowsError(try shelf.read("Documents", at: 0, count: 4))
        XCTAssertThrowsError(try shelf.read("Documents/a.txt", at: -1, count: 4))
    }

    func testPagesALargeFolder() throws {
        let total = FilesProtocol.pageSize + 3
        for i in 0..<total { try Data().write(to: root.appendingPathComponent("Documents/Old/\(i)")) }
        let shelf = FileShelf(root: root)
        let first = try shelf.list("Documents/Old")
        XCTAssertEqual(first.entries.count, FilesProtocol.pageSize)
        XCTAssertTrue(first.more)
        let second = try shelf.list("Documents/Old", from: FilesProtocol.pageSize)
        XCTAssertFalse(second.more)
        XCTAssertEqual(Set((first.entries + second.entries).map(\.name)).count, total)
    }
}
