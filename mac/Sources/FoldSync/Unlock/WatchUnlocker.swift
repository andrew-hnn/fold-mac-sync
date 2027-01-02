import AppKit
import CryptoKit
import FoldSyncCore
import SwiftUI

/// Unlocks this Mac after a tap on the paired watch, and locks it again from the watch or when the watch
/// leaves (docs/watch-unlock.md).
/// Off until the user pairs a watch and enters the login password in Settings.
@MainActor
final class WatchUnlocker: ObservableObject {
    enum PairState: Equatable {
        case idle, searching
        /// `mac` and `watch`: which side has confirmed.
        case compare(code: String, mac: Bool, watch: Bool)
    }

    @Published private(set) var isPaired = false
    @Published private(set) var hasPassword = false
    @Published private(set) var pairState: PairState = .idle
    /// Why pairing isn't getting anywhere.
    @Published private(set) var pairProblem: String?
    @Published private(set) var checkingPassword = false
    @Published private(set) var passwordRejected = false
    /// Live while the settings are open.
    @Published private(set) var signal: Int?
    @Published private(set) var lastResult = "Not used yet"
    @Published private(set) var trusted = AXIsProcessTrusted()
    @Published var enabled: Bool {
        didSet { UserDefaults.standard.set(enabled, forKey: Keys.enabled); update() }
    }
    /// Lock when the watch goes away. Keeps a Bluetooth connection to the watch open while unlocked.
    @Published var lockOnLeave: Bool {
        didSet { UserDefaults.standard.set(lockOnLeave, forKey: Keys.lockOnLeave); update() }
    }
    /// Weakest signal (dBm) that counts as near.
    @Published var minRSSI: Double {
        didSet { UserDefaults.standard.set(minRSSI, forKey: Keys.minRSSI) }
    }

    private enum Keys {
        static let enabled = "watchUnlockEnabled"
        static let minRSSI = "watchUnlockMinRSSI"
        static let lockOnLeave = "watchUnlockLockOnLeave"
        static let pairing = "watchUnlockPairing"
        static let password = "watchUnlockPassword"
    }

    /// What the keychain holds for the pairing: the watch's key there too, so nothing else can swap it.
    private struct StoredPairing: Codable {
        let macKey: Data
        let watchKey: Data
    }

    private let central = UnlockCentral()
    private let policy = UnlockPolicy()
    private var pairing: UnlockCentral.Pairing?
    private var pairingKey: P256.Signing.PrivateKey?
    private var newWatchKey: Data?
    private var showingSettings = false

    private var locked = false
    private var lockedAt: Date?
    private var displayOnAt = Date.distantPast
    /// One try per lock: a wrong stored password must not run into macOS's retry delay.
    private var typed = false
    /// Between the tap on the watch and the password going in.
    private var unlocking = false
    private var lockedByWatch = false
    private var timer: Timer?
    /// No new question on the watch before this.
    private var quietUntil = Date.distantPast
    /// After a watch unlock, Lock Mac works on the watch until then even without `lockOnLeave`.
    private var lingerUntil = Date.distantPast
    private static let linger: TimeInterval = 60

    private var leave = LeaveDetector()
    private var wasAttached = false
    private var signalFilter = SignalFilter()

