import AppKit
import AVFoundation
import FoldSyncCore
import Foundation
import os
import Security
#if compiler(>=6.2)
import WidgetKit
#endif

let appLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "app")

enum PairingState: Equatable {
    case unpaired
    case waitingForPhone
    case paired(name: String)
}

/// What the menu shows for the instant hotspot (protocol v4).
enum HotspotPhase: Equatable {
    case off
    /// `hotspot` sent, waiting for `hotspot_state`.
    case requesting(on: Bool)
    /// The Fold's hotspot is on; joining it.
    case joining
    case joined
    /// Turned on on the phone; this Mac hasn't been asked to join it.
    case onPhone
    /// On, but the Mac can't join by itself (no Location access or the join failed).
    case onNotJoined(String)
    case error(String)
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
        static let mirrorNotifications = "mirrorNotifications"
        static let notifCountDay = "notifCountDay"
        static let notifCount = "notifCount"
        static let mirrorCalls = "mirrorCalls"
        /// Legacy Bluetooth hands-free (HFP); a new key so it starts off for everyone (macOS refuses SCO).
        static let useMacForCallAudio = "useHandsFreeLegacy"
        static let hearCallsOnMac = "hearCallsOnMac"
        static let useMacMicInCalls = "useMacMicInCalls"
        static let handsFreeAddress = "handsFreeAddress"
        static let handoffInDock = "handoffInDock"
        static let handoffToFold = "handoffToFold"
        static let filesOnFold = "filesOnFold"
        static let batteryOnFold = "batteryOnFold"
    }

    @Published private(set) var pairing: PairingState = .unpaired
    @Published private(set) var ble: BleState = .off
    /// Only set while a pairing QR is on screen (it contains the key).
    @Published private(set) var pairURI: String?
    @Published var paused = false {
        didSet {
            defaults.set(paused, forKey: Keys.paused)
            if paused { transfers.pauseClipboard() }
            macHandoff.enabled = handoffToFold && !paused
        }
    }
    /// v2: show the Fold's notifications on the Mac. When off, incoming `notif` is ignored.
    @Published var mirrorNotifications = true {
        didSet {
            defaults.set(mirrorNotifications, forKey: Keys.mirrorNotifications)
            if !mirrorNotifications { live.clear() }
        }
    }
    /// v6: show the app open on the Fold as a temporary Dock icon (Handoff-style).
    @Published var handoffInDock = true {
        didSet {
            defaults.set(handoffInDock, forKey: Keys.handoffInDock)
            dockHandoff.enabled = handoffInDock
        }
    }
    @Published var handoffToFold = true {
        didSet {
            defaults.set(handoffToFold, forKey: Keys.handoffToFold)
            macHandoff.enabled = handoffToFold && !paused
        }
    }
    /// The Mac's files in Android's Files app. Off at first.
    @Published var filesOnFold = false {
        didSet {
            defaults.set(filesOnFold, forKey: Keys.filesOnFold)
            files.enabled = filesOnFold
        }
    }
    /// v3: show the Fold's calls (Answer / Decline / Hang up). When off, incoming `call` is ignored.
    @Published var mirrorCalls = true {
        didSet {
            defaults.set(mirrorCalls, forKey: Keys.mirrorCalls)
            if !mirrorCalls { clearCalls() }
        }
    }
    /// Optional: answer over Bluetooth hands-free (HFP) so call audio uses the Mac's mic and speakers.
    @Published var useMacForCallAudio = false {
        didSet {
            defaults.set(useMacForCallAudio, forKey: Keys.useMacForCallAudio)
            phoneMarked = false // the Fold is asked again, for the other use of the link
            defer { sendMacBattery() }
            if useMacForCallAudio, handsFreeAddress == nil, let guess = HandsFree.guessFoldAddress() {
                handsFreeAddress = guess // its didSet applies the change
            } else {
                applyHandsFree()
            }
        }
    }
    /// Classic Bluetooth address of the Fold for HFP (from IOBluetoothDevice.pairedDevices()).
    @Published var handsFreeAddress: String? = nil {
        didSet {
            defaults.set(handsFreeAddress, forKey: Keys.handsFreeAddress)
            if oldValue != handsFreeAddress { applyHandsFree() }
        }
    }
    @Published private(set) var handsFreeStatus: HandsFree.Status = .off
    /// This Mac's battery in the Fold's Battery widget. Off at first.
    @Published var batteryOnFold = false {
        didSet {
            defaults.set(batteryOnFold, forKey: Keys.batteryOnFold)
            phoneMarked = false
            phoneMarkError = nil
            applyHandsFree() // off: the link goes before the Fold hears of it
            sendMacBattery()
        }
    }
    /// A Mac without a battery has no switch.
    let hasBattery = MacBattery.read() != nil
    private let batteryWatcher = MacBatteryWatcher()
    /// The Fold said that it won't use this Mac for calls. Without the call switch, only then is the link opened.
    @Published private(set) var phoneMarked = false
    @Published private(set) var phoneMarkError: String?
    private var sentBattery: MacBatteryReport?
    /// v5: allow a call's audio on the Mac (streamed by the Fold over Wi-Fi). Only calls answered on the Mac,
    /// or moved with "Move audio to Mac", stream; others stay on the Fold.
    @Published var hearCallsOnMac = true {
        didSet {
            defaults.set(hearCallsOnMac, forKey: Keys.hearCallsOnMac)
            guard hearCallsOnMac != oldValue else { return }
            if hearCallsOnMac {
                if let id = activeCallId, callRoute.wantsMac(id) { offerCallAudio(callId: id) }
            } else {
                callAudio.stop(reason: "turned off")
            }
        }
    }
    /// v5, experimental: send the Mac's mic into the call (the Fold injects it into the uplink).
    @Published var useMacMicInCalls = false {
        didSet {
            defaults.set(useMacMicInCalls, forKey: Keys.useMacMicInCalls)
            guard useMacMicInCalls != oldValue else { return }
            if useMacMicInCalls, AVCaptureDevice.authorizationStatus(for: .audio) == .notDetermined {
                AVCaptureDevice.requestAccess(for: .audio) { ok in
                    appLog.info("microphone access granted=\(ok, privacy: .public)")
                }
            }
            if let id = activeCallId, hearCallsOnMac, callRoute.wantsMac(id) {
                callAudio.expect(call: id, mic: useMacMicInCalls)
            }
        }
    }
    @Published private(set) var callAudioStatus: CallAudio.Status = .off
    private let callAudio = CallAudio()
    /// Calls whose audio belongs on the Mac (answered here or moved here).
    @Published private(set) var callRoute = CallAudioRoute()
    /// Calls in progress on the Fold, by id.
    @Published private(set) var calls: [String: CallInfo] = [:]

    /// v4: the Fold's hotspot is on, or was just asked for. The Fold reports every change, including ones made on
    /// the phone itself.
    @Published private(set) var hotspotWanted = false { didSet { publishHotspotControl() } }
    @Published private(set) var hotspotPhase: HotspotPhase = .off { didSet { publishHotspotControl() } }
    /// What Control Centre was last told (nil: nothing yet, so a state left by an earlier run is replaced).
    private var hotspotControl: HotspotControlState?
    private let hotspot = HotspotController()
    /// Latest `on` state from the Fold, kept until joined (contains the passphrase; never logged).
    private var hotspotNetwork: HotspotState?
    /// The user asked this Mac for the hotspot, so join it even if it was turned on on the phone.
    private var hotspotJoinAsked = false
    /// Bumped per request and per answer; a stale 45 s timeout sees a different value and does nothing.
    private var hotspotRequestGen = 0
    /// URLs (foldsync://hotspot/...) that arrived before this object existed.
    static var pendingURLs: [URL] = []
    static weak var current: AppState?

    /// Distinct Fold notifications mirrored today (updates to the same key count once).
    @Published private(set) var notifsToday = 0

    let deviceId: String
    let macName: String = Host.current().localizedName ?? "Mac"

    private let defaults = UserDefaults.standard
    private var codec: MessageCodec?
    private var recentIds = RecentIds()
    private var loopGuard = LoopGuard()
    private let central = BleCentral()
    let transfers = Transfers()
    private let files = FileServer()
    private let watcher = ClipboardWatcher()
    private let notifier = Notifier()
    /// v7: the Fold's live cards (timers, navigation, ...) as Live Activities / menu items.
    let live = LiveController()
    private let handsFree = HandsFree()
    private let dockHandoff = DockHandoff()
    private let macHandoff = MacHandoffSource()
    private let pairWindow: PairWindowController
    private let settingsWindow = SettingsWindowController()
    /// Screen sharing (v3): Fold as a display, or the Fold mirrored in a window.
    let screen = ScreenSharing()
    /// Universal Control (v8): this Mac's keyboard and mouse on the Fold, past the screen edge.
    let control = UniversalControl()
    /// Unlocks this Mac with the paired watch.
    let watchUnlock = WatchUnlocker()
    /// Keys counted today (in memory; a restart may count an update of an older key again).
    private var countedKeys = Set<String>()
    /// Automation hook (Shortcuts, scripts): see "Automation" in README.md.
    static let screenNotification = Notification.Name("io.github.andrewhnn.foldsync.screen")
    private var screenObserver: NSObjectProtocol?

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
        defaults.register(defaults: [Keys.mirrorNotifications: true])
        mirrorNotifications = defaults.bool(forKey: Keys.mirrorNotifications)
        defaults.register(defaults: [Keys.mirrorCalls: true])
        mirrorCalls = defaults.bool(forKey: Keys.mirrorCalls)
        handsFreeAddress = defaults.string(forKey: Keys.handsFreeAddress)
        useMacForCallAudio = defaults.bool(forKey: Keys.useMacForCallAudio)
        batteryOnFold = defaults.bool(forKey: Keys.batteryOnFold)
        defaults.register(defaults: [Keys.hearCallsOnMac: true])
        hearCallsOnMac = defaults.bool(forKey: Keys.hearCallsOnMac)
        useMacMicInCalls = defaults.bool(forKey: Keys.useMacMicInCalls)
        defaults.register(defaults: [Keys.handoffInDock: true, Keys.handoffToFold: true])
        handoffInDock = defaults.bool(forKey: Keys.handoffInDock)
        dockHandoff.enabled = handoffInDock
        handoffToFold = defaults.bool(forKey: Keys.handoffToFold)
        macHandoff.enabled = handoffToFold && !paused
        macHandoff.send = { [weak self] type, body in
            guard let self else { return }
            self.send(Message(t: type, from: self.deviceId, body: body))
        }
        if defaults.string(forKey: Keys.notifCountDay) == Self.dayString() {
            notifsToday = defaults.integer(forKey: Keys.notifCount)
        }

        central.onStateChange = { [weak self] s in
            self?.ble = s
            if s != .connected {
                self?.transfers.setSupported(false)
                self?.dockHandoff.linkDown()
                self?.macHandoff.connected = false
            }
            self?.live.linkChanged(up: s == .connected)
        }
        dockHandoff.sendOpen = { [weak self] pkg in
            guard let self else { return false }
            return self.send(Message.handoffOpen(from: self.deviceId, pkg: pkg))
        }
        dockHandoff.sendIconRequest = { [weak self] pkg, hash in
            guard let self else { return false }
            return self.send(Message.handoffIconRequest(from: self.deviceId, pkg: pkg, hash: hash))
        }
        dockHandoff.fallbackIcon = { [weak self] pkg in
            self?.notifier.icon(pkg: pkg).flatMap { NSImage(data: $0) }
        }
        central.onReady = { [weak self] in self?.sendHello() }
        central.onEnvelope = { [weak self] data in self?.handleEnvelope(data) }
        files.deviceId = deviceId
        files.send = { [weak self] msg in self?.send(msg) ?? false }
        files.codec = { [weak self] in self?.codec }
        filesOnFold = defaults.bool(forKey: Keys.filesOnFold)
        files.enabled = filesOnFold
        transfers.deviceId = deviceId
        transfers.send = { [weak self] msg in self?.send(msg) ?? false }
        transfers.codec = { [weak self] in self?.codec }
        transfers.canPublishClip = { [weak self] in self?.paused == false }
        transfers.onPublishedClip = { [weak self] in self?.watcher.ignoreCurrent() }
        watcher.onChange = { [weak self] in self?.transfers.clipboardChanged() }
        watcher.imagesEnabled = { [weak self] in self?.transfers.supported == true && self?.paused == false }
        watcher.filesEnabled = { [weak self] in self?.transfers.fileClipboardSupported == true && self?.paused == false }
        watcher.onImage = { [weak self] data, mime in
            guard self?.paused == false else { return }
            self?.transfers.addImage(data, mime: mime)
        }
        watcher.onFile = { [weak self] url in
            self?.transfers.addFile(url, purpose: .fileClipboard)
        }
        screen.transfers = transfers
        watcher.onText = { [weak self] text in self?.handleLocalCopy(text) }
        notifier.onUserDismiss = { [weak self] key in self?.handleUserDismiss(key) }
        notifier.onUserReply = { [weak self] key, text in self?.handleUserReply(key: key, text: text) }
        notifier.onOpenApp = { [weak self] key, pkg, app in self?.screen.openApp(notifKey: key, pkg: pkg, name: app) }
        notifier.onCallAction = { [weak self] id, action in self?.handleCallAction(id: id, action: action) }
        notifier.onMoveAudioToMac = { [weak self] id in self?.moveAudioToMac(callId: id) }
        handsFree.onStatus = { [weak self] s in
            self?.handsFreeStatus = s
            // Later: this can be called from inside configure().
            Task { @MainActor [weak self] in self?.handsFreeChanged(s) }
        }
        callAudio.onStatus = { [weak self] s in self?.callAudioStatus = s }
        hotspot.onLocationChange = { [weak self] status in self?.hotspotLocationChanged(status) }

        screen.deviceId = deviceId
        screen.sendToFold = { [weak self] msg in self?.send(msg) ?? false }
        screen.codecProvider = { [weak self] in self?.codec }
        if let name = defaults.string(forKey: Keys.peerName) { screen.peerName = name }
        screen.appIconProvider = { [weak self] pkg in
            guard let self else { return nil }
            if let image = self.dockHandoff.icons[pkg] { return image }
            return self.notifier.icon(pkg: pkg).flatMap { NSImage(data: $0) }
        }

        // `object` is the command: "extend", "mirror", "stop", or the playback setting "smooth" / "low-latency". Posted with
        // DistributedNotificationCenter by any local process (no payload, nothing secret).
        control.deviceId = deviceId
        control.sendToFold = { [weak self] msg in self?.send(msg) ?? false }
        control.codecProvider = { [weak self] in self?.codec }
        control.central = central
        screen.onPhaseChange = { [weak self] phase in self?.control.screenSharing = phase != .idle }
        if let name = defaults.string(forKey: Keys.peerName) { control.peerName = name }
        control.resume()

        screenObserver = DistributedNotificationCenter.default().addObserver(
            forName: Self.screenNotification, object: nil, queue: .main
        ) { [weak self] note in
            let command = note.object as? String
            MainActor.assumeIsolated { self?.handleScreenCommand(command) }
        }

        loadPairing()
        watcher.start()
        // Delegate + dismiss category only; permission is requested when the first `notif` arrives.
        notifier.setUp()
        applyHandsFree()
        if hasBattery {
            batteryWatcher.onChange = { [weak self] in self?.sendMacBattery(onlyChanges: true) }
            batteryWatcher.start()
            // The Fold removes what it was told 2 hours ago, also when nothing changed since.
            Timer.scheduledTimer(withTimeInterval: 30 * 60, repeats: true) { [weak self] _ in
                Task { @MainActor [weak self] in self?.sendMacBattery() }
            }
        }

        live.endStaleActivities()

        publishHotspotControl()
        AppState.current = self
        let urls = AppState.pendingURLs
        AppState.pendingURLs.removeAll()
        for url in urls { handleURL(url) }
    }

    private func handleScreenCommand(_ command: String?) {
        appLog.info("screen: automation command \(command ?? "nil", privacy: .public)")
        switch command {
        case "stop": screen.stop()
        case "phone-stop": screen.stopPhone()
        case "smooth": screen.smooth = true
        case "low-latency": screen.smooth = false
        case let c? where c.hasPrefix("app:"):
            // "app:<package>": like clicking a notification of that app (testing without a notification).
            let pkg = String(c.dropFirst(4))
            screen.openApp(notifKey: "", pkg: pkg, name: pkg)
        case let c?: if let mode = ScreenProto.Mode(rawValue: c) { screen.start(mode) }
        case nil: break
        }
    }

    /// `screen_ask` from the Fold (Gemini on the phone, through its AppFunctions): same as the menu items.
    private func handleScreenAsk(_ mode: String?) {
        appLog.info("screen: Fold asked for \(mode ?? "nil", privacy: .public)")
        switch mode {
        case "extend": if !screen.isExtending { screen.start(.extend) }
        case "mirror": openPhone()
        case "stop": if screen.isRunning { screen.stop() }
        default: break
        }
    }

    // MARK: Pairing

    /// Reads the pairing key off the main thread: a keychain access prompt (another build saved the
    /// item) must not freeze the app; BLE starts once the key arrives.
    private func loadPairing() {
        let account = Keys.keychainPairKey
        var loaded = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) {
            if !loaded {
                appLog.error("keychain: pairing key not read after 3 s; macOS is probably showing a keychain access prompt for Bridge (choose Always Allow)")
            }
        }
        DispatchQueue.global(qos: .userInitiated).async {
            let key = Keychain.load(account: account)
            Task { @MainActor [weak self] in
                loaded = true
                self?.applyPairing(key)
            }
        }
    }

    private func applyPairing(_ key: Data?) {
        defer {
            // Open the call-audio listener now (ephemeral port, no Bonjour) so a firewall prompt, if any,
            // comes up before the first call rather than during it.
            if hearCallsOnMac, codec != nil { callAudio.ensureListening { _ in } }
        }
        guard let key, key.count == 32 else {
            pairing = .unpaired
            central.setEnabled(false)
            callAudio.configure(pairKey: nil)
            return
        }
        codec = MessageCodec(pairKey: key, role: .mac)
        callAudio.configure(pairKey: key)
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
        callAudio.configure(pairKey: key)
        recentIds = RecentIds()
        files.end("paired anew")
        pairing = .waitingForPhone
        pairURI = PairInfo(macDeviceId: deviceId, name: macName, pairKey: key).uri
        central.restart()
        pairWindow.show(state: self)
    }

    /// "Use my phone": Fold Mirroring.app when it is installed (its own Dock icon), else the Fold's screen in
    /// a FoldSync window as before.
    func openPhone() {
        if !PhoneApp.open() { screen.start(.mirror) }
    }

    /// A URL may have just launched FoldSync (Fold Mirroring, a Control Centre shortcut): give the Bluetooth
    /// link up to 10 s to come up before asking the Fold for its screen.
    private func whenConnected(tries: Int = 20, _ action: @escaping @MainActor () -> Void) {
        if ble == .connected || tries == 0 || pairing == .unpaired {
            action()
            return
        }
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 500_000_000)
            self?.whenConnected(tries: tries - 1, action)
        }
    }

    func openSettings() {
        settingsWindow.show(state: self)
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
        case FilesProtocol.open:
            files.handle(msg)
        case TransferProtocol.request, TransferProtocol.cancel:
            transfers.handle(msg)
        case MessageType.clip:
            if let text = msg.string("text") { applyClip(text) }
        case MessageType.notif:
            if let payload = NotifPayload(message: msg) { showNotif(payload) }
        case ScreenProto.screenStop:
            screen.handleStop(msg)
            control.handleStop(msg)
        case ScreenProto.screenAsk:
            handleScreenAsk(msg.string("mode"))
        case MessageType.call:
            if let call = CallInfo(message: msg) { handleCall(call) }
        case MessageType.macBatteryState:
            // With the switch off, or on a call link, there is nothing to wait for.
            if batteryOnFold, !useMacForCallAudio, let state = MacBatteryState(message: msg) {
                phoneMarked = state.marked
                phoneMarkError = state.error
                applyHandsFree()
            }
        case MessageType.hotspotState:
            if let s = HotspotState(message: msg) { handleHotspotState(s) }
        case MessageType.live:
            let event = LivePayload.event(from: msg)
            // No card content in the log, only what happened.
            switch event {
            case .update(let p)?: appLog.info("live update clock=\(p.clock != nil, privacy: .public) actions=\(p.actions.count, privacy: .public) mirror=\(self.mirrorNotifications, privacy: .public)")
            case .ended?: appLog.info("live ended")
            case nil: appLog.error("live: unparsable body")
            }
            if mirrorNotifications, let event { live.apply(event) }
        case MessageType.notifDismiss:
            if let key = msg.notifDismissKey { notifier.remove(key: key) }
        case MacHandoffProtocol.open:
            macHandoff.open(msg)
        case MessageType.handoff:
            if let update = HandoffUpdate(message: msg) { dockHandoff.update(update) }
        case MessageType.handoffTarget:
            if let target = HandoffTarget(message: msg) { dockHandoff.target(target) }
        case MessageType.handoffIcon:
            if let icon = HandoffIcon(message: msg) { dockHandoff.iconArrived(icon) }
        default:
            break // ack, ping and unknown types are ignored
        }
    }

    // MARK: Handoff (v6)

    /// FoldSync's Dock icon was clicked. It shows while a screen window is open (that window comes forward)
    /// or while an app is open on the Fold (Handoff: open it on the Mac).
    func dockClicked() {
        if screen.bringWindowToFront() { return }
        dockHandoff.clicked()
    }

    // MARK: Notifications (v2)

    private func showNotif(_ payload: NotifPayload) {
        guard mirrorNotifications else { return }
        notifier.show(payload)
        countNotif(key: payload.key)
    }

    private func countNotif(key: String) {
        let today = Self.dayString()
        if defaults.string(forKey: Keys.notifCountDay) != today {
            defaults.set(today, forKey: Keys.notifCountDay)
            countedKeys.removeAll()
            notifsToday = 0
        }
        guard countedKeys.insert(key).inserted else { return }
        notifsToday += 1
        defaults.set(notifsToday, forKey: Keys.notifCount)
    }

    /// The menu re-reads this when opened, so a count from yesterday is not shown after midnight.
    var notifsTodayText: String {
        let n = defaults.string(forKey: Keys.notifCountDay) == Self.dayString() ? notifsToday : 0
        return n == 1 ? "1 today" : "\(n) today"
    }

    private static func dayString(_ date: Date = Date()) -> String {
        let c = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return "\(c.year ?? 0)-\(c.month ?? 0)-\(c.day ?? 0)"
    }

    // MARK: Instant hotspot (v4)

    /// The menu toggle, the URL scheme and Shortcuts end up here.
    func setHotspot(_ on: Bool) {
        guard case .paired = pairing, central.isReady else {
            hotspotWanted = false
            hotspotPhase = .error("Phone not connected")
            return
        }
        // Location lets CoreWLAN see SSIDs; asked once, on the first press only.
        if on { hotspot.requestLocationIfNeeded() }
        hotspotWanted = on
        hotspotJoinAsked = on
        if !on { hotspotNetwork = nil }
        guard send(Message.hotspot(from: deviceId, on: on)) else {
            hotspotWanted = false
            hotspotPhase = .error("Phone not connected")
            return
        }
        appLog.info("hotspot on=\(on, privacy: .public) sent")
        hotspotPhase = .requesting(on: on)
        hotspotRequestGen += 1
        let gen = hotspotRequestGen
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 45_000_000_000)
            guard let self, self.hotspotRequestGen == gen, case .requesting = self.hotspotPhase else { return }
            self.hotspotPhase = .error("No answer from the phone")
            if on { self.hotspotWanted = false }
        }
    }

    func handleURL(_ url: URL) {
        // foldsync://phone/open from Fold Mirroring.app (see PhoneApp).
        if url.host == "phone" {
            appLog.info("phone URL \(url.path, privacy: .public)")
            if url.path == "/stop" {
                screen.stopPhone()
            } else {
                whenConnected { [weak self] in self?.screen.openPhone() }
            }
            return
        }
        // foldsync://display/toggle|on|off: "Use as display" from Shortcuts / a Control Centre shortcut.
        if let cmd = DisplayURLCommand(url: url) {
            appLog.info("display URL \(url.path, privacy: .public)")
            if cmd.resolve(current: screen.isExtending) {
                if !screen.isExtending { whenConnected { [weak self] in self?.screen.start(.extend) } }
            } else if screen.isExtending {
                screen.stop()
            }
            return
        }
        if let a = LiveActionURL(url: url) {
            appLog.info("live action URL \(a.index, privacy: .public)")
            sendLiveAction(key: a.key, index: a.index)
            return
        }
        guard let cmd = HotspotURLCommand(url: url) else {
            appLog.info("ignoring URL with host \(url.host ?? "-", privacy: .public)")
            return
        }
        whenConnected { [weak self] in
            guard let self else { return }
            self.setHotspot(cmd.resolve(current: self.hotspotWanted))
            // Control Centre already shows what was asked for: correct it even if nothing changed here.
            self.publishHotspotControl(force: true)
        }
    }

    /// Keeps Control Centre's hotspot control (ControlExtension/) in step.
    func publishHotspotControl(force: Bool = false) {
        let now = hotspotWanted ? HotspotControlState(on: true, status: hotspotControlText) : .off
        guard force || now != hotspotControl else { return }
        hotspotControl = now
        guard now.save() else { return }
        #if compiler(>=6.2)
        if #available(macOS 26.0, *) { ControlCenter.shared.reloadControls(ofKind: HotspotControlState.kind) }
        #endif
    }

    /// Short, and without the network's name (hotspotText can contain it).
    private var hotspotControlText: String {
        switch hotspotPhase {
        case .onNotJoined: return "On, not joined"
        case .off, .error, .onPhone: return "On"
        default: return hotspotText
        }
    }

    private func handleHotspotState(_ s: HotspotState) {
        hotspotRequestGen += 1
        // Outcome only: no SSID or passphrase in the log.
        appLog.info("hotspot_state on=\(s.on, privacy: .public) error=\(s.error != nil, privacy: .public)")
        guard s.on else {
            hotspotWanted = false
            hotspotJoinAsked = false
            hotspotNetwork = nil
            hotspotPhase = s.error.map { HotspotPhase.error($0) } ?? .off
            return
        }
        hotspotWanted = true
        if let error = s.error {
            // Still on although it was asked to turn off.
            hotspotPhase = .onNotJoined(error)
        } else if s.byPhone, !hotspotJoinAsked || s.pass.isEmpty {
            // Not asked for, or only a change report (the Fold's answer to a request has the passphrase).
            hotspotNetwork = nil
            hotspotPhase = !s.ssid.isEmpty && HotspotController.currentSSID() == s.ssid ? .joined : .onPhone
        } else {
            hotspotJoinAsked = false
            hotspotNetwork = s
            joinHotspotIfPossible()
        }
    }

    private func joinHotspotIfPossible() {
        guard hotspotWanted, let net = hotspotNetwork else { return }
        switch hotspot.locationStatus {
        case .notDetermined:
            // Waiting for the user to answer the Location prompt (hotspotLocationChanged retries).
            hotspot.requestLocationIfNeeded()
            hotspotPhase = .onNotJoined("Allow Location to join automatically")
            return
        case .denied:
            // Still try: a named scan can work without SSIDs; else the user picks it in the Wi-Fi menu.
            break
        case .authorized:
            break
        }
        if HotspotController.currentSSID() == net.ssid, !net.ssid.isEmpty {
            hotspotPhase = .joined
            return
        }
        hotspotPhase = .joining
        hotspot.join(ssid: net.ssid, pass: net.pass) { [weak self] result in
            guard let self, self.hotspotWanted else { return }
            switch result {
            case .joined:
                self.hotspotPhase = .joined
            case .failed(let why):
                let hint = self.hotspot.locationStatus == .denied
                    ? "Join \(net.ssid) in the Wi-Fi menu (Location is off for Bridge)"
                    : "Join failed: \(why)"
                self.hotspotPhase = .onNotJoined(hint)
            }
        }
    }

    private func hotspotLocationChanged(_ status: HotspotController.LocationStatus) {
        if status != .notDetermined, case .onNotJoined = hotspotPhase { joinHotspotIfPossible() }
    }

    var hotspotText: String {
        switch hotspotPhase {
        case .off: return "Off"
        case .requesting(let on): return on ? "Turning on…" : "Turning off…"
        case .joining: return "Joining…"
        case .joined: return "Connected"
        case .onPhone: return "Turned on on the phone"
        case .onNotJoined(let why): return "On — \(why)"
        case .error(let why): return why
        }
    }

    // MARK: Calls (v3)

    private func handleCall(_ call: CallInfo) {
        if call.state == .ended {
            calls[call.id] = nil
            callRoute.ended(call.id)
            if !calls.values.contains(where: { $0.state == .active }) { callAudio.stop(reason: "call ended") }
            notifier.showCall(call) // removes it (also when mirroring calls is off)
            notifier.removeStaleCallNotifications(keeping: Set(calls.keys))
            appLog.info("call ended")
            return
        }
        guard mirrorCalls else { return }
        let repeated = calls[call.id] == call // the Fold can send the same state twice
        calls[call.id] = call
        // Also on a repeat: after a BLE reconnect the Fold re-sends the active call; offer again if not streaming.
        if callRoute.shouldOffer(callId: call.id, active: call.state == .active, enabled: hearCallsOnMac,
                                 streaming: callAudioStatus == .streaming) {
            offerCallAudio(callId: call.id)
        }
        if repeated { return }
        notifier.showCall(call)
        // No number or name in the log.
        appLog.info("call \(call.state.rawValue, privacy: .public) dir=\(call.dir.rawValue, privacy: .public)")
        if call.state == .ringing, useMacForCallAudio { handsFree.connect() }
    }

    /// The active call's id, for the menu's "Move audio" button.
    var activeCallId: String? {
        calls.values.first(where: { $0.state == .active })?.id
    }

    /// v5: listen (ephemeral port) and tell the Fold where, over BLE. The Fold connects and streams.
    private func offerCallAudio(callId: String) {
        guard codec != nil, central.isReady else { return }
        callAudio.ensureListening { [weak self] port in
            guard let self else { return }
            guard let port else {
                self.callAudioStatus = .failed("Could not open a local port")
                return
            }
            guard self.hearCallsOnMac, self.callRoute.wantsMac(callId),
                  self.calls[callId]?.state == .active else { return }
            let addrs = CallAudio.localIPv4Addresses()
            guard !addrs.isEmpty else {
                appLog.info("audio_offer: no IPv4 address")
                self.callAudioStatus = .failed("Mac is not on a Wi-Fi/LAN network")
                return
            }
            let mic = self.useMacMicInCalls
            self.callAudio.expect(call: callId, mic: mic)
            let offer = AudioOffer(addrs: addrs, port: port, call: callId, mic: mic)
            let ok = self.send(Message.audioOffer(from: self.deviceId, offer))
            // Counts only: no addresses in the log.
            appLog.info("audio_offer addrs=\(addrs.count, privacy: .public) mic=\(mic, privacy: .public) sent=\(ok, privacy: .public)")
        }
    }

    /// "Move audio to Mac": stream the current call's audio to the Mac.
    func moveAudioToMac(callId: String? = nil) {
        guard let id = callId ?? activeCallId, calls[id]?.state == .active else { return }
        if !hearCallsOnMac { hearCallsOnMac = true }
        callRoute.moveToMac(id)
        appLog.info("move audio to Mac")
        if callAudioStatus != .streaming { offerCallAudio(callId: id) }
    }

    /// "Move audio to Fold": end the stream; the Fold restores its call volume when the socket closes.
    func moveAudioToFold() {
        if let id = activeCallId { callRoute.moveToFold(id) }
        appLog.info("move audio to Fold")
        callAudio.stop(reason: "moved to Fold")
    }

    /// Whether the menu shows "Move audio to Fold" (true) or "Move audio to Mac" (false).
    var callAudioOnMac: Bool {
        guard let id = activeCallId, callRoute.wantsMac(id) else { return false }
        switch callAudioStatus {
        case .waiting, .streaming: return true
        default: return false
        }
    }

    var callAudioText: String {
        switch callAudioStatus {
        case .off, .idle: return hearCallsOnMac ? "Calls answered on the Mac play here" : "Off"
        case .waiting: return "Waiting for the phone…"
        case .streaming: return useMacMicInCalls ? "Playing call (Mac mic on, experimental)" : "Playing call"
        case .failed(let why): return why
        }
    }

    private func clearCalls() {
        for id in calls.keys { notifier.showCall(CallInfo(id: id, state: .ended)) }
        calls.removeAll()
        callRoute.clear()
        callAudio.stop(reason: "calls cleared")
    }

    /// Answer / Decline / Hang up pressed on the Mac. With "Use Mac for call audio" on and HFP connected,
    /// the action goes over HFP (audio moves to the Mac); otherwise the Fold does it (`call_action`).
    private func handleCallAction(id: String, action: CallActionKind) {
        // Answered here: this call's audio comes to the Mac once it is active.
        if action == .answer { callRoute.answeredOnMac(id) }
        if useMacForCallAudio, handsFree.isConnected {
            let ok: Bool
            switch action {
            case .answer: ok = handsFree.answer()
            case .decline, .hangup: ok = handsFree.endCall()
            }
            appLog.info("call \(action.rawValue, privacy: .public) via HFP ok=\(ok, privacy: .public)")
            if ok { return }
        }
        guard let msg = Message.callAction(from: deviceId, id: id, action: action) else { return }
        let ok = send(msg)
        appLog.info("call_action \(action.rawValue, privacy: .public) sent=\(ok, privacy: .public)")
    }

    private func applyHandsFree() {
        handsFree.batteryOnly = !useMacForCallAudio
        handsFree.configure(enabled: useMacForCallAudio || phoneMarked, address: handsFreeAddress)
    }

    /// What the Fold should show for this Mac. Off is said too, so that it removes what it wrote.
    private func sendMacBattery(onlyChanges: Bool = false) {
        guard hasBattery else { return }
        var report: MacBatteryReport?
        if batteryOnFold {
            guard let battery = MacBattery.read(), let address = HandsFree.ownAddress() else { return }
            report = MacBatteryReport(level: battery.percent, charging: battery.charging, address: address,
                                      mark: !useMacForCallAudio)
        }
        if onlyChanges, report == sentBattery { return }
        if send(Message.macBattery(from: deviceId, report)) { sentBattery = report }
    }

    private func handsFreeChanged(_ status: HandsFree.Status) {
        guard batteryOnFold else { return }
        switch status {
        case .connected:
            sendMacBattery() // the Fold forgets the level when the link drops
        case .disconnected where !useMacForCallAudio:
            // The Fold takes its mark off when the link is gone, so ask again before connecting.
            phoneMarked = false
            applyHandsFree()
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: 60_000_000_000)
                self?.sendMacBattery()
            }
        default:
            break
        }
    }

    var batteryNote: String? {
        if useMacForCallAudio { return "Bluetooth hands-free for calls is on too, so this Mac takes part in the Fold's calls." }
        switch phoneMarkError {
        case "not_paired": return "The Fold isn't paired with this Mac."
        case "shizuku": return "Needs Shizuku running on the Fold."
        case nil: return phoneMarked ? nil : "Waiting for the Fold…"
        default: return "The Fold couldn't set this up."
        }
    }

    /// Classic Bluetooth devices paired with the Mac, for the call-audio picker.
    func pairedBluetoothDevices() -> [PairedBluetoothDevice] {
        HandsFree.pairedDevices()
    }

    var handsFreeText: String {
        switch handsFreeStatus {
        case .off: return "Off"
        case .noDevice: return "Choose the Fold (pair it in Bluetooth settings first)"
        case .connecting: return "Connecting…"
        case .connected: return "Connected"
        case .connectedNoAudio: return "Connected, but macOS refused call audio: it stays on the Fold"
        case .disconnected: return "Not connected (retrying)"
        }
    }

    /// Dismissed on the Mac: ask the Fold to cancel it (not queued if the link is down).
    private func handleUserDismiss(_ key: String) {
        _ = send(Message.notifDismiss(from: deviceId, key: key))
    }

    /// Quick reply typed on the Mac: the Fold fires the notification's reply action (not queued if the link is down).
    /// A live card's button (Live Activity link or menu button): run that action on the Fold.
    func sendLiveAction(key: String, index: Int) {
        guard let msg = Message.liveAction(from: deviceId, key: key, index: index) else { return }
        let ok = send(msg)
        appLog.info("live_action \(index, privacy: .public) sent=\(ok, privacy: .public)")
    }

    private func handleUserReply(key: String, text: String) {
        guard let msg = Message.notifReply(from: deviceId, key: key, text: text) else { return }
        let ok = send(msg)
        // No reply text in the log.
        appLog.info("notif_reply sent=\(ok, privacy: .public)")
    }

    private func handleHello(_ msg: Message) {
        transfers.setSupported(msg.body[TransferProtocol.capability] == .bool(true))
        transfers.setFileClipboardSupported(msg.body[TransferProtocol.fileClipboardCapability] == .bool(true))
        let name = msg.string("name") ?? "Phone"
        defaults.set(msg.from, forKey: Keys.peerDeviceId)
        defaults.set(name, forKey: Keys.peerName)
        pairing = .paired(name: name)
        screen.peerName = name
        control.peerName = name
        let iconBytes = msg.body["macHandoffIconBytes"]?.intValue ?? 3072
        // Reserve space for the envelope and JSON fields before the 4:3 base64 expansion.
        let linkBudget = (max(0, central.maximumEnvelopeLength - 512) / 4) * 3
        macHandoff.iconBytes = min(max(0, Int(clamping: iconBytes)), 20 * 1024, linkBudget)
        macHandoff.connected = msg.body["macHandoff"] == .bool(true)
        files.tell()
        sendMacBattery()
        pairURI = nil
        appLog.info("hello from \(name, privacy: .public)")
    }

    private func applyClip(_ text: String) {
        guard !paused else { return }
        transfers.clipboardChanged()
        loopGuard.didApply(text)
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(text, forType: .string)
        watcher.ignoreCurrent()
        // Silent by design: no banner per clip (the user wants no prompts besides the OS's own).
    }

    // MARK: Outgoing

    private func handleLocalCopy(_ text: String) {
        guard !paused, loopGuard.shouldSend(text) else { return }
        guard let msg = Message.clip(from: deviceId, text: text, source: "watcher") else {
            appLog.info("Clip over 32 KiB, not sent")
            return
        }
        _ = send(msg)
    }

    // MARK: App Intents (Siri, Shortcuts, Spotlight): see Intents/FoldSyncIntents.swift

    var isConnected: Bool { ble == .connected && central.isReady }

    /// Waits up to `seconds` for the Bluetooth link (an intent may have just launched FoldSync).
    func waitUntilConnected(seconds: Double = 10) async -> Bool {
        var left = Int(seconds * 4)
        while !isConnected, left > 0, pairing != .unpaired {
            try? await Task.sleep(nanoseconds: 250_000_000)
            left -= 1
        }
        return isConnected
    }

    /// Puts `text` on the Fold's clipboard. Explicit, so it skips the pause switch and the loop guard.
    func sendTextToFold(_ text: String) -> Bool {
        guard let msg = Message.clip(from: deviceId, text: text, source: "intent") else { return false }
        return send(msg)
    }

    private func sendHello() {
        var hello = Message.hello(from: deviceId, name: macName)
        hello.body[TransferProtocol.capability] = .bool(true)
        hello.body[TransferProtocol.fileClipboardCapability] = .bool(true)
        _ = send(hello)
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
