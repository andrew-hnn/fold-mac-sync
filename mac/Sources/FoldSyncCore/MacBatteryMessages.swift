import Foundation

/// Body of `mac_battery` (Mac -> Fold). See docs/protocol.md, "The Mac's battery".
public struct MacBatteryReport: Equatable {
    public var level: Int
    public var charging: Bool
    /// This Mac's classic Bluetooth address, "AA:BB:CC:DD:EE:FF": how the Fold finds the paired device.
    public var address: String
    /// False while the Mac takes calls over hands-free: the Fold then leaves the device type alone.
    public var mark: Bool

    public init(level: Int, charging: Bool, address: String, mark: Bool) {
        self.level = min(max(level, 0), 100)
        self.charging = charging
        // IOBluetooth writes "aa-bb-..".
        self.address = address.uppercased().replacingOccurrences(of: "-", with: ":")
        self.mark = mark
    }
}

/// Body of `mac_battery_state` (Fold -> Mac).
public struct MacBatteryState: Equatable {
    /// The Fold won't use this Mac for calls, so the hands-free link may be opened.
    public var marked: Bool
    /// "not_paired", "shizuku" or "failed".
    public var error: String?

    public init?(message: Message) {
        guard message.t == MessageType.macBatteryState, case .bool(let marked)? = message.body["marked"] else { return nil }
        self.marked = marked
        error = message.body["error"]?.stringValue
    }
}

extension Message {
    /// `mac_battery`. Nil says that the switch is off.
    public static func macBattery(from: String, _ report: MacBatteryReport?) -> Message {
        var body: [String: JSONValue] = ["on": .bool(report != nil)]
        if let report {
            body["level"] = .int(Int64(report.level))
            body["charging"] = .bool(report.charging)
            body["address"] = .string(report.address)
            body["mark"] = .bool(report.mark)
        }
        return Message(t: MessageType.macBattery, from: from, body: body)
    }
}
