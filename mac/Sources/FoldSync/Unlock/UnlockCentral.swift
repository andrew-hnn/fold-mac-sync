import CoreBluetooth
import CryptoKit
import FoldSyncCore
import Foundation

/// BLE central for the watch's unlock service. Separate from BleCentral: it only runs while this Mac is
/// locked and in use, while pairing, while the settings show the signal, or while a relock session is open. Main queue throughout.
final class UnlockCentral: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    struct Pairing {
        let macKey: P256.Signing.PrivateKey
        let watchKey: Data
    }

    enum Job {
        /// Report signal strength only.
        case measure
        /// Ask the wearer of a watch at `minRSSI` or stronger to confirm an unlock. Becomes `attach` on success.
        case challenge(Pairing, minRSSI: Int)
        case pair(P256.Signing.PrivateKey)
        /// Keep a session open, so the watch can lock this Mac and its signal can be followed.
        case attach(Pairing)

        var kind: Int {
            switch self {
            case .measure: 0
            case .challenge: 1
            case .pair: 2
            case .attach: 3
            }
        }
    }

    var onSignal: ((Int) -> Void)?
    /// The wearer of the paired, unlocked watch confirmed the unlock.
    var onProof: (() -> Void)?
    /// The link dropped before the wearer answered.
    var onUnanswered: (() -> Void)?
    var onAttached: (() -> Void)?
    var onLockRequested: (() -> Void)?
    var onRefused: ((WatchUnlock.Refusal) -> Void)?
    /// Pairing: the watch's key and the code to compare.
    var onPairCode: ((_ watchKey: Data, _ code: String) -> Void)?
    var onPairConfirmed: (() -> Void)?
    var onPairLost: (() -> Void)?

    private static let service = CBUUID(string: WatchUnlock.serviceUUID)
    private static let request = CBUUID(string: WatchUnlock.requestUUID)
    private static let reply = CBUUID(string: WatchUnlock.replyUUID)
    /// For connecting and for each answer.
    private static let connectTimeout: TimeInterval = 6
    private static let retryAfter: TimeInterval = 3
    /// A dozing watch sometimes falls asleep again before it answers; a new connection wakes it.
    private static let discoverTimeout: TimeInterval = 3
    /// A watch whose app is frozen with the screen off answers as soon as the screen wakes, so waiting on the open
    /// connection is quicker than trying again. Bluetooth itself gives up after 30 s.
    private static let subscribeTimeout: TimeInterval = 25
    /// After several failures in a row, so an unreachable watch isn't woken all the time.
    private static let maxRetryAfter: TimeInterval = 30
    /// A watch that is off the wrist would otherwise be woken again and again.
    private static let attachRetryAfter: TimeInterval = 60
    private static let signalInterval: TimeInterval = 3

    private var manager: CBCentralManager?
    private var job: Job?
    private var peripheral: CBPeripheral?
    private var requestChar: CBCharacteristic?
    private var timeout: DispatchWorkItem?
    private var signalTimer: DispatchWorkItem?
    private var notBefore: [UUID: Date] = [:]
    private var failures = 0
    private var weakLoggedAt = Date.distantPast
    private var filters: [UUID: SignalFilter] = [:]

    private var nonce: Data?
    private var watchKey: Data?
    private var commitment: Data?
    private var codeShown = false
    /// Connected and ready to ask, once the signal has held for a moment.
    private var checkingSignal = false
    /// The watch is asking its wearer.
    private(set) var isAsking = false
    /// The watch proved itself on this connection; `nonce` stays valid for its lock request.
    private(set) var isAttached = false

    /// Same kind of job again: keeps the running connection. An unlock question after a relock session goes
    /// over the session's connection, which saves finding the watch again.
    func start(_ new: Job) {
        if case .challenge = new, isAttached {
            job = new
            isAttached = false
            signalTimer?.cancel()
            ready()
            return
        }
        let same = job?.kind == new.kind
        if same, isAsking { return } // the nonce belongs to the pairing that asked
        job = new
        if same { return }
        drop()
        notBefore = [:]
        filters = [:]
        failures = 0
        guard manager != nil else {
            manager = CBCentralManager(delegate: self, queue: nil)
            return // centralManagerDidUpdateState starts the scan
        }
        scan()
    }

    func stop() {
        guard job != nil else { return }
        job = nil
        manager?.stopScan()
        drop()
    }

    private func scan() {
        guard job != nil, peripheral == nil, let manager, manager.state == .poweredOn else { return }
        manager.scanForPeripherals(withServices: [Self.service],
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    private func drop() {
        timeout?.cancel()
        timeout = nil
        signalTimer?.cancel()
        signalTimer = nil
        if let p = peripheral, manager?.state == .poweredOn { manager?.cancelPeripheralConnection(p) }
        peripheral = nil
        requestChar = nil
        nonce = nil
        watchKey = nil
        commitment = nil
        codeShown = false
        checkingSignal = false
        isAsking = false
        isAttached = false
    }

    /// Ends this connection and looks again after a pause.
    private func giveUp(_ reason: String) {
        appLog.notice("Watch unlock: \(reason, privacy: .public)")
        let wasPairing = codeShown, wasAsking = isAsking
        failures = wasPairing || wasAsking ? 0 : failures + 1
        var pause = failures == 1 ? 0 : min(Self.retryAfter * pow(2, Double(max(0, failures - 2))), Self.maxRetryAfter)
        if case .attach = job, !isAttached { pause = Self.attachRetryAfter }
        // Someone is waiting, and the watch answers only once Pair is tapped there.
        if case .pair = job { pause = min(pause, Self.retryAfter) }
        if let p = peripheral { notBefore[p.identifier] = Date().addingTimeInterval(pause) }
        drop()
        if wasPairing { onPairLost?() }
        if wasAsking { onUnanswered?() }
        scan()
    }

    private func arm(_ seconds: TimeInterval, _ reason: String) {
        timeout?.cancel()
        let item = DispatchWorkItem { [weak self] in self?.giveUp(reason) }
        timeout = item
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: item)
    }

    private func send(_ message: WatchUnlock.Request) {
        guard let p = peripheral, let requestChar else { return }
        p.writeValue(message.encoded, for: requestChar, type: .withResponse)
    }

    private static func random() -> Data {
        SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
    }

    // MARK: Conversation

    private func ready() {
        switch job {
        case .challenge:
            checkingSignal = true
            arm(Self.connectTimeout, "not near enough")
            peripheral?.readRSSI()
        case .attach(let pairing):
            let nonce = Self.random()
            guard let message = try? WatchUnlock.attach(nonce: nonce, key: pairing.macKey) else {
                return giveUp("signing failed")
            }
            self.nonce = nonce
            arm(Self.connectTimeout, "no attach answer")
            send(message)
        case .pair(let key):
            arm(Self.connectTimeout, "no pairing answer")
            send(.pairHello(macKey: key.publicKey.x963Representation))
        case .measure, nil:
            drop()
        }
    }

    /// The question stays on the watch until it is answered or the caller stops.
    private func ask(_ pairing: Pairing) {
        let nonce = Self.random()
        guard let message = try? WatchUnlock.challenge(nonce: nonce, key: pairing.macKey) else {
            return giveUp("signing failed")
        }
        self.nonce = nonce
        timeout?.cancel()
        isAsking = true
        appLog.notice("Watch unlock: asking")
        send(message)
        readSignal()
    }

    private func received(_ reply: WatchUnlock.Reply) {
        switch (job, reply) {
        case (_, .refused(let why)):
            isAsking = false
            giveUp("refused (\(why))")
            onRefused?(why)

        case (.challenge(let pairing, _), .proof(let signature)):
            guard isAsking, verify(.unlock, signature, pairing) else { return giveUp("bad proof") }
            isAsking = false
            appLog.notice("Watch unlock: confirmed on the watch")
            job = .attach(pairing)
            attached()
            onProof?()

        case (.attach(let pairing), .attached(let signature)):
            guard !isAttached, verify(.attached, signature, pairing) else { return giveUp("bad attach answer") }
            attached()

        case (.attach(let pairing), .lock(let signature)):
            guard isAttached, verify(.lock, signature, pairing) else { return giveUp("bad lock request") }
            onLockRequested?()

        case (.pair, .pairCommit(let key, let commitment)):
            guard self.commitment == nil else { return giveUp("second commitment") }
            let nonce = Self.random()
            watchKey = key
            self.commitment = commitment
            self.nonce = nonce
            send(.pairNonce(nonce))

        case (.pair(let macKey), .pairReveal(let watchNonce)):
            let mac = macKey.publicKey.x963Representation
            guard !codeShown, let watchKey, let nonce,
                  WatchUnlock.commitment(watchKey: watchKey, macKey: mac, watchNonce: watchNonce) == commitment else {
                return giveUp("commitment mismatch")
            }
            codeShown = true
            arm(60, "pairing timed out")
            onPairCode?(watchKey, WatchUnlock.code(watchKey: watchKey, macKey: mac, macNonce: nonce, watchNonce: watchNonce))

        case (.pair, .pairConfirmed):
            guard codeShown else { return }
            onPairConfirmed?()

        default:
            giveUp("unexpected answer")
        }
    }

    private func verify(_ statement: WatchUnlock.Statement, _ signature: Data, _ pairing: Pairing) -> Bool {
        guard let nonce else { return false }
        return WatchUnlock.verify(statement, signature: signature, nonce: nonce,
                                  macKey: pairing.macKey.publicKey.x963Representation, watchKey: pairing.watchKey)
    }

    private func attached() {
        timeout?.cancel()
        isAttached = true
        onAttached?()
        readSignal()
    }

    private func readSignal() {
        guard isAttached || isAsking, let p = peripheral else { return }
        p.readRSSI()
        signalTimer?.cancel()
        let next = DispatchWorkItem { [weak self] in self?.readSignal() }
        signalTimer = next
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.signalInterval, execute: next)
    }

    // MARK: CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        if central.state != .poweredOn {
            let wasPairing = codeShown, wasAsking = isAsking
            drop()
            if wasPairing { onPairLost?() }
            if wasAsking { onUnanswered?() }
        }
        scan()
    }

    func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let rssi = RSSI.intValue
        guard rssi < 0, let job else { return } // 127: not available
        onSignal?(rssi)
        filters[p.identifier, default: SignalFilter()].add(rssi, at: Date())
        guard peripheral == nil else { return }
        switch job {
        case .measure: return
        // Connecting takes a moment, so it starts at the first strong reading; asking waits for a steady signal.
        case .challenge(_, let minRSSI):
            guard rssi >= minRSSI else {
                if weakLoggedAt.timeIntervalSinceNow < -10 {
                    weakLoggedAt = Date()
                    appLog.notice("Watch unlock: seen at \(rssi) dBm, needs \(minRSSI)")
                }
                return
            }
        case .pair, .attach: break
        }
        if let date = notBefore[p.identifier], date > Date() { return }
        appLog.notice("Watch unlock: found at \(rssi) dBm, connecting")
        central.stopScan()
        peripheral = p
        p.delegate = self
        arm(Self.connectTimeout, "connection timed out")
        central.connect(p, options: nil)
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        guard p === peripheral else { return }
        appLog.notice("Watch unlock: connected")
        arm(Self.discoverTimeout, "finding the service timed out")
        p.discoverServices([Self.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        giveUp("connect failed")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        giveUp("disconnected")
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard p === peripheral else { return }
        guard let service = p.services?.first(where: { $0.uuid == Self.service }) else { return giveUp("no service") }
        arm(Self.discoverTimeout, "finding the characteristics timed out")
        p.discoverCharacteristics([Self.request, Self.reply], for: service)
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard p === peripheral else { return }
        requestChar = service.characteristics?.first { $0.uuid == Self.request }
        guard requestChar != nil, let reply = service.characteristics?.first(where: { $0.uuid == Self.reply }) else {
            return giveUp("no characteristics")
        }
        arm(Self.subscribeTimeout, "subscribing timed out")
        p.setNotifyValue(true, for: reply)
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, c.uuid == Self.reply else { return }
        guard error == nil, c.isNotifying else { return giveUp("subscribe failed") }
        ready()
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, c.uuid == Self.reply, error == nil, let value = c.value else { return }
        guard let reply = WatchUnlock.Reply(value) else { return giveUp("malformed answer") }
        received(reply)
    }

    func peripheral(_ p: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        guard p === peripheral else { return }
        if error == nil, RSSI.intValue < 0 {
            onSignal?(RSSI.intValue)
            filters[p.identifier, default: SignalFilter()].add(RSSI.intValue, at: Date())
        }
        guard checkingSignal, case .challenge(let pairing, let minRSSI) = job else { return }
        if filters[p.identifier]?.isNear(minRSSI, at: Date()) == true {
            checkingSignal = false
            ask(pairing)
        } else {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self, weak p] in
                guard let self, let p, p === self.peripheral, self.checkingSignal else { return }
                p.readRSSI()
            }
        }
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, error != nil else { return }
        giveUp("write failed")
    }
}
