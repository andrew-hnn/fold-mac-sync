import CryptoKit
import Foundation

/// The Mac's files in Android's Files app. See docs/protocol.md, "The Mac's files".
public enum FilesProtocol {
    /// Mac -> Fold after hello and on a change: `{"on": bool}`.
    public static let state = "files_state"
    /// Fold -> Mac: `{"id": "<uuid>"}`.
    public static let open = "files_open"
    /// Mac -> Fold: `{"id": "<uuid>", "request": "<uuid>", "port": n, "addrs": [...]}`.
    public static let offer = "files_offer"
    /// The most of a file in one answer.
    public static let chunkSize = 256 * 1024
    public static let pageSize = 400
    /// A connection nobody asks anything over ends.
    public static let idleTimeout: TimeInterval = 120

    public static func key(_ directionKey: SymmetricKey, id: String) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: directionKey,
                               salt: Data(("foldsync-files-v1:" + id).utf8),
                               info: Data("files".utf8), outputByteCount: 32)
    }

    public struct Request: Codable, Equatable, Sendable {
        /// "list", "stat" or "read"
        public var op: String
        /// From the shared folder, parts joined with "/". Empty for the folder itself.
        public var path: String
        /// list: entries to skip. read: where to start, in bytes.
        public var at: Int64?
        public var count: Int?
        /// read: what the file was when the Fold opened it, so that it never gets parts of two.
        public var size: Int64?
        public var modified: Int64?

        public init(op: String, path: String, at: Int64? = nil, count: Int? = nil, size: Int64? = nil, modified: Int64? = nil) {
            self.op = op
            self.path = path
            self.at = at
            self.count = count
            self.size = size
            self.modified = modified
        }
    }

    public struct Entry: Codable, Equatable, Sendable {
        public var name: String
        public var dir: Bool
        public var size: Int64
        /// Milliseconds since 1970.
        public var modified: Int64
    }

    public struct Reply: Codable, Equatable, Sendable {
        public var entries: [Entry]?
        /// More entries follow this page.
        public var more: Bool?
        /// "missing", "denied", "changed", "waiting" or "failed"
        public var error: String?

        public init(entries: [Entry]? = nil, more: Bool? = nil, error: String? = nil) {
            self.entries = entries
            self.more = more
            self.error = error
        }
    }
}

/// Reads below one folder and nowhere else: no hidden files, no links, nothing in `closed`. Not thread-safe.
public final class FileShelf {
    public enum Failure: String, Error { case missing, denied, changed, waiting, failed }

    private let root: URL
    private let closed: Set<String>
    private var handle: (path: String, size: Int64?, modified: Int64?, file: FileHandle)?
    /// The folder being paged through, so that its pages belong together.
    private var listing: (path: String, entries: [FilesProtocol.Entry])?
    private static let keys: Set<URLResourceKey> = [
        .isDirectoryKey, .isRegularFileKey, .isSymbolicLinkKey, .isHiddenKey, .fileSizeKey, .contentModificationDateKey,
    ]

    /// `closed`: names directly in `root` that stay out.
    public init(root: URL, closed: Set<String> = ["Library"]) {
        self.root = root
        self.closed = closed
    }

    deinit { try? handle?.file.close() }

    public func list(_ path: String, from: Int = 0) throws -> (entries: [FilesProtocol.Entry], more: Bool) {
        if from == 0 || listing?.path != path {
            let (url, entry) = try resolve(path)
            guard entry.dir else { throw Failure.missing }
            let found = try Self.asking {
                try FileManager.default.contentsOfDirectory(at: url, includingPropertiesForKeys: Array(Self.keys), options: [])
            }
            let entries = found.compactMap { child -> FilesProtocol.Entry? in
                if path.isEmpty, isClosed(child.lastPathComponent) { return nil }
                return try? Self.entry(child)
            }
            listing = (path, entries.sorted { $0.name < $1.name })
        }
        let all = listing?.entries ?? []
        guard from >= 0, from <= all.count else { return ([], false) }
        let end = min(all.count, from + FilesProtocol.pageSize)
        defer { if end == all.count { listing = nil } }
        return (Array(all[from..<end]), end < all.count)
    }

