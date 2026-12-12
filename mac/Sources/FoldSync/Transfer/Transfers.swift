import AppKit
import Darwin
import FoldSyncCore
import ImageIO
import Network
import UniformTypeIdentifiers

@MainActor
final class Transfers: ObservableObject {
    typealias Purpose = TransferProtocol.Purpose
    typealias Metadata = TransferProtocol.Metadata
    typealias Source = TransferStream.Source

    @Published private(set) var received: [URL] = []
    @Published private(set) var active = false
    @Published private(set) var status: String?
    var send: ((Message) -> Bool)?
    var codec: (() -> MessageCodec?)?
    var canPublishClip: (() -> Bool)?
    var deviceId = ""
    private var clipboardChangeCount = 0
    private var clipboardGeneration = 0
    private var listener: NWListener?
    private var link: ScreenLink?
    private var id: String?
    private var requestId: String?
    private var purpose: Purpose?
    private var source: Source?
    private var queue: [Source] = []
    private(set) var supported = false
    private(set) var fileClipboardSupported = false

    private func isClipboard(_ purpose: Purpose) -> Bool {
        purpose == .clipboard || purpose == .fileClipboard
    }

    func setSupported(_ supported: Bool) {
        self.supported = supported
        if !supported {
            fileClipboardSupported = false
            cancelAll()
        }
    }

    func setFileClipboardSupported(_ supported: Bool) {
        fileClipboardSupported = supported
    }

