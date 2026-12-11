import AppKit
import ApplicationServices
import CryptoKit
import FoldSyncCore
import Foundation
import Network
import Security

/// Universal Control (docs/protocol.md "Universal Control"): the Mac's keyboard and mouse drive the
/// Fold when the pointer is pushed past the screen edge on the Fold's side. Owns the event tap
/// (ControlInput) and its own `control` screen session, separate from ScreenSharing's, so it runs
/// alongside an extend or mirror session. The session starts at the first push and ends when the
/// Fold's screen turns off or the user disconnects.
@MainActor
final class UniversalControl: ObservableObject {
    enum Status: Equatable {
        case off
        case needsPermission
        case ready
        case connecting
        case connected
        case onFold
    }

    @Published var enabled: Bool = UserDefaults.standard.bool(forKey: "ucEnabled") {
        didSet {
            UserDefaults.standard.set(enabled, forKey: "ucEnabled")
            apply(userAction: true)
        }
    }

    @Published var placement: ControlSide? = UserDefaults.standard.string(forKey: "ucSide").flatMap(ControlSide.init(rawValue:)) {
        didSet {
            UserDefaults.standard.set(placement?.rawValue ?? "auto", forKey: "ucSide")
            input.update(placement: placement, speed: speed)
        }
    }

    /// Pointer speed on the Fold: 1 = one Mac point moves one Android dp. `defaults write ... ucSpeed`.
    private var speed: Double {
        let v = UserDefaults.standard.double(forKey: "ucSpeed")
        return v > 0 ? min(4, max(0.25, v)) : 1
    }

    @Published private(set) var status: Status = .off
    @Published private(set) var lastError: String?

    var deviceId = ""
    var peerName = "Fold"
    var sendToFold: ((Message) -> Bool)?
    var codecProvider: (() -> MessageCodec?)?

    private let input = ControlInput()
    private let edgeCue = ControlEdgeCue()
    private var permissionTimer: Timer?
    private var sid: String?
    private var keys: (send: SymmetricKey, recv: SymmetricKey)?
    private var listener: NWListener?
    private var link: ScreenLink?
    private var timeout: DispatchWorkItem?

    init() {
        input.onWantSession = { [weak self] in
            DispatchQueue.main.async { self?.startSession() }
        }
        input.onActiveChanged = { [weak self] onFold in
            DispatchQueue.main.async { self?.activeChanged(onFold) }
        }
        input.onEdgeCueChanged = { [weak self] cue in
            DispatchQueue.main.async {
                guard let self else { return }
                self.edgeCue.update(self.enabled && self.link == nil ? cue : nil)
            }
        }
    }

    /// AppState calls this once its wiring is set, to start the tap if Universal Control was left on.
    func resume() { apply(userAction: false) }

    var statusText: String {
        switch status {
        case .off: return "Off"
        case .needsPermission: return "Allow FoldSync in Accessibility"
        case .ready: return lastError.map { "Ready (last: \($0))" } ?? edgeHint
        case .connecting: return "Connecting to \(peerName)…"
        case .connected: return "Connected to \(peerName)"
        case .onFold: return "Controlling \(peerName)"
        }
    }

    private var edgeHint: String {
        switch placement {
        case .left: return "Push the pointer past the left edge"
        case .right: return "Push the pointer past the right edge"
        case .above: return "Push the pointer past the top edge"
        case .below: return "Push the pointer past the bottom edge"
        case nil: return "Push the pointer past the left or right edge"
        }
    }

    func openAccessibilitySettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    func disconnect() {
        endSession(reason: "Disconnected on the Mac", notifyFold: true, isError: false)
    }

    /// `screen_stop` from the Fold for our session.
    func handleStop(_ msg: Message) {
        guard let s = msg.string("sid"), s == sid else { return }
        let reason = msg.string("reason") ?? "stopped on the Fold"
        endSession(reason: reason, notifyFold: false, isError: reason != "Fold screen turned off")
    }

    // MARK: Tap

