import Foundation
import CoreAudio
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
        /// HFP is up (Answer / Hang up work) but macOS refused the call-audio (SCO) link, so audio stays on the Fold.
        case connectedNoAudio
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

    /// The link is only there for the Mac's battery on the phone: no audio through it. The phone is told so too.
    var batteryOnly = false {
        didSet {
            guard batteryOnly else { return }
            wantAudio = false
            if let hf, hf.isSCOConnected() { hf.disconnectSCO() }
        }
    }
    /// IOBluetooth still sends its own commands just after connecting.
    private let settleDelay: TimeInterval = 3

    /// This Mac's classic Bluetooth address.
    static func ownAddress() -> String? {
        IOBluetoothHostController.default()?.addressAsString()
    }

    /// Features the Mac advertises in AT+BRSF. Narrowband (CVSD) only: no codec negotiation (so the phone
    /// doesn't try mSBC/wideband first) and no EC/NR bit (so the phone keeps its own echo cancelling on).
    static let hfFeatures: UInt32 =
        IOBluetoothHandsFreeDeviceFeatures.threeWayCalling.rawValue
        | IOBluetoothHandsFreeDeviceFeatures.cliPresentation.rawValue
        | IOBluetoothHandsFreeDeviceFeatures.remoteVolumeControl.rawValue
        | IOBluetoothHandsFreeDeviceFeatures.enhancedCallStatus.rawValue

    /// A call answered on the Mac is waiting for its audio link.
    private var wantAudio = false
    private var audioAttempts = 0
    private let maxAudioAttempts = 3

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
            // Must be set before connect(): it goes out in AT+BRSF during the service-level connection.
            hf?.supportedFeatures = Self.hfFeatures
        }
        guard let hf else {
            status = .noDevice
            return
        }
        if hf.isConnected {
            if status != .connectedNoAudio { status = .connected }
            return
        }
        hfLog.info("HFP connecting")
        status = .connecting
        hf.connect()
        scheduleRetry()
    }

    /// Answers the ringing call over HFP and moves its audio to the Mac. False if HFP isn't connected.
    ///
    /// Two ways audio can arrive: the phone opens SCO itself once it routes the call to us (bluetoothd
    /// accepts it if it can), or we open it with connectSCO. We ask once now and again when the call
    /// turns active, at most `maxAudioAttempts` times.
    func answer() -> Bool {
        guard let hf, hf.isConnected else { return false }
        hf.acceptCall()
        wantAudio = true
        audioAttempts = 0
        hfLog.info("HFP answer")
        requestAudio(reason: "answer")
        return true
    }

    private func requestAudio(reason: String) {
        guard let hf, hf.isConnected, wantAudio else { return }
        if hf.isSCOConnected() { return }
        guard audioAttempts < maxAudioAttempts else { return }
        audioAttempts += 1
        hfLog.info("HFP connectSCO (\(reason, privacy: .public), try \(self.audioAttempts, privacy: .public))")
        hf.connectSCO()
    }

    /// Ends (or rejects) the call over HFP. False if HFP isn't connected.
    func endCall() -> Bool {
        guard let hf, hf.isConnected else { return false }
        wantAudio = false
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
        guard enabled else {
            device?.disconnect() // switched off while it was connecting
            return
        }
        let code = status?.intValue ?? -1
        let ok = code == 0 || (device?.isConnected ?? false)
        let ours = String(device?.supportedFeatures ?? 0, radix: 16)
        let ag = String(device?.deviceSupportedFeatures ?? 0, radix: 16)
        hfLog.info("HFP connected callback status=\(code, privacy: .public) ok=\(ok, privacy: .public) hf=0x\(ours, privacy: .public) ag=0x\(ag, privacy: .public)")
        self.status = ok ? .connected : .disconnected
        if ok {
            retryTimer?.invalidate()
            retryTimer = nil
            DispatchQueue.main.asyncAfter(deadline: .now() + settleDelay) { [weak self] in
                guard let self, self.batteryOnly, let hf = self.hf, hf.isConnected else { return }
                // A second guard beside the phone's mark: don't send calls here. The phone remembers it.
                hf.send(atCommand: "AT+ANDROID=SINKAUDIOPOLICY,1,2,1")
            }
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

    // Despite its name this also reports failures: kIOReturnUnsupported (0xE00002C7) when bluetoothd
    // won't set up SCO for us. On macOS 26/27 bluetoothd also declines the phone's own SCO request
    // (HOST_REJ_RESOURCES), so the Fold falls back to its earpiece.
    func handsFree(_ device: IOBluetoothHandsFree!, scoConnectionOpened status: NSNumber!) {
        let code = status?.int32Value ?? -1
        let hex = String(UInt32(bitPattern: code), radix: 16)
        hfLog.info("HFP audio (SCO) open result=0x\(hex, privacy: .public)")
        if code == 0, batteryOnly {
            device?.disconnectSCO()
            return
        }
        if code == 0 {
            if self.status == .connectedNoAudio { self.status = .connected }
            logBluetoothAudioDevices()
            return
        }
        guard wantAudio else { return }
        if audioAttempts >= maxAudioAttempts {
            wantAudio = false
            hfLog.error("HFP: macOS refused call audio; it stays on the Fold")
            self.status = .connectedNoAudio
        } else {
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
                self?.requestAudio(reason: "retry")
            }
        }
    }

    func handsFree(_ device: IOBluetoothHandsFree!, scoConnectionClosed status: NSNumber!) {
        hfLog.info("HFP audio (SCO) closed status=\(status?.intValue ?? -1, privacy: .public)")
    }

    func handsFree(_ device: IOBluetoothHandsFreeDevice!, isCallActive: NSNumber!) {
        let active = isCallActive?.boolValue ?? false
        hfLog.info("HFP call active=\(active, privacy: .public)")
        if active {
            requestAudio(reason: "call active")
        } else {
            wantAudio = false
        }
    }

    /// Which CoreAudio devices are Bluetooth once SCO is up (to see how macOS exposes the phone's audio).
    private func logBluetoothAudioDevices() {
        for d in BluetoothAudioDevices.list() {
            hfLog.info("BT audio device \(d.name, privacy: .public) in=\(d.hasInput, privacy: .public) out=\(d.hasOutput, privacy: .public)")
        }
    }
}

