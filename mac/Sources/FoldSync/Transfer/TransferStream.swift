import CryptoKit
import FoldSyncCore
import Foundation

/// One bounded, receiver-paced exchange on the link's queue.
final class TransferStream {
    typealias Metadata = TransferProtocol.Metadata
    typealias Purpose = TransferProtocol.Purpose

    struct Source {
        let url: URL
        let metadata: Metadata
        var temporaryDirectory: URL?
    }

    private enum State { case metadata, sending, receiving, awaitingAck, publishing, done }
    private enum Failure: Error { case invalidFrame, invalidSource, rejected }

    private weak var link: ScreenLink?
    private let source: Source?
    private let purpose: Purpose
    private let publish: (URL, Metadata, @escaping (Bool) -> Void) -> Void
    private let completed: (Bool) -> Void
    private var state = State.metadata
    private var metadata: Metadata?
    private var file: FileHandle?
    private var staging: URL?
    private var hash = SHA256()
    private var bytes: Int64 = 0
    private var lastProgress = DispatchTime.now().uptimeNanoseconds
    private let started = DispatchTime.now().uptimeNanoseconds
    private var timer: DispatchSourceTimer?

    init(link: ScreenLink, source: Source?, purpose: Purpose,
         publish: @escaping (URL, Metadata, @escaping (Bool) -> Void) -> Void,
         completed: @escaping (Bool) -> Void) {
        self.link = link
        self.source = source
        self.purpose = purpose
        self.publish = publish
        self.completed = completed
    }

    func start() {
        guard let link else { return }
        link.onFrame = { [self] type, payload in frame(type, payload) }
        link.onClose = { [self] _ in finish(false) }
        link.queue.async { [self] in
            let timer = DispatchSource.makeTimerSource(queue: link.queue)
            timer.schedule(deadline: .now() + 1, repeating: 1)
            timer.setEventHandler { [weak self] in self?.checkTimeout() }
            self.timer = timer
            timer.resume()
            guard let source else { return }
            do {
                guard source.metadata.isValid else { throw Failure.invalidSource }
                file = try FileHandle(forReadingFrom: source.url)
                metadata = source.metadata
                state = .sending
                try send(.transferMetadata, JSONEncoder().encode(source.metadata))
            } catch {
                finish(false)
            }
        }
        link.startReading()
    }

    private func checkTimeout() {
        let now = DispatchTime.now().uptimeNanoseconds
        if Double(now - lastProgress) / 1e9 >= TransferProtocol.idleTimeout ||
            Double(now - started) / 1e9 >= TransferProtocol.totalTimeout {
            finish(false)
        }
    }

    private func frame(_ type: ScreenProto.FrameType, _ payload: Data) {
        lastProgress = DispatchTime.now().uptimeNanoseconds
        do {
            switch (state, type) {
            case (.metadata, .transferMetadata):
                guard payload.count <= 1024 else { throw Failure.invalidFrame }
                let info = try JSONDecoder().decode(Metadata.self, from: payload)
                guard info.purpose == purpose, info.isValid else { throw Failure.invalidFrame }
                let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false,
                                                        attributes: [.posixPermissions: 0o700])
                staging = directory
                let url = directory.appendingPathComponent("payload")
                guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw Failure.rejected }
                file = try FileHandle(forWritingTo: url)
                metadata = info
                state = .receiving
                try send(.transferPull)
            case (.sending, .transferPull):
                guard payload.isEmpty, let file, let metadata else { throw Failure.invalidFrame }
                let remaining = metadata.length - bytes
                if remaining == 0 {
                    guard (try file.read(upToCount: 1) ?? Data()).isEmpty else { throw Failure.invalidSource }
                    state = .awaitingAck
                    try send(.transferDigest, Data(hash.finalize()))
                } else {
                    let chunk = try file.read(upToCount: min(TransferProtocol.chunkSize, Int(remaining))) ?? Data()
                    guard !chunk.isEmpty else { throw Failure.invalidSource }
                    bytes += Int64(chunk.count)
                    hash.update(data: chunk)
                    try send(.transferChunk, chunk)
                }
            case (.receiving, .transferChunk):
                guard let file, let metadata, !payload.isEmpty, payload.count <= TransferProtocol.chunkSize,
                      Int64(payload.count) <= metadata.length - bytes else { throw Failure.invalidFrame }
                try file.write(contentsOf: payload)
                hash.update(data: payload)
                bytes += Int64(payload.count)
                try send(.transferPull)
            case (.receiving, .transferDigest):
                guard let metadata, let staging, bytes == metadata.length,
                      payload == Data(hash.finalize()) else { throw Failure.invalidFrame }
                try file?.close()
                self.file = nil
                state = .publishing
                publish(staging.appendingPathComponent("payload"), metadata) { [weak self] ok in
                    guard let self, let link = self.link else { return }
                    link.queue.async {
                        guard self.state == .publishing else { return }
                        do {
                            guard ok else { throw Failure.rejected }
                            try self.send(.transferAck)
                            self.finish(true)
                        } catch {
                            self.finish(false)
                        }
                    }
                }
            case (.awaitingAck, .transferAck):
                guard payload.isEmpty else { throw Failure.invalidFrame }
                finish(true)
            default:
                throw Failure.invalidFrame
            }
        } catch {
            finish(false)
        }
    }

    private func send(_ type: ScreenProto.FrameType, _ payload: Data = Data()) throws {
        guard link?.send(type, payload) == true else { throw Failure.rejected }
    }

    private func finish(_ success: Bool) {
        guard state != .done else { return }
        state = .done
        timer?.cancel()
        timer = nil
        try? file?.close()
        file = nil
        if let staging { try? FileManager.default.removeItem(at: staging) }
        if let directory = source?.temporaryDirectory { try? FileManager.default.removeItem(at: directory) }
        link?.onClose = nil
        link?.onFrame = nil
        if success { link?.close("transfer complete") } else { link?.abort("transfer failed") }
        completed(success)
    }
}
