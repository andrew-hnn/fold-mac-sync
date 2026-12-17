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
///
/// The session's frames go over the Wi-Fi (TCP) when it works and over Bluetooth (BleControlLink) when
/// it doesn't: no usable address, the Fold can't connect, the link drops, or its PING round trips show
/// lag. A switch mid-session starts a new Bluetooth session and keeps the pointer where it is. After a
/// switch, new sessions use Bluetooth for `bleStickiness`, then try the Wi-Fi again.
@MainActor
final class UniversalControl: ObservableObject {
    enum Status: Equatable {
        case off
        case needsPermission
        /// Screen sharing is on: Universal Control waits until it ends.
        case paused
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

    /// Always use Bluetooth for Universal Control, never the Wi-Fi.
    @Published var bluetoothOnly: Bool = UserDefaults.standard.bool(forKey: "ucBluetoothOnly") {
        didSet { UserDefaults.standard.set(bluetoothOnly, forKey: "ucBluetoothOnly") }
    }

    /// A screen sharing session (extend, mirror, app) is running or starting; set by AppState. Universal
    /// Control turns off meanwhile (tap off, session ended) and comes back when it ends.
    var screenSharing = false {
        didSet {
            guard screenSharing != oldValue else { return }
            appLog.info("control: \(self.screenSharing ? "paused for" : "resumed after", privacy: .public) screen sharing")
            apply(userAction: false)
        }
    }

    /// The BLE central; set by AppState. Its control callbacks come here.
    weak var central: BleCentral? {
        didSet {
            central?.onControlFrame = { [weak self] data in self?.bleFrame(data) }
            central?.onControlWritable = { [weak self] in (self?.link as? BleControlLink)?.pump() }
            central?.onControlLost = { [weak self] in
                (self?.link as? BleControlLink)?.lost()
                self?.pendingBle = nil
            }
        }
    }

