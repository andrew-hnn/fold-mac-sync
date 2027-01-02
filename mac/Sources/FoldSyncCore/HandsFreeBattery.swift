/// The AT commands Apple's headsets use to report their battery, which Android reads into the level it keeps
/// for a Bluetooth device. There is no field for charging.
public enum HandsFreeBattery {
    /// Names the sender (a made-up vendor, product and version) and says that it reports a battery (2).
    public static let identify = "AT+XAPL=0000-0000-0100,2"

    /// 0...9. Android shows (step + 1) * 10 per cent, so this picks the nearest ten; 10 % is the lowest it can show.
    public static func step(percent: Int) -> Int {
        min(max((min(max(percent, 0), 100) + 5) / 10 - 1, 0), 9)
    }

    /// One key/value pair; key 1 is the battery. IOBluetooth adds the carriage return.
    public static func report(percent: Int) -> String {
        "AT+IPHONEACCEV=1,1,\(step(percent: percent))"
    }
}