    init() {
        let defaults = UserDefaults.standard
        defaults.register(defaults: [Keys.minRSSI: -80.0])
        enabled = defaults.bool(forKey: Keys.enabled)
        minRSSI = defaults.double(forKey: Keys.minRSSI)
        lockOnLeave = defaults.bool(forKey: Keys.lockOnLeave)

        central.onSignal = { [weak self] rssi in
            guard let self else { return }
            self.signalFilter.add(rssi, at: Date())
            if self.showingSettings { self.signal = rssi }
        }
        central.onUnanswered = { [weak self] in self?.quietUntil = Date().addingTimeInterval(5) }
        central.onAttached = { [weak self] in self?.wasAttached = true }
        central.onLockRequested = { [weak self] in
            guard let self, !self.locked else { return }
            self.lastResult = "Locked from the watch"
            appLog.notice("Watch unlock: Lock Mac on the watch")
            self.lockedByWatch = true
            LockScreen.lock()
        }
        central.onProof = { [weak self] in self?.proved() }
        central.onRefused = { [weak self] why in self?.refused(why) }
        central.onPairCode = { [weak self] key, code in
            self?.pairProblem = nil
            self?.newWatchKey = key
            self?.pairState = .compare(code: code, mac: false, watch: false)
        }
        central.onPairConfirmed = { [weak self] in
            guard let self, case .compare(let code, let mac, _) = self.pairState else { return }
            self.pairState = .compare(code: code, mac: mac, watch: true)
            self.finishPairing()
        }
        central.onPairLost = { [weak self] in
            self?.newWatchKey = nil
            self?.pairState = .searching
        }

        // Started while the Mac is already locked, such as after an update: no notification comes for that.
        if LockScreen.isLocked {
            locked = true
            lockedAt = Date()
            if !LockScreen.isDisplayAsleep { displayOnAt = Date() }
        }

        // Keychain reads can wait for a macOS prompt.
        Task.detached {
            let stored = Keychain.load(account: Keys.pairing).flatMap { try? JSONDecoder().decode(StoredPairing.self, from: $0) }
            let hasPassword = Keychain.load(account: Keys.password) != nil
            await MainActor.run {
                if self.pairing == nil, let stored, let key = try? P256.Signing.PrivateKey(rawRepresentation: stored.macKey) {
                    self.pairing = .init(macKey: key, watchKey: stored.watchKey)
                    self.isPaired = true
                }
                self.hasPassword = self.hasPassword || hasPassword
                self.update()
            }
        }

        let lock = DistributedNotificationCenter.default()
        lock.addObserver(forName: .init("com.apple.screenIsLocked"), object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.didLock() }
        }
        lock.addObserver(forName: .init("com.apple.screenIsUnlocked"), object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.didUnlock() }
        }
        NSWorkspace.shared.notificationCenter.addObserver(forName: NSWorkspace.screensDidWakeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.quietUntil = .distantPast
                self?.tick()
            }
        }
    }

    private var isReady: Bool { enabled && isPaired && hasPassword }

    // MARK: Lock and unlock

    private func didLock() {
        locked = true
        lockedAt = Date()
        displayOnAt = Date()
        typed = false
        // Whoever just tapped Lock Mac doesn't want to be asked straight away.
        quietUntil = lockedByWatch ? .distantFuture : .distantPast
        lockedByWatch = false
        lingerUntil = .distantPast
        pairState == .idle ? update() : cancelPairing()
    }

    private func didUnlock() {
        if typed {
            lastResult = "Unlocked \(Date().formatted(date: .omitted, time: .shortened))"
            lingerUntil = Date().addingTimeInterval(Self.linger)
        }
        leave = LeaveDetector()
        signalFilter = SignalFilter()
        wasAttached = central.isAttached
        locked = false
        lockedAt = nil
        update()
    }

    /// Runs the check only while it can lead somewhere: twice a second while locked, slower to notice the
    /// watch leaving.
    private func update() {
        let run = isReady && (locked || lockOnLeave || lingerUntil > Date())
        let interval = locked ? 0.5 : 2
        if timer?.timeInterval != interval {
            timer?.invalidate()
            timer = nil
        }
        if run, timer == nil {
            let t = Timer(timeInterval: interval, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.tick() } }
            t.tolerance = interval / 3
            RunLoop.main.add(t, forMode: .common)
            timer = t
        } else if !run {
            timer?.invalidate()
            timer = nil
        }
        refreshScan()
    }

    private func tick() {
        guard !locked else { return refreshScan() }
        if lockOnLeave { checkLeave() }
        if !lockOnLeave, lingerUntil <= Date() { update() }
    }

    private func checkLeave() {
        // Only a watch that proved itself since the last unlock counts.
        guard wasAttached else { return }
        let now = Date()
        // Someone using the Mac keeps it open: the watch's battery may just have run out.
        guard leave.sample(rssi: signalFilter.level(at: now), near: Int(minRSSI), at: now), LockScreen.sinceInput > 10 else { return }
        lastResult = "Locked because the watch left"
        appLog.notice("Watch unlock: the watch left, locking")
        LockScreen.lock()
    }

    private func refreshScan() {
        if pairState != .idle { return } // pairing owns the radio
        if locked {
            if typed || unlocking { return }
            let now = Date()
            if !LockScreen.isDisplayAsleep { displayOnAt = now }
            // The question goes away a while after the display sleeps, or when the watch leaves.
            let left = central.isAsking && signalFilter.level(at: now).map { $0 < Int(minRSSI) - LeaveDetector.margin } ?? false
            if isReady, let pairing, now >= quietUntil, !left,
               policy.mayAsk(lockedFor: lockedAt.map { now.timeIntervalSince($0) },
                             sinceDisplayOn: now.timeIntervalSince(displayOnAt), alreadyTyped: typed) {
                central.start(.challenge(pairing, minRSSI: Int(minRSSI)))
            } else if !(central.isAttached && now < (lockedAt ?? now).addingTimeInterval(policy.settle)) {
                central.stop() // a relock session is kept for the question that follows in a moment
            }
        } else if isReady, let pairing, lockOnLeave || (lingerUntil > Date() && central.isAttached) {
            central.start(.attach(pairing))
        } else if showingSettings, isPaired {
            central.start(.measure)
        } else {
            central.stop()
        }
    }

    private func refused(_ why: WatchUnlock.Refusal) {
        if pairState != .idle {
            switch why {
            case .noScreenLock: pairProblem = "Set a PIN or pattern in the watch's Settings first."
            case .failed: pairProblem = "The watch couldn't pair. Restart Bridge on the watch and try again."
            default: pairProblem = nil // the watch isn't in pairing mode yet
            }
            return
        }
        guard locked else { return }
        quietUntil = Date().addingTimeInterval(30)
        switch why {
        case .declined:
            lastResult = "Declined on the watch"
            quietUntil = .distantFuture // until the next wake or lock
        case .watchLocked:
            lastResult = "The watch was locked or off the wrist"
            quietUntil = Date().addingTimeInterval(5) // no question was shown
        case .noScreenLock: lastResult = "Set a PIN or pattern on the watch"
        case .notPaired, .badSignature: lastResult = "The watch doesn't know this Mac. Pair it again."
        case .pairingClosed, .failed: break
        }
    }

    private func proved() {
        guard locked, isReady, !typed, !unlocking else { return }
        guard AXIsProcessTrusted() else {
            lastResult = "Bridge needs the Accessibility permission"
            quietUntil = .distantFuture
            return
        }
        unlocking = true
        LockScreen.wakeDisplay()
        Task {
            defer { unlocking = false }
            let password = await Task.detached { Keychain.load(account: Keys.password).flatMap { String(data: $0, encoding: .utf8) } }.value
            guard let password else {
                quietUntil = .distantFuture
                return lastResult = "The password is missing from the keychain"
            }
            // Wait for the password field, and for a pause if someone is typing.
            for attempt in 0..<50 { // after a long sleep the lock screen can take seconds
                guard locked, LockScreen.isLocked else { return }
                if LockScreen.passwordFieldFocused, LockScreen.sinceKey > 0.7 { break }
                if !LockScreen.passwordFieldFocused, attempt % 5 == 0 { LockScreen.nudge() }
                try? await Task.sleep(nanoseconds: 200_000_000)
            }
            guard locked, LockScreen.sinceKey > 0.7, LockScreen.type(password) else {
                // Nothing was submitted, so the watch may ask again.
                appLog.notice("Watch unlock: no password field, or it was in use")
                lastResult = "The lock screen wasn't ready for the password"
                quietUntil = Date().addingTimeInterval(3)
                return
            }
            typed = true
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            if locked { lastResult = "macOS didn't accept the password" }
        }
    }

    // MARK: Settings

    func settingsVisible(_ visible: Bool) {
        showingSettings = visible
        signal = nil
        trusted = AXIsProcessTrusted()
        if !visible, pairState != .idle { cancelPairing() } else { refreshScan() }
    }

    func refreshTrust() { trusted = AXIsProcessTrusted() }

    func requestTrust() {
        _ = AXIsProcessTrustedWithOptions([kAXTrustedCheckOptionPrompt.takeUnretainedValue(): true] as CFDictionary)
    }

    func startPairing() {
        pairProblem = nil
        let key = P256.Signing.PrivateKey()
        pairingKey = key
        newWatchKey = nil
        pairState = .searching
        central.start(.pair(key))
    }

    func confirmCode() {
        guard case .compare(let code, _, let watch) = pairState else { return }
        pairState = .compare(code: code, mac: true, watch: watch)
        finishPairing()
    }

    func cancelPairing() {
        pairProblem = nil
        pairingKey = nil
        newWatchKey = nil
        pairState = .idle
        central.stop()
        update()
    }

    private func finishPairing() {
        guard case .compare(_, true, true) = pairState, let key = pairingKey, let watchKey = newWatchKey else { return }
        var saved = false
        let stored = StoredPairing(macKey: key.rawRepresentation, watchKey: watchKey)
        if let data = try? JSONEncoder().encode(stored), Keychain.save(data, account: Keys.pairing) {
            pairing = .init(macKey: key, watchKey: watchKey)
            isPaired = true
            saved = true
        }
        cancelPairing()
        if !saved { pairProblem = "Couldn't save the pairing in the keychain." }
    }

    /// Checks the password with macOS before keeping it.
    func savePassword(_ password: String) {
        checkingPassword = true
        passwordRejected = false
        Task {
            let saved = await Task.detached {
                LockScreen.verify(password) && Keychain.save(Data(password.utf8), account: Keys.password)
            }.value
            checkingPassword = false
            passwordRejected = !saved
            if saved { hasPassword = true }
            update()
        }
    }

    /// Removes the password, the pairing and the setting.
    func forget() {
        Keychain.delete(account: Keys.password)
        Keychain.delete(account: Keys.pairing)
        pairing = nil
        isPaired = false
        hasPassword = false
        enabled = false
        lastResult = "Not used yet"
    }
}