    func addFile(_ url: URL, temporaryDirectory: URL? = nil, purpose: Purpose = .file) {
        guard purpose != .fileClipboard || fileClipboardSupported else { return }
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey, .contentTypeKey])
        guard values?.isRegularFile == true, values?.isSymbolicLink != true, let size = values?.fileSize else {
            if let temporaryDirectory { try? FileManager.default.removeItem(at: temporaryDirectory) }
            status = "Choose a regular file"
            return
        }
        enqueue(Source(url: url, metadata: Metadata(purpose: purpose, name: url.lastPathComponent,
                                                     mime: values?.contentType?.preferredMIMEType ?? "application/octet-stream",
                                                     length: Int64(size)), temporaryDirectory: temporaryDirectory))
    }

    func addImage(_ data: Data, mime: String) {
        guard supported, data.count <= Purpose.clipboard.maxLength else { return }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let name = mime == "image/jpeg" ? "Clipboard.jpg" : "Clipboard.png"
        let url = directory.appendingPathComponent(name)
        let generation = clipboardGeneration
        let metadata = Metadata(purpose: .clipboard, name: name, mime: mime, length: Int64(data.count))
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false,
                                                        attributes: [.posixPermissions: 0o700])
                try data.write(to: url)
                Task { @MainActor in
                    guard let self, self.clipboardGeneration == generation, self.canPublishClip?() == true else {
                        try? FileManager.default.removeItem(at: directory)
                        return
                    }
                    self.enqueue(Source(url: url, metadata: metadata, temporaryDirectory: directory))
                }
            } catch {
                try? FileManager.default.removeItem(at: directory)
            }
        }
    }

    private func enqueue(_ source: Source) {
        guard supported, source.metadata.isValid, queue.count < 16 else {
            remove(source)
            status = "Transfer unavailable or file exceeds the limit"
            return
        }
        if isClipboard(source.metadata.purpose) {
            queue.filter { isClipboard($0.metadata.purpose) }.forEach(remove)
            queue.removeAll { isClipboard($0.metadata.purpose) }
        }
        queue.append(source)
        next()
    }

    func clipboardChanged() {
        clipboardGeneration += 1
        queue.filter { isClipboard($0.metadata.purpose) }.forEach(remove)
        queue.removeAll { isClipboard($0.metadata.purpose) }
        if let purpose, isClipboard(purpose), source != nil, let id { finish(id, success: false, notify: true) }
    }

    func pauseClipboard() {
        let receiving = purpose.map(isClipboard) == true && source == nil
        clipboardChanged()
        if receiving, let id { finish(id, success: false, notify: true) }
    }

    func cancelAll() {
        clipboardGeneration += 1
        queue.forEach(remove)
        queue.removeAll()
        if let id { finish(id, success: false, notify: true) }
    }

    func handle(_ msg: Message) {
        guard supported, let token = msg.string("id"),
              token == UUID(uuidString: token)?.uuidString.lowercased(),
              abs(Double(Message.nowMs()) - Double(msg.ts)) <= 20_000 else { return }
        if msg.t == TransferProtocol.cancel {
            if let id, token == id || token == requestId { finish(id, success: false, notify: false) }
            return
        }
        guard msg.t == TransferProtocol.request,
              let purpose = msg.string("purpose").flatMap(Purpose.init(rawValue:)) else { return }
        guard purpose != .fileClipboard || fileClipboardSupported else {
            message(TransferProtocol.cancel, ["id": .string(token)])
            return
        }
        guard id == nil else {
            message(TransferProtocol.cancel, ["id": .string(token), "busy": .bool(true)])
            return
        }
        guard !isClipboard(purpose) || canPublishClip?() == true else {
            message(TransferProtocol.cancel, ["id": .string(token)])
            return
        }
        start(source: nil, purpose: purpose, requestId: token)
    }

    private func next() {
        guard supported, id == nil, !queue.isEmpty else { return }
        let source = queue.removeFirst()
        start(source: source, purpose: source.metadata.purpose, requestId: nil)
    }

    private func start(source: Source?, purpose: Purpose, requestId: String?) {
        guard let codec = codec?() else { remove(source); return }
        let id = Message.newId()
        self.id = id
        self.source = source
        self.requestId = requestId
        self.purpose = purpose
        clipboardChangeCount = NSPasteboard.general.changeCount
        active = true
        status = "Waiting for Fold…"
        do {
            let tcp = NWProtocolTCP.Options()
            tcp.noDelay = true
            let listener = try NWListener(using: NWParameters(tls: nil, tcp: tcp))
            self.listener = listener
            listener.newConnectionHandler = { [weak self] connection in
                Task { @MainActor in
                    guard let self else { connection.cancel(); return }
                    self.accept(connection, id: id, codec: codec)
                }
            }
            listener.stateUpdateHandler = { [weak self] state in
                Task { @MainActor in self?.listenerChanged(state, id: id) }
            }
            listener.start(queue: .main)
            DispatchQueue.main.asyncAfter(deadline: .now() + ScreenProto.listenTimeout) { [weak self] in
                guard let self, self.id == id, self.listener != nil else { return }
                self.finish(id, success: false, notify: true)
            }
        } catch {
            finish(id, success: false, notify: true)
        }
    }

    private func listenerChanged(_ state: NWListener.State, id: String) {
        guard self.id == id, let purpose, let listener else { return }
        switch state {
        case .ready:
            let addrs = Array(ScreenSharing.localIPv4Addresses().prefix(6))
            guard let port = listener.port, !addrs.isEmpty else {
                finish(id, success: false, notify: true)
                return
            }
            var body: [String: JSONValue] = [
                "id": .string(id), "purpose": .string(purpose.rawValue),
                "port": .int(Int64(port.rawValue)), "addrs": .array(addrs.map(JSONValue.string)),
            ]
            if let requestId { body["request"] = .string(requestId) }
            if !message(TransferProtocol.offer, body) { finish(id, success: false, notify: true) }
        case .failed:
            finish(id, success: false, notify: true)
        default: break
        }
    }

    private func accept(_ connection: NWConnection, id: String, codec: MessageCodec) {
        guard self.id == id, link == nil, let purpose else { connection.cancel(); return }
        let link = ScreenLink(connection: connection, sendKey: TransferProtocol.key(codec.sendKey, id: id),
                              recvKey: TransferProtocol.key(codec.receiveKey, id: id),
                              frameLimit: TransferProtocol.chunkSize + 17, qos: .userInitiated, keepalive: false)
        self.link = link
        link.start { [weak self, weak link] first in
            Task { @MainActor in
                guard let self, let link, self.id == id, self.link === link else { return }
                guard let (type, payload) = first, type == .hello, payload == Data(id.utf8) else {
                    self.link = nil
                    link.abort("invalid transfer hello")
                    return
                }
                self.listener?.cancel()
                self.listener = nil
                self.status = "Transferring with Fold…"
                let stream = TransferStream(link: link, source: self.source, purpose: purpose) { [weak self] url, metadata, done in
                    if metadata.purpose == .file {
                        let downloaded = try? Self.saveDownload(url, name: metadata.name)
                        // Publication precedes the acknowledgement.
                        Task { @MainActor in
                            if let downloaded { self?.received.insert(downloaded, at: 0) }
                            done(downloaded != nil)
                        }
                    } else if metadata.purpose == .fileClipboard {
                        let copied = try? Self.saveClipboardFile(url, name: metadata.name)
                        Task { @MainActor in
                            guard let self, self.id == id, self.canPublishClip?() == true,
                                  NSPasteboard.general.changeCount == self.clipboardChangeCount,
                                  let copied else {
                                if let copied { try? FileManager.default.removeItem(at: copied.deletingLastPathComponent()) }
                                done(false)
                                return
                            }
                            let pasteboard = NSPasteboard.general
                            pasteboard.clearContents()
                            let ok = pasteboard.writeObjects([copied as NSURL])
                            if ok { self.onPublishedClip?() }
                            else { try? FileManager.default.removeItem(at: copied.deletingLastPathComponent()) }
                            done(ok)
                        }
                    } else {
                        let data = Self.imageData(url, mime: metadata.mime)
                        Task { @MainActor in
                            guard let self, self.id == id, self.canPublishClip?() == true,
                                  NSPasteboard.general.changeCount == self.clipboardChangeCount,
                                  let data else { done(false); return }
                            let pasteboard = NSPasteboard.general
                            let item = NSPasteboardItem()
                            item.setData(data, forType: metadata.mime == "image/jpeg" ? NSPasteboard.PasteboardType(UTType.jpeg.identifier) : .png)
                            pasteboard.clearContents()
                            let ok = pasteboard.writeObjects([item])
                            if ok {
                                self.onPublishedClip?()
                            }
                            done(ok)
                        }
                    }
                } completed: { [weak self] success in
                    Task { @MainActor in self?.finish(id, success: success, notify: !success) }
                }
                stream.start()
            }
        }
    }

    var onPublishedClip: (() -> Void)?

    nonisolated private static func imageData(_ url: URL, mime: String) -> Data? {
        guard let image = CGImageSourceCreateWithURL(url as CFURL, nil),
              let type = CGImageSourceGetType(image) as String?,
              type == (mime == "image/jpeg" ? UTType.jpeg.identifier : UTType.png.identifier),
              let properties = CGImageSourceCopyPropertiesAtIndex(image, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0, width <= 16384, height <= 16384,
              width * height <= 64 * 1024 * 1024,
              CGImageSourceCreateImageAtIndex(image, 0, nil) != nil else { return nil }
        return try? Data(contentsOf: url)
    }

    nonisolated private static func saveDownload(_ source: URL, name: String) throws -> URL {
        let fm = FileManager.default
        let downloads = try fm.url(for: .downloadsDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        let staging = downloads.appendingPathComponent(".foldsync-" + UUID().uuidString)
        defer { try? fm.removeItem(at: staging) }
        try fm.copyItem(at: source, to: staging)
        let stem = (name as NSString).deletingPathExtension
        let ext = (name as NSString).pathExtension
        for index in 0..<1000 {
            let filename = index == 0 ? name : stem + " (\(index))" + (ext.isEmpty ? "" : "." + ext)
            let target = downloads.appendingPathComponent(filename)
            if renamex_np(staging.path, target.path, UInt32(RENAME_EXCL)) == 0 { return target }
            if errno != EEXIST { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
        }
        throw POSIXError(.EEXIST)
    }

    nonisolated private static func saveClipboardFile(_ source: URL, name: String) throws -> URL {
        let fm = FileManager.default
        let caches = try fm.url(for: .cachesDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        let directory = caches.appendingPathComponent("FoldSync/Clipboard/" + UUID().uuidString)
        try fm.createDirectory(at: directory, withIntermediateDirectories: true)
        let destination = directory.appendingPathComponent(name)
        do {
            try fm.copyItem(at: source, to: destination)
            return destination
        } catch {
            try? fm.removeItem(at: directory)
            throw error
        }
    }

    @discardableResult
    private func message(_ type: String, _ body: [String: JSONValue]) -> Bool {
        send?(Message(t: type, from: deviceId, body: body)) == true
    }

    private func remove(_ source: Source?) {
        if let directory = source?.temporaryDirectory { try? FileManager.default.removeItem(at: directory) }
    }

    private func finish(_ id: String, success: Bool, notify: Bool) {
        guard self.id == id else { return }
        self.id = nil
        let direction = source == nil ? "received" : "sent"
        appLog.info("transfer: \(direction, privacy: .public) \(self.purpose?.rawValue ?? "unknown", privacy: .public) success=\(success)")
        if notify { message(TransferProtocol.cancel, ["id": .string(requestId ?? id)]) }
        listener?.cancel()
        listener = nil
        if !success { link?.abort("transfer cancelled") }
        link = nil
        remove(source)
        source = nil
        purpose = nil
        requestId = nil
        active = false
        status = success ? "Transfer complete" : "Transfer stopped or failed"
        next()
    }
}
