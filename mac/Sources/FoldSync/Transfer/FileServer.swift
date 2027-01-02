import FoldSyncCore
import Foundation
import Network

/// Answers Android's Files app over a connection the Fold asks for, one at a time. Reads only, and only while `enabled`.
@MainActor
final class FileServer {
    var send: ((Message) -> Bool)?
    var codec: (() -> MessageCodec?)?
    var deviceId = ""
    var enabled = false { didSet { if enabled != oldValue { tell(); if !enabled { end("turned off") } } } }

    private var id: String?
    private var listener: NWListener?
    private var link: ScreenLink?

    /// After hello, and when the switch changes.
    func tell() {
        _ = send?(Message(t: FilesProtocol.state, from: deviceId, body: ["on": .bool(enabled)]))
    }

    /// Also when the Fold is paired anew. An open connection would go on with the old key.
    func end(_ reason: String) {
        id = nil
        listener?.cancel()
        listener = nil
        link?.abort(reason)
        link = nil
    }

    func handle(_ msg: Message) {
        guard enabled, let request = msg.string("id"), request == UUID(uuidString: request)?.uuidString.lowercased(),
              abs(Double(Message.nowMs()) - Double(msg.ts)) <= 20_000, let codec = codec?() else { return }
        // The Fold only asks when it has no connection, so an old one is dead.
        end("replaced")
        let id = Message.newId()
        self.id = id
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        guard let listener = try? NWListener(using: NWParameters(tls: nil, tcp: tcp)) else { end("no listener"); return }
        self.listener = listener
        listener.newConnectionHandler = { [weak self] connection in
            Task { @MainActor in
                guard let self else { connection.cancel(); return }
                self.accept(connection, id: id, codec: codec)
            }
        }
        listener.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                guard let self, self.id == id, let listener = self.listener else { return }
                switch state {
                case .ready:
                    let addrs = Array(ScreenSharing.localIPv4Addresses().prefix(6))
                    guard let port = listener.port, !addrs.isEmpty,
                          self.send?(Message(t: FilesProtocol.offer, from: self.deviceId, body: [
                              "id": .string(id), "request": .string(request), "port": .int(Int64(port.rawValue)),
                              "addrs": .array(addrs.map(JSONValue.string)),
                          ])) == true else { self.end("no offer"); return }
                case .failed: self.end("listener failed")
                default: break
                }
            }
        }
        listener.start(queue: .main)
        DispatchQueue.main.asyncAfter(deadline: .now() + ScreenProto.listenTimeout) { [weak self] in
            guard let self, self.id == id, self.listener != nil else { return }
            self.end("nobody came")
        }
    }

    private func accept(_ connection: NWConnection, id: String, codec: MessageCodec) {
        guard self.id == id, link == nil else { connection.cancel(); return }
        let link = ScreenLink(connection: connection, sendKey: FilesProtocol.key(codec.sendKey, id: id),
                              recvKey: FilesProtocol.key(codec.receiveKey, id: id),
                              frameLimit: 16 * 1024, qos: .userInitiated, keepalive: false)
        self.link = link
        link.start { [weak self, weak link] first in
            Task { @MainActor in
                guard let self, let link, self.id == id, self.link === link else { return }
                guard let (type, payload) = first, type == .hello, payload == Data(id.utf8) else {
                    self.link = nil
                    link.abort("invalid files hello")
                    return
                }
                self.listener?.cancel()
                self.listener = nil
                FileSession(link: link).start { [weak self, weak link] in
                    Task { @MainActor in
                        guard let self, let link, self.link === link else { return }
                        self.link = nil
                        self.id = nil
                    }
                }
            }
        }
    }
}

/// One connection. Lives on the link's queue, kept by the link's callbacks.
private final class FileSession {
    private weak var link: ScreenLink?
    private let shelf = FileShelf(root: FileManager.default.homeDirectoryForCurrentUser)
    private var lastAsked = DispatchTime.now()
    private var timer: DispatchSourceTimer?

    init(link: ScreenLink) { self.link = link }

    func start(ended: @escaping () -> Void) {
        guard let link else { return }
        link.onFrame = { [self] type, payload in
            lastAsked = .now()
            guard type == .filesRequest, let request = try? JSONDecoder().decode(FilesProtocol.Request.self, from: payload) else {
                link.abort("invalid files request")
                return
            }
            answer(request)
        }
        link.onClose = { [self] _ in
            timer?.cancel()
            timer = nil
            self.link?.onFrame = nil
            self.link?.onClose = nil
            ended()
        }
        let ticker = DispatchSource.makeTimerSource(queue: link.queue)
        ticker.schedule(deadline: .now() + 30, repeating: 30)
        ticker.setEventHandler { [weak self] in
            guard let self, Double(DispatchTime.now().uptimeNanoseconds - self.lastAsked.uptimeNanoseconds) / 1e9 > FilesProtocol.idleTimeout else { return }
            self.link?.abort("files idle")
        }
        link.queue.async { self.timer = ticker; ticker.resume() }
        link.startReading()
    }

    private func answer(_ request: FilesProtocol.Request) {
        var reply = FilesProtocol.Reply()
        do {
            switch request.op {
            case "list":
                let page = try shelf.list(request.path, from: Int(clamping: request.at ?? 0))
                reply.entries = page.entries
                reply.more = page.more
            case "stat":
                reply.entries = [try shelf.stat(request.path)]
            case "read":
                link?.send(.filesData, try shelf.read(request.path, at: request.at ?? 0, count: request.count ?? FilesProtocol.chunkSize,
                                                      size: request.size, modified: request.modified))
                return
            default:
                reply.error = FileShelf.Failure.failed.rawValue
            }
        } catch {
            reply.error = (error as? FileShelf.Failure ?? .failed).rawValue
        }
        // No names in the log.
        if let error = reply.error { appLog.info("files: \(request.op, privacy: .public) \(error, privacy: .public)") }
        guard let data = try? JSONEncoder().encode(reply) else { link?.abort("files reply"); return }
        link?.send(.filesReply, data)
    }
}