    @Published private(set) var status: Status = .off
    /// The running session goes over Bluetooth.
    @Published private(set) var overBluetooth = false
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
    private var link: ControlTransport?
    /// Bluetooth candidate for the session being set up: takes the Fold's HELLO on ctl.
    private var pendingBle: BleControlLink?
    private var quality = ControlLinkQuality()
    /// Until then, new sessions go straight to Bluetooth (the Wi-Fi was bad).
    private var preferBleUntil = Date.distantPast
    private static let bleStickiness: TimeInterval = 10 * 60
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
        case .paused: return "Paused while screen sharing is on"
        case .ready: return lastError.map { "Ready (last: \($0))" } ?? edgeHint
        case .connecting: return "Connecting to \(peerName)…"
        case .connected: return "Connected to \(peerName)" + via
        case .onFold: return "Controlling \(peerName)" + via
        }
    }

    private var via: String { overBluetooth ? " over Bluetooth" : "" }

    /// Input Monitoring was refused: moves on the Fold get macOS's acceleration as well as Android's.
    var rawMouseDenied: Bool { enabled && status != .needsPermission && !RawMouse.granted && !RawMouse.undetermined }

    func openInputMonitoringSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ListenEvent") {
            NSWorkspace.shared.open(url)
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
        guard !screenSharing else {
            endSession(reason: "Screen sharing started", notifyFold: true, isError: false)
            input.stop()
            status = .paused
            return
        }
        // The event tap swallows input, which needs Accessibility. Ask (system prompt) only when the
        // user turns the feature on, then wait for the grant.
        let trusted = AXIsProcessTrustedWithOptions([kAXTrustedCheckOptionPrompt.takeUnretainedValue(): userAction] as CFDictionary)
        if trusted, input.start(placement: placement, speed: speed) {
            // Raw mouse counts (before macOS's acceleration) need Input Monitoring: ask once, when the user
            // turns the feature on. Without it the Fold gets the accelerated moves.
            if userAction, RawMouse.undetermined { RawMouse.requestAccess() }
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
        quality = ControlLinkQuality()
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
        let sessionKeys = (send: ScreenProto.sessionKey(directionKey: codec.sendKey, salt: salt),
                           recv: ScreenProto.sessionKey(directionKey: codec.receiveKey, salt: salt))
        keys = sessionKeys
        let canBle = central?.canCarryControl == true
        pendingBle = canBle ? central.map { BleControlLink(central: $0, sendKey: sessionKeys.send, recvKey: sessionKeys.recv) } : nil
        status = .connecting
        armTimeout(sid: sid)
        if canBle, bluetoothOnly || Date() < preferBleUntil || ScreenSharing.localIPv4Addresses().isEmpty {
            // Bluetooth only: no listener; the Fold answers on ctl.
            appLog.info("control: starting over Bluetooth")
            let msg = Message.screenStart(from: deviceId, sid: sid, mode: .control, salt: salt, port: 0, addrs: [], ble: true)
            if sendToFold?(msg) != true {
                endSession(reason: "\(peerName) is not connected over Bluetooth", notifyFold: false, isError: true)
            }
            return
        }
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
    }

    private func armTimeout(sid: String) {
        timeout?.cancel()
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
            let ble = pendingBle != nil
            guard !addrs.isEmpty || ble else { endSession(reason: "no network address", notifyFold: false, isError: true); return }
            let msg = Message.screenStart(from: deviceId, sid: sid, mode: .control, salt: salt, port: port, addrs: addrs, ble: ble)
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

    /// A sealed frame on ctl: the Fold's HELLO for a Bluetooth session, or a frame of the running one.
    private func bleFrame(_ data: Data) {
        if let b = link as? BleControlLink { b.handle(data); return }
        guard let sid, link == nil, let candidate = pendingBle else { return }
        guard let (type, payload) = candidate.open(data), type == .hello,
              let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any],
              o["sid"] as? String == sid, o["mode"] as? String == ScreenProto.Mode.control.rawValue else {
            appLog.error("control: dropped a Bluetooth frame that wasn't this session's HELLO")
            pendingBle = nil
            return
        }
        begin(candidate, hello: o, sid: sid)
    }

    /// The Wi-Fi link is too slow or dropped: carry on over Bluetooth in a new session, keeping the
    /// pointer where it is (ControlInput resends it when the new session is ready).
    private func switchToBluetooth(_ why: String) {
        guard enabled, sid != nil, let old = link as? ScreenLink, central?.canCarryControl == true else { return }
        appLog.info("control: switching to Bluetooth (\(why, privacy: .public))")
        preferBleUntil = Date().addingTimeInterval(Self.bleStickiness)
        old.onClose = nil
        old.onRtt = nil
        old.close("switching to Bluetooth")
        link = nil
        sid = nil
        keys = nil
        timeout?.cancel()
        timeout = nil
        startSession()
    }

    private func begin(_ link: ControlTransport, hello: [String: Any], sid: String) {
        self.link = link
        pendingBle = nil
        overBluetooth = link is BleControlLink
        edgeCue.update(nil)
        listener?.cancel()
        listener = nil
        timeout?.cancel()
        timeout = nil
        link.onClose = { [weak self] reason in
            Task { @MainActor in
                guard let self, self.sid == sid else { return }
                let ended = reason.contains("ended the session")
                if !ended, self.link is ScreenLink, self.central?.canCarryControl == true {
                    self.switchToBluetooth(reason)
                } else {
                    self.endSession(reason: reason, notifyFold: false, isError: !ended)
                }
            }
        }
        if let tcp = link as? ScreenLink, !bluetoothOnly {
            tcp.onRtt = { [weak self] rtt in
                Task { @MainActor in
                    guard let self, self.sid == sid, self.link === tcp else { return }
                    if self.quality.feed(rtt: rtt) {
                        self.switchToBluetooth("Wi-Fi round trip \(Int(rtt * 1000)) ms")
                    }
                }
            }
        }
        let input = self.input
        let send: (ScreenProto.FrameType, Data) -> Void = { [weak link] t, p in link?.send(t, p, droppable: false) }
        let foldExits = hello["exit"] as? String == "fold"
        link.onFrame = { [weak self] type, payload in
            if type == .pointerExit, let f = ControlMove.exitFraction(payload) {
                DispatchQueue.main.async {
                    guard self?.sid == sid else { return }
                    input.foldExited(fraction: f)
                }
                return
            }
            guard type == .size, let s = Self.size(payload) else { return }
            DispatchQueue.main.async {
                guard self?.sid == sid else { return }
                input.sessionReady(width: s.w, height: s.h, dpi: s.dpi, foldExits: foldExits, send: send)
            }
        }
        guard let s = Self.size(hello) else {
            endSession(reason: "bad HELLO", notifyFold: true, isError: true)
            return
        }
        appLog.info("control: session started\(self.via, privacy: .public), Fold \(s.w, privacy: .public)x\(s.h, privacy: .public) dpi \(s.dpi, privacy: .public)")
        input.sessionReady(width: s.w, height: s.h, dpi: s.dpi, foldExits: foldExits, send: send)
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
        pendingBle = nil
        overBluetooth = false
        if isError { lastError = reason }
        if enabled, input.isRunning { status = .ready }
    }
}