/// Bluetooth devices CoreAudio knows about (diagnostics only).
enum BluetoothAudioDevices {
    struct Device { var name: String; var hasInput: Bool; var hasOutput: Bool }

    static func list() -> [Device] {
        var addr = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDevices,
                                              mScope: kAudioObjectPropertyScopeGlobal,
                                              mElement: kAudioObjectPropertyElementMain)
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size) == noErr else { return [] }
        var ids = [AudioDeviceID](repeating: 0, count: Int(size) / MemoryLayout<AudioDeviceID>.size)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size, &ids) == noErr else { return [] }
        return ids.compactMap { id in
            guard let transport: UInt32 = property(id, kAudioDevicePropertyTransportType),
                  transport == kAudioDeviceTransportTypeBluetooth || transport == kAudioDeviceTransportTypeBluetoothLE
            else { return nil }
            var nameAddr = AudioObjectPropertyAddress(mSelector: kAudioObjectPropertyName,
                                                      mScope: kAudioObjectPropertyScopeGlobal,
                                                      mElement: kAudioObjectPropertyElementMain)
            var name: Unmanaged<CFString>?
            var nameSize = UInt32(MemoryLayout<Unmanaged<CFString>?>.size)
            AudioObjectGetPropertyData(id, &nameAddr, 0, nil, &nameSize, &name)
            return Device(name: (name?.takeRetainedValue() as String?) ?? "?",
                          hasInput: streams(id, kAudioObjectPropertyScopeInput) > 0,
                          hasOutput: streams(id, kAudioObjectPropertyScopeOutput) > 0)
        }
    }

    private static func property<T>(_ id: AudioObjectID, _ selector: AudioObjectPropertySelector) -> T? {
        var addr = AudioObjectPropertyAddress(mSelector: selector, mScope: kAudioObjectPropertyScopeGlobal,
                                              mElement: kAudioObjectPropertyElementMain)
        var size = UInt32(MemoryLayout<T>.size)
        let p = UnsafeMutablePointer<T>.allocate(capacity: 1)
        defer { p.deallocate() }
        guard AudioObjectGetPropertyData(id, &addr, 0, nil, &size, p) == noErr else { return nil }
        return p.pointee
    }

    private static func streams(_ id: AudioObjectID, _ scope: AudioObjectPropertyScope) -> Int {
        var addr = AudioObjectPropertyAddress(mSelector: kAudioDevicePropertyStreams, mScope: scope,
                                              mElement: kAudioObjectPropertyElementMain)
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(id, &addr, 0, nil, &size) == noErr else { return 0 }
        return Int(size) / MemoryLayout<AudioStreamID>.size
    }
}