    public func stat(_ path: String) throws -> FilesProtocol.Entry {
        try resolve(path).entry
    }

    /// Up to `count` bytes, fewer only at the end of the file.
    /// `size` and `modified` name the version wanted. An open one is read on, even if the file was replaced since.
    public func read(_ path: String, at: Int64, count: Int, size: Int64? = nil, modified: Int64? = nil) throws -> Data {
        guard at >= 0, count > 0 else { throw Failure.failed }
        if handle?.path != path || handle?.size != size || handle?.modified != modified {
            try? handle?.file.close()
            handle = nil
            let (url, entry) = try resolve(path)
            guard !entry.dir else { throw Failure.missing }
            if let size, size != entry.size { throw Failure.changed }
            if let modified, modified != entry.modified { throw Failure.changed }
            // Opening a file that is only in iCloud would wait for all of it.
            let cloud = try? url.resourceValues(forKeys: [.isUbiquitousItemKey, .ubiquitousItemDownloadingStatusKey])
            if cloud?.isUbiquitousItem == true, cloud?.ubiquitousItemDownloadingStatus == .notDownloaded {
                try? FileManager.default.startDownloadingUbiquitousItem(at: url)
                throw Failure.waiting
            }
            handle = (path, size, modified, try Self.asking { try FileHandle(forReadingFrom: url) })
        }
        guard let file = handle?.file else { throw Failure.failed }
        do {
            try file.seek(toOffset: UInt64(at))
            return try file.read(upToCount: min(count, FilesProtocol.chunkSize)) ?? Data()
        } catch {
            try? file.close()
            handle = nil
            throw Failure.failed
        }
    }

    /// Takes one part after the other, so that no part can be a link out of the folder.
    private func resolve(_ path: String) throws -> (url: URL, entry: FilesProtocol.Entry) {
        var url = root
        var entry = FilesProtocol.Entry(name: root.lastPathComponent, dir: true, size: 0, modified: 0)
        guard !path.isEmpty else { return (url, entry) }
        // By scalar: a "/" with a combining mark after it is one Character, but still a "/" to the disk.
        let parts = path.unicodeScalars.split(separator: "/", omittingEmptySubsequences: false)
            .map { String(String.UnicodeScalarView($0)) }
        for (index, part) in parts.enumerated() {
            guard !part.isEmpty, part.unicodeScalars.first != ".", !part.contains("\0"), entry.dir,
                  index > 0 || !isClosed(part) else { throw Failure.missing }
            url.appendPathComponent(part)
            entry = try Self.entry(url)
        }
        return (url, entry)
    }

    /// The Mac's disk usually doesn't tell capitals apart.
    private func isClosed(_ name: String) -> Bool {
        closed.contains { $0.compare(name, options: .caseInsensitive) == .orderedSame }
    }

    private static func entry(_ url: URL) throws -> FilesProtocol.Entry {
        // A URL keeps the values it was asked for before.
        var fresh = url
        fresh.removeAllCachedResourceValues()
        let v = try asking { try fresh.resourceValues(forKeys: keys) }
        let name = url.lastPathComponent
        guard v.isSymbolicLink != true, v.isHidden != true, !name.hasPrefix("."),
              v.isDirectory == true || v.isRegularFile == true else { throw Failure.missing }
        return .init(name: name, dir: v.isDirectory == true, size: Int64(v.fileSize ?? 0),
                     modified: Int64((v.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000))
    }

    /// macOS answers "no permission" for the folders it asks the user about.
    private static func asking<T>(_ body: () throws -> T) throws -> T {
        do { return try body() } catch let error as NSError {
            let posix = (error.userInfo[NSUnderlyingErrorKey] as? NSError) ?? error
            if error.code == NSFileReadNoPermissionError || (posix.domain == NSPOSIXErrorDomain && [EPERM, EACCES].contains(Int32(posix.code))) {
                throw Failure.denied
            }
            if error.code == NSFileReadNoSuchFileError || error.code == NSFileNoSuchFileError { throw Failure.missing }
            throw Failure.failed
        }
    }
}
