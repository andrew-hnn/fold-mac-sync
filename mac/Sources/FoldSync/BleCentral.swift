import CoreBluetooth
import FoldSyncCore
import Foundation

enum BleState: Equatable {
    case off            // powered off, unsupported or resetting
    case unauthorized   // Bluetooth permission denied
    case idle           // powered on, nothing to do (not paired)
    case scanning
    case connecting     // connected or connecting, GATT setup not finished
    case connected      // rx found, tx subscribed, hello sent
}

/// BLE central for the Fold's GATT server (see docs/protocol.md, "BLE transport").
/// Uses the main queue, so all callbacks arrive on the main thread.
final class BleCentral: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    static let serviceUUID = CBUUID(string: FoldSyncProtocol.BLE.serviceUUID)
    static let rxUUID = CBUUID(string: FoldSyncProtocol.BLE.rxUUID)
    static let txUUID = CBUUID(string: FoldSyncProtocol.BLE.txUUID)
    static let ctlUUID = CBUUID(string: FoldSyncProtocol.BLE.ctlUUID)

    var onStateChange: ((BleState) -> Void)?
    /// GATT ready (rx found, tx notifying): send hello.
    var onReady: (() -> Void)?
    /// A fully reassembled envelope from the Fold.
    var onEnvelope: ((Data) -> Void)?
    /// Universal Control over Bluetooth: one sealed frame from the Fold on ctl.
    var onControlFrame: ((Data) -> Void)?
    /// ctl can take another write without response.
    var onControlWritable: (() -> Void)?
    /// ctl went away (disconnect, Bluetooth off, GATT reset).
    var onControlLost: (() -> Void)?

    private(set) var state: BleState = .off {
        didSet { if state != oldValue { onStateChange?(state) } }
    }

    private var manager: CBCentralManager?
    private var enabled = false
    private var peripheral: CBPeripheral?
    private var rx: CBCharacteristic?
    private var tx: CBCharacteristic?
    /// Present on Fold apps that can carry Universal Control over Bluetooth.
    private var ctl: CBCharacteristic?
    private var ctlNotifying = false

    private var writeQueue: [Data] = []
    /// One large message that can wait, like an app's icon. Its chunks only go while nothing else does.
    private var bulkQueue: [Data] = []
    private var writeInFlight = false
    private var msgSeq: UInt8 = 0
    private var reassembler = Reassembler()

    var isReady: Bool {
        peripheral?.state == .connected && rx != nil && state == .connected
    }

    // MARK: Control

    /// Creating the manager triggers the Bluetooth permission prompt on first run.
    func setEnabled(_ on: Bool) {
        enabled = on
        guard let manager else {
            manager = CBCentralManager(delegate: self, queue: nil)
            return // centralManagerDidUpdateState drives the rest
        }
        if on {
            startScan()
        } else {
            manager.stopScan()
            dropPeripheral()
            state = manager.state == .poweredOn ? .idle : state
        }
    }

    /// Drop the current link (e.g. after re-pairing) and look for the phone again.
    func restart() {
        if manager == nil {
            setEnabled(true)
            return
        }
        dropPeripheral()
        enabled = true
        startScan()
    }

    /// The Fold can run a control session over Bluetooth right now.
    var canCarryControl: Bool { isReady && ctl != nil && ctlNotifying }

    /// Whether a control frame of `length` bytes can be written now without being dropped.
    func canWriteControl(length: Int) -> Bool {
        guard canCarryControl, let p = peripheral, p.canSendWriteWithoutResponse else { return false }
        return length <= p.maximumWriteValueLength(for: .withoutResponse)
    }

    /// One sealed control frame, write without response. Check `canWriteControl` first.
    func writeControl(_ sealed: Data) {
        guard let p = peripheral, let ctl else { return }
        p.writeValue(sealed, for: ctl, type: .withoutResponse)
    }

    var maximumEnvelopeLength: Int {
        guard let peripheral, isReady else { return 0 }
        let writeLength = peripheral.maximumWriteValueLength(for: .withResponse)
        return max(0, writeLength - Chunker.headerSize) * Chunker.maxChunks
    }

    /// Splits the envelope into chunks and queues them; one chunk per didWriteValueFor.
    /// A `bulk` one lets all others pass, and takes the place of the bulk one before it.
    func send(envelope: Data, bulk: Bool = false) -> Bool {
        guard let p = peripheral, p.state == .connected, rx != nil else { return false }
        let maxLen = p.maximumWriteValueLength(for: .withResponse)
        msgSeq &+= 1
        do {
            let chunks = try Chunker.split(envelope, seq: msgSeq, maxWriteLength: maxLen)
            if bulk { bulkQueue = chunks } else { writeQueue += chunks }
        } catch {
            appLog.error("Chunking failed (\(envelope.count) bytes, write length \(maxLen)): \(String(describing: error), privacy: .public)")
            return false
        }
        pump()
        return true
    }

    /// The Fold forgets the part it already has.
    func dropBulk() { bulkQueue.removeAll() }

    private func pump() {
        guard !writeInFlight, !(writeQueue.isEmpty && bulkQueue.isEmpty), let p = peripheral, let rx else { return }
        let chunk = writeQueue.isEmpty ? bulkQueue.removeFirst() : writeQueue.removeFirst()
        writeInFlight = true
        p.writeValue(chunk, for: rx, type: .withResponse)
    }

    private func startScan() {
        guard enabled, let manager, manager.state == .poweredOn else { return }
        if let p = peripheral, p.state == .connected { return }
        manager.scanForPeripherals(withServices: [Self.serviceUUID], options: nil)
        state = .scanning
    }

    private func resetLink() {
        let hadControl = ctl != nil && ctlNotifying
        rx = nil
        tx = nil
        ctl = nil
        ctlNotifying = false
        if hadControl { onControlLost?() }
        writeQueue.removeAll()
        bulkQueue.removeAll()
        writeInFlight = false
        reassembler.reset()
    }

    private func dropPeripheral() {
        if let p = peripheral { manager?.cancelPeripheralConnection(p) }
        peripheral = nil
        resetLink()
    }

    // MARK: CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            if enabled {
                if let p = peripheral, p.state != .connected {
                    central.connect(p, options: nil)
                }
                startScan()
            } else {
                state = .idle
            }
        case .unauthorized:
            peripheral = nil
            resetLink()
            state = .unauthorized
        default:
            // Powered off / resetting: CoreBluetooth invalidates peripherals.
            peripheral = nil
            resetLink()
            state = .off
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover discovered: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard enabled else { return }
        if let current = peripheral {
            if current.state == .connected { return }
            if current.identifier == discovered.identifier {
                if current.state == .disconnected { central.connect(current, options: nil) }
                return
            }
            // Android rotated its address: drop the stale pending connect.
            central.cancelPeripheralConnection(current)
        }
        peripheral = discovered
        discovered.delegate = self
        resetLink()
        central.connect(discovered, options: nil)
        state = .connecting
    }

    func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        guard p === peripheral else { return }
        central.stopScan()
        state = .connecting
        p.discoverServices([Self.serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        appLog.error("Connect failed: \(String(describing: error), privacy: .public)")
        peripheral = nil
        resetLink()
        startScan()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) {
        guard p === peripheral else { return }
        resetLink()
        guard enabled, central.state == .poweredOn else { return }
        // Pending connect waits indefinitely; scan in parallel in case the address changed.
        central.connect(p, options: nil)
        startScan()
    }

    // MARK: CBPeripheralDelegate

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard p === peripheral else { return }
        guard error == nil, let service = p.services?.first(where: { $0.uuid == Self.serviceUUID }) else {
            appLog.error("Service discovery failed: \(String(describing: error), privacy: .public)")
            manager?.cancelPeripheralConnection(p)
            return
        }
        p.discoverCharacteristics([Self.rxUUID, Self.txUUID, Self.ctlUUID], for: service)
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard p === peripheral, service.uuid == Self.serviceUUID else { return }
        for c in service.characteristics ?? [] {
            if c.uuid == Self.rxUUID { rx = c }
            if c.uuid == Self.txUUID { tx = c }
            if c.uuid == Self.ctlUUID { ctl = c }
        }
        guard error == nil, rx != nil, let tx else {
            appLog.error("rx/tx not found: \(String(describing: error), privacy: .public)")
            manager?.cancelPeripheralConnection(p)
            return
        }
        p.setNotifyValue(true, for: tx) // writes the CCCD
    }

    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral else { return }
        if c.uuid == Self.ctlUUID {
            ctlNotifying = error == nil && c.isNotifying
            if let error { appLog.error("Subscribe to ctl failed: \(String(describing: error), privacy: .public)") }
            return
        }
        guard c.uuid == Self.txUUID else { return }
        guard error == nil, c.isNotifying, rx != nil else {
            appLog.error("Subscribe to tx failed: \(String(describing: error), privacy: .public)")
            manager?.cancelPeripheralConnection(p)
            return
        }
        state = .connected
        appLog.info("Connected, write length \(p.maximumWriteValueLength(for: .withResponse))")
        // After tx, so the Fold already knows this Mac as its peer.
        if let ctl { p.setNotifyValue(true, for: ctl) }
        onReady?()
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, error == nil, let value = c.value else { return }
        if c.uuid == Self.ctlUUID { onControlFrame?(value); return }
        guard c.uuid == Self.txUUID else { return }
        if let envelope = reassembler.add(value) {
            onEnvelope?(envelope)
        }
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) {
        guard p === peripheral, c.uuid == Self.rxUUID else { return }
        if let error {
            appLog.error("Write failed: \(String(describing: error), privacy: .public)")
        }
        writeInFlight = false
        pump()
    }

    func peripheralIsReady(toSendWriteWithoutResponse p: CBPeripheral) {
        guard p === peripheral else { return }
        onControlWritable?()
    }

    func peripheral(_ p: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        guard p === peripheral, invalidatedServices.contains(where: { $0.uuid == Self.serviceUUID }) else { return }
        // The Fold restarted its GATT server: rediscover.
        resetLink()
        state = .connecting
        p.discoverServices([Self.serviceUUID])
    }
}
