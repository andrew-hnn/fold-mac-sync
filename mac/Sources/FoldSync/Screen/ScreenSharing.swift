import AppKit
import CoreGraphics
import CryptoKit
import Darwin
import FoldSyncCore
import Foundation
import Network
import Security

/// Screen sharing sessions (docs/protocol.md "Screen sharing"), started from the menu.
/// The Mac listens on a fresh TCP port only while waiting for the Fold, tells the Fold where over
/// BLE (`screen_start`), accepts the first connection whose HELLO decrypts with the session key,
/// and closes the listener. One session at a time.
@MainActor
final class ScreenSharing: ObservableObject {
    enum Phase: Equatable {
        case idle
        case waiting(ScreenProto.Mode)
        case active(ScreenProto.Mode)
    }

    @Published private(set) var phase: Phase = .idle {
        didSet { if phase != oldValue { onPhaseChange?(phase) } }
    }
    /// Universal Control pauses while any screen session runs.
    var onPhaseChange: ((Phase) -> Void)?
    @Published private(set) var lastError: String?
    /// Playback: false = low latency (each frame shown on arrival), true = smooth (frames paced
    /// `smoothBufferMs` behind arrival, hiding short Wi-Fi gaps). Applies to the next session.
    @Published var smooth: Bool = UserDefaults.standard.bool(forKey: "screenSmooth") {
        didSet { UserDefaults.standard.set(smooth, forKey: "screenSmooth") }
    }
    static let smoothBufferMs = 120
    /// Buffer of the session being set up or running.
    private var bufferMs = 0

    var deviceId = ""
    var peerName = "Fold"
    /// Sends over BLE; false if the Fold is not connected.
    var sendToFold: ((Message) -> Bool)?
    var codecProvider: (() -> MessageCodec?)?
    /// The Fold app's icon by pkg (from notifications or Handoff), for app mode's Dock icon.
    weak var transfers: Transfers?
    var appIconProvider: ((String) -> NSImage?)?

    private var sid: String?
    private var mode: ScreenProto.Mode = .mirror
    /// App mode: which notification's app, and its name for the window title.
    private var appTarget: (key: String?, pkg: String?, name: String?)?
    private var keys: (send: SymmetricKey, recv: SymmetricKey)?
    private var listener: NWListener?
    private var link: ScreenLink?
    private var timeout: DispatchWorkItem?
    private var extend: ExtendPipeline?
    private var mirror: MirrorPipeline?
    private var mirrorWindow: MirrorWindowController?
    /// The mirror session belongs to Fold Mirroring.app: it holds the Dock icon and quits when this ends.
    private var phoneApp = false

    var isRunning: Bool { phase != .idle }
    /// The Fold is a display, or is connecting as one.
    var isExtending: Bool { phase == .waiting(.extend) || phase == .active(.extend) }

    var statusText: String {
        switch phase {
        case .idle: return lastError.map { "Stopped: \($0)" } ?? "Off"
        case .waiting: return "Waiting for \(peerName)…"
        case .active(.extend): return "\(peerName) is a display"
        case .active(.mirror): return "Mirroring \(peerName)"
        case .active(.app): return "Showing \(appTarget?.name ?? "an app") from \(peerName)"
        case .active(.control): return "Controlling \(peerName)" // UniversalControl runs its own sessions
        }
    }

    /// A Fold notification was clicked: show its app, running on its own display on the Fold, in a window.
    func openApp(notifKey: String, pkg: String?, name: String?) {
        start(.app, target: (notifKey, pkg, name))
    }

    func start(_ mode: ScreenProto.Mode) { start(mode, target: nil) }

    /// Fold Mirroring.app was opened or clicked (foldsync://phone/open): show the Fold's screen in a
    /// window whose Dock icon is Fold Mirroring's. A running mirror session just comes to the front.
    func openPhone() {
        if case .active(.mirror) = phase, bringWindowToFront() {
            phoneApp = true
            PhoneApp.post(.shown)
            return
        }
        if case .waiting(.mirror) = phase {
            phoneApp = true
            return
        }
        start(.mirror, target: nil)
        phoneApp = true
        // start() can fail before a session exists (not paired): Fold Mirroring shows why and quits.
        if phase == .idle { phoneEnded(error: lastError ?? "could not start") }
    }

    /// Fold Mirroring.app quit: end its session (and only its session).
    func stopPhone() {
        guard phoneApp else { return }
        stop()
    }

    private func phoneEnded(error: String?) {
        guard phoneApp else { return }
        phoneApp = false
        PhoneApp.post(.closed, reason: error)
    }

