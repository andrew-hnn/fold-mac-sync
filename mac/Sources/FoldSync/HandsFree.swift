import Foundation
import IOBluetooth
import os

private let hfLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "handsfree")

/// A classic-Bluetooth device paired with the Mac (System Settings > Bluetooth).
struct PairedBluetoothDevice: Identifiable, Equatable {
    var name: String
    var address: String
    var id: String { address }
}

/// Optional "Use Mac for call audio": the Mac acts as a Bluetooth hands-free unit (HFP) for the Fold via
/// IOBluetoothHandsFreeDevice, so Answer on the Mac takes the call with the Mac's mic and speakers.
///
/// Kept apart from everything else: if IOBluetooth refuses (not paired, Bluetooth off, phone out of range),
/// `isConnected` stays false and AppState falls back to the FoldSync `call_action` over BLE.
/// The Fold must be paired with the Mac once in System Settings > Bluetooth.
///
/// IOBluetooth calls its delegate on the main run loop; call everything here from main.
final class HandsFree: NSObject, IOBluetoothHandsFreeDeviceDelegate {
    enum Status: Equatable {
        case off
        case noDevice
        case connecting
        case connected
        case disconnected
    }

    /// Called on main whenever `status` changes.
    var onStatus: ((Status) -> Void)?
    private(set) var status: Status = .off {
        didSet { if status != oldValue { onStatus?(status) } }
    }

    private var hf: IOBluetoothHandsFreeDevice?
    private var address: String?
    private var enabled = false
    private var retryTimer: Timer?
    /// Retry interval while enabled but not connected (phone out of range, Bluetooth off).
    private let retryInterval: TimeInterval = 60

    var isConnected: Bool { hf?.isConnected ?? false }

    /// Devices paired with the Mac, Fold-looking names first.
    static func pairedDevices() -> [PairedBluetoothDevice] {
        let all = (IOBluetoothDevice.pairedDevices() as? [IOBluetoothDevice]) ?? []
        let list = all.compactMap { d -> PairedBluetoothDevice? in
            guard let addr = d.addressString, !addr.isEmpty else { return nil }
            return PairedBluetoothDevice(name: d.name ?? addr, address: addr)
        }
        return list.sorted { a, b in
            let fa = a.name.localizedCaseInsensitiveContains("fold")
            let fb = b.name.localizedCaseInsensitiveContains("fold")
            if fa != fb { return fa }
            return a.name.localizedCaseInsensitiveCompare(b.name) == .orderedAscending
        }
    }

    /// First paired device whose name contains "Fold", if any.
    static func guessFoldAddress() -> String? {
        pairedDevices().first { $0.name.localizedCaseInsensitiveContains("fold") }?.address
    }

    /// Turns the hands-free link on (connects to `address`) or off (disconnects).
    func configure(enabled: Bool, address: String?) {
        let changed = address != self.address
        self.enabled = enabled
        self.address = address
        if !enabled {
            teardown()
            status = .off
            return
        }
        if changed { teardown() }
        connect()
    }

    /// Connects if enabled and not connected. Safe to call often (e.g. when a call starts ringing).
    func connect() {
        guard enabled else { return }
        guard let address, !address.isEmpty, let device = IOBluetoothDevice(addressString: address) else {
            hfLog.info("No Bluetooth device chosen for call audio")
            status = .noDevice
            return
        }
        if hf == nil {
            hf = IOBluetoothHandsFreeDevice(device: device, delegate: self)
        }
        guard let hf else {
            status = .noDevice
            return
        }
        if hf.isConnected {
            status = .connected
            return
        }
        hfLog.info("HFP connecting")
        status = .connecting
        hf.connect()
        scheduleRetry()
    }

    /// Answers the ringing call over HFP and moves its audio to the Mac. False if HFP isn't connected.
    func answer() -> Bool {
        guard let hf, hf.isConnected else { return false }
        hf.acceptCall()
        hf.transferAudioToComputer()
        hfLog.info("HFP answer + transfer audio to Mac")
        return true
    }

    /// Ends (or rejects) the call over HFP. False if HFP isn't connected.
    func endCall() -> Bool {
        guard let hf, hf.isConnected else { return false }
        hf.endCall()
        hfLog.info("HFP end call")
        return true
    }

    private func teardown() {
        retryTimer?.invalidate()
        retryTimer = nil
        if let hf, hf.isConnected { hf.disconnect() }
        hf = nil
    }

    private func scheduleRetry() {
        guard retryTimer == nil else { return }
        retryTimer = Timer.scheduledTimer(withTimeInterval: retryInterval, repeats: true) { [weak self] _ in
            guard let self else { return }
            if !self.enabled || self.isConnected {
                self.retryTimer?.invalidate()
                self.retryTimer = nil
                return
            }
            self.connect()
        }
    }

    // MARK: IOBluetoothHandsFreeDelegate
    // Signatures follow the IUO style of the IOBluetooth headers (as in icoainc/phonebt HFPDelegate.swift).

    func handsFree(_ device: IOBluetoothHandsFree!, connected status: NSNumber!) {
        let code = status?.intValue ?? -1
        let ok = code == 0 || (device?.isConnected ?? false)
        hfLog.info("HFP connected callback status=\(code, privacy: .public) ok=\(ok, privacy: .public)")
        self.status = ok ? .connected : .disconnected
        if ok {
            retryTimer?.invalidate()
            retryTimer = nil
        } else {
            scheduleRetry()
        }
    }

    func handsFree(_ device: IOBluetoothHandsFree!, disconnected status: NSNumber!) {
        hfLog.info("HFP disconnected status=\(status?.intValue ?? -1, privacy: .public)")
        guard enabled else { return }
        self.status = .disconnected
        scheduleRetry()
    }

    func handsFree(_ device: IOBluetoothHandsFree!, scoConnectionOpened status: NSNumber!) {
        hfLog.info("HFP audio (SCO) opened status=\(status?.intValue ?? -1, privacy: .public)")
    }

    func handsFree(_ device: IOBluetoothHandsFree!, scoConnectionClosed status: NSNumber!) {
        hfLog.info("HFP audio (SCO) closed status=\(status?.intValue ?? -1, privacy: .public)")
    }
}
