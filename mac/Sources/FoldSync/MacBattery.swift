import Foundation
import IOKit.ps

/// This Mac's own battery.
struct MacBattery: Equatable {
    var percent: Int
    var charging: Bool

    /// Nil on a Mac without a battery.
    static func read() -> MacBattery? {
        guard let info = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let sources = IOPSCopyPowerSourcesList(info)?.takeRetainedValue() else { return nil }
        for source in sources as [CFTypeRef] {
            guard let d = IOPSGetPowerSourceDescription(info, source)?.takeUnretainedValue() as? [String: Any],
                  d[kIOPSTypeKey] as? String == kIOPSInternalBatteryType, // not a UPS
                  let current = d[kIOPSCurrentCapacityKey] as? Int,
                  let max = d[kIOPSMaxCapacityKey] as? Int, max > 0 else { continue }
            return MacBattery(percent: current * 100 / max, charging: d[kIOPSIsChargingKey] as? Bool ?? false)
        }
        return nil
    }
}

/// Tells when a power source changes, so nothing polls. Lives as long as the app.
final class MacBatteryWatcher {
    var onChange: (() -> Void)?

    func start() {
        let context = Unmanaged.passUnretained(self).toOpaque()
        guard let source = IOPSNotificationCreateRunLoopSource({ context in
            guard let context else { return }
            Unmanaged<MacBatteryWatcher>.fromOpaque(context).takeUnretainedValue().onChange?()
        }, context)?.takeRetainedValue() else { return }
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .commonModes)
    }
}
