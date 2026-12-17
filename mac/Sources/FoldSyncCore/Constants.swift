import Foundation

/// Constants from docs/protocol.md (v1).
public enum FoldSyncProtocol {
    public static let version = 1
    public static let appVersion = "0.1.0"

    /// Receivers keep this many recent message ids.
    public static let recentIdCapacity = 256
    /// Messages older than this (ms) are dropped (replay guard).
    public static let maxMessageAgeMs: Int64 = 10 * 60 * 1000
    /// Clip text limit in UTF-8 bytes; larger clips are not sent.
    public static let maxClipBytes = 32 * 1024

    public enum BLE {
        public static let serviceUUID = "6b0f0001-5f2e-4d4c-9a51-46d0c0a51a00"
        /// Mac writes to the Fold (Write With Response).
        public static let rxUUID = "6b0f0002-5f2e-4d4c-9a51-46d0c0a51a00"
        /// Fold notifies the Mac.
        public static let txUUID = "6b0f0003-5f2e-4d4c-9a51-46d0c0a51a00"
        /// Universal Control frames: Mac writes without response, Fold notifies (one sealed frame each).
        public static let ctlUUID = "6b0f0004-5f2e-4d4c-9a51-46d0c0a51a00"
    }

    public enum LAN {
        public static let bonjourType = "_foldsync._tcp"
        public static let idleTimeout: TimeInterval = 5
    }
}
