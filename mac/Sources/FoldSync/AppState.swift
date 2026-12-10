import AppKit
import FoldSyncCore
import Foundation
import os
import Security

let appLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "app")

enum PairingState: Equatable {
    case unpaired
    case waitingForPhone
    case paired(name: String)
}

struct ClipInfo: Equatable {
    var preview: String
    var date: Date

    init(text: String, date: Date = Date()) {
        let oneLine = text.replacingOccurrences(of: "\n", with: " ")
        preview = oneLine.count > 60 ? String(oneLine.prefix(60)) + "…" : oneLine
        self.date = date
    }
}

/// Wires the clipboard watcher, BLE central, crypto and UI together. Everything runs on main.
@MainActor
final class AppState: ObservableObject {
    private enum Keys {
        static let deviceId = "deviceId"
        static let peerDeviceId = "peerDeviceId"
        static let peerName = "peerName"
        static let paused = "pauseSync"
        static let keychainPairKey = "pairKey"
    }

    @Published private(set) var pairing: PairingState = .unpaired
    @Published private(set) var ble: BleState = .off
    @Published private(set) var lastSent: ClipInfo?
    @Published private(set) var lastReceived: ClipInfo?
    /// Only set while a pairing QR is on screen (it contains the key).
    @Published private(set) var pairURI: String?
    @Published var paused = false {
        didSet { defaults.set(paused, forKey: Keys.paused) }
    }

    let deviceId: String
    let macName: String = Host.current().localizedName ?? "Mac"

    private let defaults = UserDefaults.standard
    private var codec: MessageCodec?
    private var recentIds = RecentIds()
    private var loopGuard = LoopGuard()
    private let central = BleCentral()
    private let watcher = ClipboardWatcher()
    private let notifier = Notifier()
    private let pairWindow: PairWindowController

    init() {
        pairWindow = PairWindowController()
        let defaults = UserDefaults.standard
        if let id = defaults.string(forKey: Keys.deviceId) {
            deviceId = id
        } else {
            let id = UUID().uuidString.lowercased()
            defaults.set(id, forKey: Keys.deviceId)
            deviceId = id
        }
        paused = defaults.bool(forKey: Keys.paused)

        central.onStateChange = { [weak self] s in self?.ble = s }
        central.onReady = { [weak self] in self?.sendHello() }
        central.onEnvelope = { [weak self] data in self?.handleEnvelope(data) }
        watcher.onText = { [weak self] text in self?.handleLocalCopy(text) }

        loadPairing()
        watcher.start()
        // Notification permission is only needed for v2 notification mirroring; don't ask yet.
    }

    // MARK: Pairing

    private func loadPairing() {
        guard let key = Keychain.load(account: Keys.keychainPairKey), key.count == 32 else {
            pairing = .unpaired
            central.setEnabled(false)
            return
        }
        codec = MessageCodec(pairKey: key, role: .mac)
        if let name = defaults.string(forKey: Keys.peerName), defaults.string(forKey: Keys.peerDeviceId) != nil {
            pairing = .paired(name: name)
        } else {
            pairing = .waitingForPhone
        }
        central.setEnabled(true)
    }

    /// New 32-byte key, replaces any previous pairing (one pair only in v1).
    func startPairing() {
        guard let key = Self.randomKey() else {
            appLog.error("SecRandomCopyBytes failed")
            return
        }
        guard Keychain.save(key, account: Keys.keychainPairKey) else {
            appLog.error("Keychain save failed")
            return
        }
        defaults.removeObject(forKey: Keys.peerDeviceId)
        defaults.removeObject(forKey: Keys.peerName)
        codec = MessageCodec(pairKey: key, role: .mac)
        recentIds = RecentIds()
        pairing = .waitingForPhone
        pairURI = PairInfo(macDeviceId: deviceId, name: macName, pairKey: key).uri
        central.restart()
        pairWindow.show(state: self)
    }

    private static func randomKey() -> Data? {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        return status == errSecSuccess ? Data(bytes) : nil
    }

    // MARK: Incoming

    private func handleEnvelope(_ data: Data) {
        guard let codec else { return }
        let msg: Message
        do {
            msg = try codec.open(data)
        } catch {
            appLog.error("Dropping envelope: \(String(describing: error), privacy: .public)")
            return
        }
        guard msg.from != deviceId, msg.isFresh(), recentIds.insert(msg.id) else { return }

        switch msg.t {
        case MessageType.hello:
            handleHello(msg)
        case MessageType.clip:
            if let text = msg.string("text") { applyClip(text) }
        default:
            break // ack, ping, notif (v2) and unknown types are ignored for now
        }
    }

    private func handleHello(_ msg: Message) {
        let name = msg.string("name") ?? "Phone"
        defaults.set(msg.from, forKey: Keys.peerDeviceId)
        defaults.set(name, forKey: Keys.peerName)
        pairing = .paired(name: name)
        pairURI = nil
        appLog.info("hello from \(name, privacy: .public)")
    }

    private func applyClip(_ text: String) {
        guard !paused else { return }
        loopGuard.didApply(text)
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(text, forType: .string)
        let info = ClipInfo(text: text)
        lastReceived = info
        // Silent by design: no banner per clip (the user wants no prompts besides the OS's own).
    }

    // MARK: Outgoing

    private func handleLocalCopy(_ text: String) {
        guard !paused, loopGuard.shouldSend(text) else { return }
        guard let msg = Message.clip(from: deviceId, text: text, source: "watcher") else {
            appLog.info("Clip over 32 KiB, not sent")
            return
        }
        if send(msg) { lastSent = ClipInfo(text: text) }
    }

    private func sendHello() {
        _ = send(Message.hello(from: deviceId, name: macName))
    }

    @discardableResult
    private func send(_ msg: Message) -> Bool {
        guard let codec, central.isReady else { return false }
        do {
            return central.send(envelope: try codec.seal(msg))
        } catch {
            appLog.error("Seal failed: \(String(describing: error), privacy: .public)")
            return false
        }
    }

    // MARK: UI text

    var pairingText: String {
        switch pairing {
        case .unpaired: return "Not paired"
        case .waitingForPhone: return "Waiting for phone…"
        case .paired(let name): return "Paired with \(name)"
        }
    }

    var bleText: String {
        switch ble {
        case .off: return "Off"
        case .unauthorized: return "No permission"
        case .idle: return "Idle"
        case .scanning: return "Scanning"
        case .connecting: return "Connecting"
        case .connected: return "Connected"
        }
    }

    var menuIcon: String {
        if paused { return "pause.circle" }
        return ble == .connected ? "arrow.left.arrow.right.circle.fill" : "arrow.left.arrow.right.circle"
    }
}
