import AppKit
import CoreLocation
import CoreWLAN
import Foundation
import os

private let hotspotLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "hotspot")

/// Mac side of the instant hotspot (docs/protocol.md, "Hotspot (v4)"): Location permission (CoreWLAN
/// only reveals SSIDs with it) and joining the Fold's network once it reports `on`.
///
/// Location is requested only when the user first presses Hotspot. CoreWLAN calls block, so they run on
/// a private queue; callbacks arrive on main. Use from the main thread. Logs never contain the SSID or passphrase.
final class HotspotController: NSObject, CLLocationManagerDelegate {
    enum JoinResult: Equatable {
        case joined
        case failed(String)
    }

    enum LocationStatus {
        case notDetermined, denied, authorized
    }

    /// Called on main when Location access changes (e.g. the user answered the prompt).
    var onLocationChange: ((LocationStatus) -> Void)?

    private var location: CLLocationManager?
    private let queue = DispatchQueue(label: "io.github.andrewhnn.foldsync.mac.wlan")
    private var joining = false

    var locationStatus: LocationStatus {
        let status = (location ?? CLLocationManager()).authorizationStatus
        // 3 = authorizedAlways (macOS "authorized"), 4 = authorizedWhenInUse; raw values avoid availability noise.
        switch status.rawValue {
        case 3, 4: return .authorized
        case 0: return .notDetermined
        default: return .denied
        }
    }

    /// Asks for Location once (macOS shows its own prompt). No-op if already answered.
    func requestLocationIfNeeded() {
        let manager = location ?? CLLocationManager()
        if location == nil {
            manager.delegate = self
            location = manager
        }
        guard locationStatus == .notDetermined else { return }
        hotspotLog.info("requesting Location (needed to see Wi-Fi network names)")
        // An accessory app's prompt can end up behind other windows otherwise.
        NSApplication.shared.activate(ignoringOtherApps: true)
        manager.requestWhenInUseAuthorization()
    }

    /// Joins [ssid] with [pass] ("" = open). Retries the scan while the hotspot starts beaconing.
    /// Completion runs on main. A second call while a join is running is ignored.
    func join(ssid: String, pass: String, completion: @escaping (JoinResult) -> Void) {
        guard !joining else { return }
        joining = true
        queue.async {
            let result = HotspotController.joinBlocking(ssid: ssid, pass: pass)
            DispatchQueue.main.async {
                self.joining = false
                switch result {
                case .joined: hotspotLog.info("joined the Fold hotspot")
                case .failed(let why): hotspotLog.error("join failed: \(why, privacy: .public)")
                }
                completion(result)
            }
        }
    }

    /// SSID of the current Wi-Fi network (nil without Location permission or when not associated).
    static func currentSSID() -> String? {
        CWWiFiClient.shared().interface()?.ssid()
    }

    private static func joinBlocking(ssid: String, pass: String) -> JoinResult {
        guard let iface = CWWiFiClient.shared().interface() else { return .failed("No Wi-Fi interface") }
        if !iface.powerOn() {
            do { try iface.setPower(true) } catch { return .failed("Wi-Fi is off") }
        }
        if iface.ssid() == ssid { return .joined }
        var lastError = "Network not found"
        for attempt in 0..<6 {
            if attempt > 0 { Thread.sleep(forTimeInterval: 2) }
            do {
                let networks = try iface.scanForNetworks(withName: ssid)
                // Without Location, ssid is nil on every result; a single hit for a named scan is ours.
                guard let network = networks.first(where: { $0.ssid == ssid })
                    ?? (networks.count == 1 ? networks.first : nil) else {
                    lastError = networks.isEmpty ? "Network not found" : "Network name hidden (Location off?)"
                    continue
                }
                try iface.associate(to: network, password: pass.isEmpty ? nil : pass)
                return .joined
            } catch {
                // NSError descriptions from CoreWLAN don't include the passphrase.
                lastError = (error as NSError).localizedDescription
            }
        }
        return .failed(lastError)
    }

    // MARK: CLLocationManagerDelegate

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        DispatchQueue.main.async {
            let status = self.locationStatus
            hotspotLog.info("Location access: \(String(describing: status), privacy: .public)")
            self.onLocationChange?(status)
        }
    }
}