    private func apply(userAction: Bool) {
        permissionTimer?.invalidate()
        permissionTimer = nil
        guard enabled else {
            input.stop()
            endSession(reason: "Universal Control turned off", notifyFold: true, isError: false)
            status = .off
            return
        }
        // The event tap swallows input, which needs Accessibility. Ask (system prompt) only when the
        // user turns the feature on, then wait for the grant.
        let trusted = AXIsProcessTrustedWithOptions([kAXTrustedCheckOptionPrompt.takeUnretainedValue(): userAction] as CFDictionary)
        if trusted, input.start(placement: placement, speed: speed) {
            status = sessionStatus
            return
        }
        status = .needsPermission
        permissionTimer = Timer.scheduledTimer(withTimeInterval: 2, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.enabled, AXIsProcessTrusted() else { return }
                self.apply(userAction: false)
            }
        }
    }

    private var sessionStatus: Status {
        if link != nil { return .connected }
        if sid != nil { return .connecting }
        return .ready
    }

    private func activeChanged(_ onFold: Bool) {
        guard enabled, input.isRunning else { return }
        status = onFold ? .onFold : sessionStatus
    }

    // MARK: Session (same handshake as ScreenSharing, mode "control")

    private func startSession() {
        guard enabled, sid == nil else { return }
        guard let codec = codecProvider?() else {
            input.sessionEnded()
            lastError = "Pair with the Fold first"
            return
        }
        lastError = nil
        var salt = Data(count: 16)
        guard salt.withUnsafeMutableBytes({ SecRandomCopyBytes(kSecRandomDefault, 16, $0.baseAddress!) }) == errSecSuccess else {
            input.sessionEnded()
            return
        }
        let sid = Message.newId()
        self.sid = sid
        keys = (ScreenProto.sessionKey(directionKey: codec.sendKey, salt: salt),
                ScreenProto.sessionKey(directionKey: codec.receiveKey, salt: salt))
        let l: NWListener
        do {
            let tcp = NWProtocolTCP.Options()
            tcp.noDelay = true
            l = try NWListener(using: NWParameters(tls: nil, tcp: tcp), on: .any)
        } catch {
            endSession(reason: "cannot listen: \(error)", notifyFold: false, isError: true)
            return
        }
        listener = l
        l.newConnectionHandler = { [weak self] conn in
            Task { @MainActor in self?.accept(conn, sid: sid) }
        }
        l.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in self?.listenerChanged(state, sid: sid, salt: salt) }
        }
        l.start(queue: .main)
        status = .connecting
        let t = DispatchWorkItem { [weak self] in
            Task { @MainActor in
                guard let self, self.sid == sid, self.link == nil else { return }
                self.endSession(reason: "\(self.peerName) did not connect", notifyFold: true, isError: true)
            }
        }
        timeout = t
        DispatchQueue.main.asyncAfter(deadline: .now() + ScreenProto.listenTimeout, execute: t)
    }

    private func listenerChanged(_ state: NWListener.State, sid: String, salt: Data) {
        guard self.sid == sid else { return }
        switch state {
        case .ready:
            guard let port = listener?.port?.rawValue else { return }
            let addrs = ScreenSharing.localIPv4Addresses()
            guard !addrs.isEmpty else { endSession(reason: "no network address", notifyFold: false, isError: true); return }
            let msg = Message.screenStart(from: deviceId, sid: sid, mode: .control, salt: salt, port: port, addrs: addrs)
            appLog.info("control: waiting on \(addrs.joined(separator: ","), privacy: .public):\(port, privacy: .public)")
            if sendToFold?(msg) != true {
                endSession(reason: "\(peerName) is not connected over Bluetooth", notifyFold: false, isError: true)
            }
        case .failed(let e):
            endSession(reason: "listener failed: \(e)", notifyFold: true, isError: true)
        default:
            break
        }
    }

    private func accept(_ conn: NWConnection, sid: String) {
        guard self.sid == sid, link == nil, let keys else { conn.cancel(); return }
        let candidate = ScreenLink(connection: conn, sendKey: keys.send, recvKey: keys.recv)
        candidate.start { [weak self] first in
            var hello: [String: Any]?
            if let (type, payload) = first, type == .hello,
               let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any],
               o["sid"] as? String == sid, o["mode"] as? String == ScreenProto.Mode.control.rawValue {
                hello = o
            }
            let accepted = hello
            Task { @MainActor in
                guard let self, let accepted, self.sid == sid, self.link == nil else {
                    appLog.error("control: rejected a connection (no valid HELLO)")
                    candidate.close("rejected")
                    return
                }
                self.begin(candidate, hello: accepted, sid: sid)
            }
        }
    }

    private func begin(_ link: ScreenLink, hello: [String: Any], sid: String) {
        self.link = link
        edgeCue.update(nil)
        listener?.cancel()
        listener = nil
        timeout?.cancel()
        timeout = nil
        link.onClose = { [weak self] reason in
            Task { @MainActor in
                guard let self, self.sid == sid else { return }
                self.endSession(reason: reason, notifyFold: false, isError: !reason.contains("ended the session"))
            }
        }
        let input = self.input
        let send: (ScreenProto.FrameType, Data) -> Void = { [weak link] t, p in link?.send(t, p) }
        link.onFrame = { [weak self] type, payload in
            guard type == .size, let s = Self.size(payload) else { return }
            DispatchQueue.main.async {
                guard self?.sid == sid else { return }
                input.sessionReady(width: s.w, height: s.h, dpi: s.dpi, send: send)
            }
        }
        guard let s = Self.size(hello) else {
            endSession(reason: "bad HELLO", notifyFold: true, isError: true)
            return
        }
        appLog.info("control: session started, Fold \(s.w, privacy: .public)x\(s.h, privacy: .public) dpi \(s.dpi, privacy: .public)")
        input.sessionReady(width: s.w, height: s.h, dpi: s.dpi, send: send)
        link.startReading()
        status = .connected
    }

    private static func size(_ payload: Data) -> (w: Int, h: Int, dpi: Int)? {
        guard let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] else { return nil }
        return size(o)
    }

    private static func size(_ o: [String: Any]) -> (w: Int, h: Int, dpi: Int)? {
        guard let w = o["w"] as? Int, let h = o["h"] as? Int, w > 0, h > 0 else { return nil }
        return (w, h, o["dpi"] as? Int ?? 420)
    }

    private func endSession(reason: String, notifyFold: Bool, isError: Bool) {
        guard let sid else { return }
        appLog.info("control: session ended: \(reason, privacy: .public)")
        edgeCue.update(nil)
        input.sessionEnded()
        if notifyFold { _ = sendToFold?(Message.screenStop(from: deviceId, sid: sid, reason: reason)) }
        self.sid = nil
        keys = nil
        timeout?.cancel()
        timeout = nil
        listener?.cancel()
        listener = nil
        link?.close(reason)
        link = nil
        if isError { lastError = reason }
        if enabled, input.isRunning { status = .ready }
    }
}
