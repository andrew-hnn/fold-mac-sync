import CryptoKit
import FoldSyncCore
import Foundation

/// The transport UniversalControl drives: the session's TCP link (ScreenLink) or BleControlLink.
protocol ControlTransport: AnyObject {
    var onFrame: ((ScreenProto.FrameType, Data) -> Void)? { get set }
    var onClose: ((String) -> Void)? { get set }
    @discardableResult func send(_ type: ScreenProto.FrameType, _ payload: Data, droppable: Bool) -> Bool
    func startReading()
    func close(_ reason: String)
}

extension ScreenLink: ControlTransport {}

/// A control session carried over BLE (docs/protocol.md "Universal Control over Bluetooth"): the same
/// frames and counter-nonce AES-GCM as the TCP link, one sealed frame per write (Mac -> Fold, without
/// response) or notification (Fold -> Mac) on the ctl characteristic, with keys of its own.
/// Main thread, like BleCentral; `send` may be called from any thread.
final class BleControlLink: ControlTransport {
    var onFrame: ((ScreenProto.FrameType, Data) -> Void)?
    var onClose: ((String) -> Void)?

    private weak var central: BleCentral?
    private let sendCipher: CounterCipher
    private let recvCipher: CounterCipher
    private var pending = ControlFrameQueue()
    private var reading = false
    private var closed = false
    private var lastHeard = Date()
    private var pinger: Timer?

    init(central: BleCentral, sendKey: SymmetricKey, recvKey: SymmetricKey) {
        self.central = central
        sendCipher = CounterCipher(key: ScreenProto.bleKey(sessionKey: sendKey))
        recvCipher = CounterCipher(key: ScreenProto.bleKey(sessionKey: recvKey))
    }

    /// Main thread: decrypts one notification. Nil if it fails (the link is then unusable).
    func open(_ sealed: Data) -> (ScreenProto.FrameType, Data)? {
        guard let plain = try? recvCipher.open(sealed), let first = plain.first,
              let type = ScreenProto.FrameType(rawValue: first) else { return nil }
        lastHeard = Date()
        return (type, Data(plain.dropFirst()))
    }

    /// Main thread: a notification after HELLO.
    func handle(_ sealed: Data) {
        guard !closed else { return }
        guard let (type, payload) = open(sealed) else {
            finish("Bluetooth control frame failed to decrypt")
            return
        }
        switch type {
        case .ping, .pong: break
        case .bye: finish("Fold ended the session")
        default: if reading { onFrame?(type, payload) }
        }
    }

    func startReading() {
        DispatchQueue.main.async { [self] in
            guard !closed else { onClose?("connection closed"); return }
            reading = true
            lastHeard = Date()
            pinger = Timer.scheduledTimer(withTimeInterval: ScreenProto.pingInterval, repeats: true) { [weak self] _ in
                guard let self else { return }
                if Date().timeIntervalSince(self.lastHeard) > ScreenProto.peerTimeout {
                    self.finish("Fold stopped responding over Bluetooth")
                } else {
                    self.enqueue(.ping, Data())
                }
            }
        }
    }

    @discardableResult
    func send(_ type: ScreenProto.FrameType, _ payload: Data, droppable: Bool = false) -> Bool {
        if Thread.isMainThread { return enqueue(type, payload) }
        DispatchQueue.main.async { [weak self] in self?.enqueue(type, payload) }
        return true
    }

    @discardableResult
    private func enqueue(_ type: ScreenProto.FrameType, _ payload: Data) -> Bool {
        guard !closed else { return false }
        pending.push(type, payload)
        pump()
        return true
    }

    /// Main thread: writes queued frames while CoreBluetooth takes them; BleCentral calls again when it can.
    func pump() {
        guard !closed, let central else { return }
        while let next = pending.frames.first {
            // Sealing takes a counter value, so only seal what will be written now.
            guard central.canWriteControl(length: 1 + next.payload.count + 16) else {
                if !central.canCarryControl { finish("Bluetooth link to the Fold went away") }
                return
            }
            _ = pending.pop()
            guard let sealed = try? sendCipher.seal(Data([next.type.rawValue]) + next.payload) else { continue }
            central.writeControl(sealed)
        }
    }

    /// Sends BYE, then closes.
    func close(_ reason: String) {
        DispatchQueue.main.async { [self] in
            guard !closed else { return }
            enqueue(.bye, Data())
            finish(reason)
        }
    }

    /// Main thread.
    func lost() { finish("Bluetooth link to the Fold went away") }

    private func finish(_ reason: String) {
        guard !closed else { return }
        closed = true
        pending.removeAll()
        pinger?.invalidate()
        pinger = nil
        appLog.info("control BLE link closed: \(reason, privacy: .public)")
        onClose?(reason)
    }
}
