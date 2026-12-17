import CryptoKit
import FoldSyncCore
import Foundation
import Network

/// The Mac's end of one session's TCP connection: `[len u32][sealed]` frames, counter-nonce
/// AES-GCM per direction, pings, and drop-under-backpressure for video. All callbacks run on `queue`.
final class ScreenLink {
    var onFrame: ((ScreenProto.FrameType, Data) -> Void)?
    var onClose: ((String) -> Void)?
    /// Set before `startReading()` to time each PING (Universal Control): called on `queue` with the
    /// round trip, or with how long a ping has gone unanswered. Only once the Fold has echoed one, so
    /// a Fold that doesn't echo is never judged.
    var onRtt: ((TimeInterval) -> Void)?

    let queue: DispatchQueue
    private let frameLimit: Int
    private let keepalive: Bool
    private let connection: NWConnection
    private let sendCipher: CounterCipher
    private let recvCipher: CounterCipher
    private var closed = false
    private var closeReason: String?
    private var lastHeard = Date()
    private var pinger: DispatchSourceTimer?
    /// Bytes handed to the connection and not yet sent.
    private var inFlight = 0
    private static let maxInFlight = 3 * 1024 * 1024
    private let onQueueKey = DispatchSpecificKey<Bool>()
    private var pingSentAt: UInt64?
    private var echoes = false

    init(connection: NWConnection, sendKey: SymmetricKey, recvKey: SymmetricKey,
         frameLimit: Int = ScreenProto.maxFrame, qos: DispatchQoS = .userInteractive, keepalive: Bool = true) {
        self.frameLimit = frameLimit
        self.keepalive = keepalive
        queue = DispatchQueue(label: "foldsync.tcp-link", qos: qos)
        self.connection = connection
        sendCipher = CounterCipher(key: sendKey)
        recvCipher = CounterCipher(key: recvKey)
        queue.setSpecific(key: onQueueKey, value: true)
    }

    /// Starts the connection and reads the first frame; `onFirst` gets it (or nil on failure) on `queue`.
    /// Nothing more is read until `startReading()`, so frames that follow HELLO (e.g. VIDEO_CONFIG)
    /// wait in the socket until `onFrame`/`onClose` are set.
    func start(onFirst: @escaping ((ScreenProto.FrameType, Data)?) -> Void) {
        connection.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed(let e): self?.finish("connection failed: \(e)")
            case .cancelled: self?.finish("connection closed")
            default: break
            }
        }
        connection.start(queue: queue)
        readFrame { frame in onFirst(frame) }
    }

    /// Any thread, once, after `onFrame` and `onClose` are set: reads the frames after HELLO and starts pinging.
    func startReading() {
        queue.async { [self] in
            if closed {
                onClose?(closeReason ?? "connection closed")
                return
            }
            readLoop()
            if keepalive { startPinger() }
        }
    }

    private func readLoop() {
        readFrame { [weak self] frame in
            guard let self, !self.closed else { return }
            guard let (type, payload) = frame else { self.finish("Fold closed the connection"); return }
            self.lastHeard = Date()
            switch type {
            case .ping: break
            case .pong: self.pong(payload)
            case .bye: self.finish("Fold ended the session"); return
            default: self.onFrame?(type, payload)
            }
            self.readLoop()
        }
    }

    private func readFrame(_ done: @escaping ((ScreenProto.FrameType, Data)?) -> Void) {
        receive(4) { [weak self] header in
            guard let self, let header else { done(nil); return }
            let b = [UInt8](header)
            let len = Int(UInt32(b[0]) << 24 | UInt32(b[1]) << 16 | UInt32(b[2]) << 8 | UInt32(b[3]))
            guard len >= 17, len <= self.frameLimit else { done(nil); return }
            self.receive(len) { sealed in
                guard let sealed, let plain = try? self.recvCipher.open(sealed),
                      let first = plain.first, let type = ScreenProto.FrameType(rawValue: first) else {
                    if sealed != nil { appLog.error("screen: frame failed to decrypt or unknown type") }
                    done(nil)
                    return
                }
                done((type, Data(plain.dropFirst())))
            }
        }
    }

    private func receive(_ n: Int, _ done: @escaping (Data?) -> Void) {
        connection.receive(minimumIncompleteLength: n, maximumLength: n) { data, _, _, error in
            if let data, data.count == n, error == nil { done(data) } else { done(nil) }
        }
    }

    private func startPinger() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + ScreenProto.pingInterval, repeating: ScreenProto.pingInterval)
        t.setEventHandler { [weak self] in
            guard let self else { return }
            if Date().timeIntervalSince(self.lastHeard) > ScreenProto.peerTimeout {
                self.finish("Fold stopped responding")
            } else if self.onRtt != nil {
                let now = DispatchTime.now().uptimeNanoseconds
                if let sent = self.pingSentAt, self.echoes {
                    self.onRtt?(Double(now - sent) / 1e9)
                }
                self.pingSentAt = now
                self.send(.ping, withUnsafeBytes(of: now.bigEndian) { Data($0) })
            } else {
                self.send(.ping)
            }
        }
        t.resume()
        pinger = t
    }

    /// On `queue`: the Fold echoed a timed PING.
    private func pong(_ payload: Data) {
        guard payload.count == 8, let sent = pingSentAt,
              payload.reduce(UInt64(0), { $0 << 8 | UInt64($1) }) == sent else { return }
        pingSentAt = nil
        echoes = true
        onRtt?(Double(DispatchTime.now().uptimeNanoseconds - sent) / 1e9)
    }

    /// Any thread. With `droppable`, the frame is skipped (returns false) while the socket is backed up.
    @discardableResult
    func send(_ type: ScreenProto.FrameType, _ payload: Data = Data(), droppable: Bool = false) -> Bool {
        if DispatchQueue.getSpecific(key: onQueueKey) == true {
            return sendOnQueue(type, payload, droppable: droppable)
        }
        return queue.sync { sendOnQueue(type, payload, droppable: droppable) }
    }

    private func sendOnQueue(_ type: ScreenProto.FrameType, _ payload: Data, droppable: Bool) -> Bool {
        guard !closed else { return false }
        if droppable, inFlight > Self.maxInFlight { return false }
        guard let frame = try? sendCipher.frame(type, payload) else { return false }
        inFlight += frame.count
        let n = frame.count
        connection.send(content: frame, completion: .contentProcessed { [weak self] error in
            guard let self else { return }
            self.inFlight -= n
            if let error { self.finish("send failed: \(error)") }
        })
        return true
    }

    /// Any thread. Sends BYE, then closes.
    func close(_ reason: String) {
        queue.async { [self] in
            guard !closed else { return }
            _ = sendOnQueue(.bye, Data(), droppable: false)
            // Let BYE go out, then cancel.
            queue.asyncAfter(deadline: .now() + 0.2) { self.finish(reason) }
        }
    }

    func abort(_ reason: String) {
        queue.async { [self] in finish(reason) }
    }

    /// On `queue`.
    private func finish(_ reason: String) {
        guard !closed else { return }
        closed = true
        closeReason = reason
        pinger?.cancel()
        pinger = nil
        connection.cancel()
        appLog.info("screen link closed: \(reason, privacy: .public)")
        onClose?(reason)
    }
}