struct WatchUnlockSettings: View {
    @ObservedObject var unlocker: WatchUnlocker
    @State private var password = ""

    var body: some View {
        Form {
            Section {
                Toggle("Unlock this Mac with the watch", isOn: $unlocker.enabled)
                    .disabled(!unlocker.isPaired || !unlocker.hasPassword)
                LabeledContent("Last unlock", value: unlocker.lastResult)
            } footer: {
                caption("While the lock screen is showing and the watch is near, the watch has a notification with Unlock. After a restart, or 12 hours locked, type your password as usual.")
            }

            Section("Watch") {
                pairingRows
                if let problem = unlocker.pairProblem { Text(problem).foregroundStyle(.red) }
            }

            Section {
                HStack {
                    SecureField("Login password", text: $password, prompt: Text(unlocker.hasPassword ? "Saved" : "Required"))
                        .onSubmit(save)
                    Button("Save", action: save).disabled(password.isEmpty || unlocker.checkingPassword)
                }
                if unlocker.passwordRejected {
                    Text("macOS didn't accept that password, so it wasn't saved.").font(.caption).foregroundStyle(.red)
                }
                if !unlocker.trusted {
                    Button("Allow Accessibility…") { unlocker.requestTrust() }
                }
            } header: {
                Text("Password")
            } footer: {
                caption("macOS lets no app unlock it directly, so Bridge types your password on the lock screen. It is kept in this Mac's keychain and never sent to the watch. Software running as you could try to read it.")
            }

            Section {
                Toggle("Lock when the watch leaves", isOn: $unlocker.lockOnLeave).disabled(!unlocker.isPaired)
            } header: {
                Text("Relock")
            } footer: {
                caption("The watch also shows Lock Mac for a minute after each unlock. With this on, Lock Mac works all the time, but the constant connection uses more of the watch's battery. The Mac stays open while someone is using it.")
            }

            if unlocker.isPaired {
                Section {
                    LabeledContent("Signal now", value: unlocker.signal.map { "\($0) dBm" } ?? "Watch not seen")
                    Slider(value: $unlocker.minRSSI, in: -90 ... -45, step: 5) {
                        Text("Unlock at \(Int(unlocker.minRSSI)) dBm or stronger")
                    } minimumValueLabel: { Text("Far") } maximumValueLabel: { Text("Near") }
                } header: {
                    Text("Distance")
                } footer: {
                    caption("How near the watch must be before it asks. Signal strength is only a rough distance.")
                }
            }

            if unlocker.isPaired || unlocker.hasPassword {
                Section { Button("Forget Watch and Password", role: .destructive) { unlocker.forget() } }
            }
        }
        .formStyle(.grouped)
        .onAppear { unlocker.settingsVisible(true) }
        .onDisappear { password = ""; unlocker.settingsVisible(false) }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            unlocker.refreshTrust()
        }
        // Closing the window only hides it.
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.willCloseNotification)) { note in
            guard isSettings(note) else { return }
            password = ""
            unlocker.settingsVisible(false)
        }
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didBecomeKeyNotification)) { note in
            guard isSettings(note) else { return }
            unlocker.settingsVisible(true)
        }
    }

    @ViewBuilder private var pairingRows: some View {
        switch unlocker.pairState {
        case .idle:
            LabeledContent(unlocker.isPaired ? "Paired" : "Not paired") {
                Button(unlocker.isPaired ? "Pair Again…" : "Pair Watch…") { unlocker.startPairing() }
            }
        case .searching:
            LabeledContent("Open Bridge on the watch and tap Pair") {
                Button("Cancel") { unlocker.cancelPairing() }
            }
        case .compare(let code, let mac, let watch):
            LabeledContent("Same code on the watch?") {
                Text(code).font(.title2.monospacedDigit().weight(.semibold))
            }
            HStack {
                if mac && !watch { Text("Now confirm on the watch.").foregroundStyle(.secondary) }
                Spacer()
                Button("Cancel") { unlocker.cancelPairing() }
                Button("Codes Match") { unlocker.confirmCode() }.disabled(mac)
            }
        }
    }

    private func isSettings(_ note: Notification) -> Bool {
        (note.object as? NSWindow)?.identifier == SettingsWindowController.identifier
    }

    private func save() {
        guard !password.isEmpty else { return }
        unlocker.savePassword(password)
        password = ""
    }

    private func caption(_ text: String) -> some View {
        Text(text).font(.caption).foregroundStyle(.secondary)
    }
}