    private func start(_ mode: ScreenProto.Mode, target: (key: String?, pkg: String?, name: String?)?) {
        stop(reason: "replaced by a new session", notifyFold: true, isError: false)
        appTarget = target
        lastError = nil
        guard let codec = codecProvider?() else { lastError = "not paired"; return }
        if mode == .extend {
            // One-time grants: Screen Recording (capture the virtual display), Accessibility (touch -> mouse).
            if !CGPreflightScreenCaptureAccess() { _ = CGRequestScreenCaptureAccess() }
            InputPoster.ensurePermission()
        }
        var salt = Data(count: 16)
        let ok = salt.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, 16, $0.baseAddress!) } == errSecSuccess
        guard ok else { lastError = "no randomness"; return }
        let sid = Message.newId()
        self.sid = sid
        self.mode = mode
        bufferMs = smooth ? Self.smoothBufferMs : 0
        keys = (ScreenProto.sessionKey(directionKey: codec.sendKey, salt: salt),
                ScreenProto.sessionKey(directionKey: codec.receiveKey, salt: salt))

        let l: NWListener
        do {
            // No Nagle: small P-frames must not wait for the Fold's delayed ACK (stutter).
            let tcp = NWProtocolTCP.Options()
            tcp.noDelay = true
            l = try NWListener(using: NWParameters(tls: nil, tcp: tcp), on: .any)
        } catch {
            fail("cannot listen: \(error)")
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
        phase = .waiting(mode)
        let t = DispatchWorkItem { [weak self] in
            Task { @MainActor in
                guard let self, self.sid == sid, case .waiting = self.phase else { return }
                self.stop(reason: "\(self.peerName) did not connect", notifyFold: true, isError: true)
            }
        }
        timeout = t
        DispatchQueue.main.asyncAfter(deadline: .now() + ScreenProto.listenTimeout, execute: t)
    }

    func stop() {
        stop(reason: "stopped on the Mac", notifyFold: true, isError: false)
    }

    /// FoldSync's Dock icon was clicked: bring the screen window forward. False if there is none.
    func bringWindowToFront() -> Bool {
        guard let mirrorWindow else { return false }
        mirrorWindow.bringToFront()
        return true
    }

    /// The screen window is the key window (Cmd-Q there closes it instead of quitting FoldSync).
    var windowIsKey: Bool { mirrorWindow?.isKeyWindow ?? false }

    /// `screen_stop` from the Fold (e.g. it could not start).
    func handleStop(_ msg: Message) {
        guard let s = msg.string("sid"), s == sid else { return }
        stop(reason: msg.string("reason") ?? "stopped on the Fold", notifyFold: false, isError: true)
    }

    // MARK: Private

    private func listenerChanged(_ state: NWListener.State, sid: String, salt: Data) {
        guard self.sid == sid else { return }
        switch state {
        case .ready:
            guard let port = listener?.port?.rawValue else { fail("no listener port"); return }
            let addrs = Self.localIPv4Addresses()
            guard !addrs.isEmpty else { fail("no network address"); return }
            let msg = Message.screenStart(from: deviceId, sid: sid, mode: mode, salt: salt, port: port, addrs: addrs,
                                          bufferMs: mode == .extend ? bufferMs : 0,
                                          notifKey: mode == .app ? appTarget?.key.flatMap { $0.isEmpty ? nil : $0 } : nil, pkg: mode == .app ? appTarget?.pkg : nil)
            appLog.info("screen: \(self.mode.rawValue, privacy: .public) waiting on \(addrs.joined(separator: ","), privacy: .public):\(port, privacy: .public)")
            if sendToFold?(msg) != true { fail("\(peerName) is not connected over Bluetooth") }
        case .failed(let e):
            fail("listener failed: \(e)")
        default:
            break
        }
    }

    private func accept(_ conn: NWConnection, sid: String) {
        guard self.sid == sid, link == nil, let keys else { conn.cancel(); return }
        let candidate = ScreenLink(connection: conn, sendKey: keys.send, recvKey: keys.recv)
        let mode = self.mode
        candidate.start { [weak self] first in
            // Validate HELLO on the link queue, then hop to main.
            var hello: [String: Any]?
            if let (type, payload) = first, type == .hello,
               let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any],
               o["sid"] as? String == sid, o["mode"] as? String == mode.rawValue {
                hello = o
            }
            let accepted = hello
            Task { @MainActor in
                guard let self, let accepted, self.sid == sid, self.link == nil else {
                    appLog.error("screen: rejected a connection (no valid HELLO)")
                    candidate.close("rejected")
                    return
                }
                self.begin(candidate, hello: accepted)
            }
        }
    }

    private func begin(_ link: ScreenLink, hello: [String: Any]) {
        self.link = link
        listener?.cancel()
        listener = nil
        timeout?.cancel()
        phase = .active(mode)
        let sid = self.sid
        link.onClose = { [weak self] reason in
            Task { @MainActor in
                guard let self, self.sid == sid else { return }
                self.stop(reason: reason, notifyFold: false, isError: !reason.contains("ended the session"))
            }
        }
        let w = hello["w"] as? Int ?? 0, h = hello["h"] as? Int ?? 0, dpi = hello["dpi"] as? Int ?? 374
        appLog.info("screen: \(self.mode.rawValue, privacy: .public) session started, Fold \(w, privacy: .public)x\(h, privacy: .public) dpi \(dpi, privacy: .public), buffer \(self.bufferMs, privacy: .public) ms")
        switch mode {
        case .extend:
            let p = ExtendPipeline(link: link)
            p.onFailure = { [weak self] reason in
                Task { @MainActor in if self?.sid == sid { self?.stop(reason: reason, notifyFold: true, isError: true) } }
            }
            link.onFrame = { [p] t, payload in p.handle(t, payload) }
            extend = p
            p.start(width: w, height: h, dpi: dpi, view: ExtendView(json: hello) ?? .extend,
                    supportsTouchBar: hello["touchBar"] as? Bool == true)
        case .control:
            // Universal Control sessions are UniversalControl's, never started here.
            fail("unexpected control session")
            return
        case .mirror, .app:
            let appIcon = mode == .app ? appTarget?.pkg.flatMap { appIconProvider?($0) } : nil
            let win = MirrorWindowController(
                title: mode == .app ? (appTarget?.name ?? "App") + " — \(peerName)" : peerName,
                dockIcon: appIcon.map { DockHandoff.dockImage(app: $0) },
                inDock: !(mode == .mirror && phoneApp))
            win.transfers = transfers
            if bufferMs > 0 { win.sink.enablePacing() }
            let p = MirrorPipeline(link: link, sink: win.sink, bufferUs: Int64(bufferMs) * 1000)
            p.onVideoSize = { [weak win] w, h in win?.setVideoSize(width: w, height: h) }
            win.onInput = { [weak link] t, payload in link?.send(t, payload) }
            win.setHidKeyboard(hello["kbd"] as? String == "hid")
            win.onClose = { [weak self] in self?.stop() }
            link.onFrame = { [p] t, payload in p.handle(t, payload) }
            mirror = p
            mirrorWindow = win
            win.setVideoSize(width: w, height: h)
            win.show()
            if mode == .mirror && phoneApp { PhoneApp.post(.shown) }
        }
        link.startReading()
    }

    private func fail(_ reason: String) {
        stop(reason: reason, notifyFold: true, isError: true)
    }

    private func stop(reason: String, notifyFold: Bool, isError: Bool) {
        guard let sid else { return }
        appLog.info("screen: session ended: \(reason, privacy: .public)")
        if notifyFold { _ = sendToFold?(Message.screenStop(from: deviceId, sid: sid, reason: reason)) }
        self.sid = nil
        keys = nil
        timeout?.cancel()
        timeout = nil
        listener?.cancel()
        listener = nil
        link?.close(reason)
        link = nil
        extend?.stop()
        extend = nil
        mirror = nil
        mirrorWindow?.close()
        mirrorWindow = nil
        phase = .idle
        lastError = isError ? reason : nil
        phoneEnded(error: lastError)
    }

    /// IPv4 addresses of interfaces that are up: Wi-Fi/Ethernet (en*) first, then others (Tailscale's utun last).
    static func localIPv4Addresses() -> [String] {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return [] }
        defer { freeifaddrs(head) }
        var en: [String] = [], other: [String] = [], tailnet: [String] = []
        var p: UnsafeMutablePointer<ifaddrs>? = first
        while let ifa = p {
            defer { p = ifa.pointee.ifa_next }
            let flags = Int32(ifa.pointee.ifa_flags)
            guard let sa = ifa.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET),
                  flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0 else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let addr = String(cString: host)
            let name = String(cString: ifa.pointee.ifa_name)
            if addr.hasPrefix("169.254.") { continue }
            if addr.hasPrefix("100.") { tailnet.append(addr) } else if name.hasPrefix("en") { en.append(addr) } else { other.append(addr) }
        }
        return en + other + tailnet
    }
}
