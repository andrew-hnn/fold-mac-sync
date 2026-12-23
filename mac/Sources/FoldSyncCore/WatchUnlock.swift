import CryptoKit
import Foundation

/// Wire format, proofs and timing rules for unlocking this Mac with the watch (docs/watch-unlock.md).
/// Every message is one GATT value: a type byte and fixed-size fields; signatures are ASN.1 DER and come last.
public enum WatchUnlock {
    public static let version: UInt8 = 1
    public static let serviceUUID = "6b0f0101-5f2e-4d4c-9a51-46d0c0a51a00"
    /// Mac writes (with response).
    public static let requestUUID = "6b0f0102-5f2e-4d4c-9a51-46d0c0a51a00"
    /// Watch notifies.
    public static let replyUUID = "6b0f0103-5f2e-4d4c-9a51-46d0c0a51a00"

    public static let nonceSize = 32
    /// Uncompressed P-256 point (X9.63).
    public static let publicKeySize = 65

    public enum Refusal: UInt8, Equatable {
        case notPaired = 1
        /// Off the wrist, or not unlocked since it was put on.
        case watchLocked = 2
        case badSignature = 3
        /// No PIN or pattern on the watch, so it can't tell whose wrist it is on.
        case noScreenLock = 4
        case pairingClosed = 5
        case failed = 6
        /// The wearer tapped No.
        case declined = 7
    }

    public enum Request: Equatable {
        case pairHello(macKey: Data)
        case pairNonce(Data)
        /// Asks the wearer to confirm an unlock.
        case challenge(nonce: Data, signature: Data)
        /// Opens a session for relocking, without asking the wearer. Can't unlock anything.
        case attach(nonce: Data, signature: Data)

        public var encoded: Data {
            switch self {
            case .pairHello(let key): Data([0x01, WatchUnlock.version]) + key
            case .pairNonce(let nonce): Data([0x03]) + nonce
            case .challenge(let nonce, let signature): Data([0x10]) + nonce + signature
            case .attach(let nonce, let signature): Data([0x20]) + nonce + signature
            }
        }
    }

    public enum Reply: Equatable {
        case pairCommit(watchKey: Data, commitment: Data)
        case pairReveal(nonce: Data)
        /// The wearer confirmed the code on the watch.
        case pairConfirmed
        /// The wearer confirmed the unlock.
        case proof(signature: Data)
        case attached(signature: Data)
        /// The wearer tapped Lock Mac.
        case lock(signature: Data)
        case refused(Refusal)

        public init?(_ data: Data) {
            guard let type = data.first else { return nil }
            let body = Data(data.dropFirst())
            switch type {
            case 0x02 where body.count == publicKeySize + 32:
                self = .pairCommit(watchKey: Data(body.prefix(publicKeySize)), commitment: Data(body.suffix(32)))
            case 0x04 where body.count == nonceSize: self = .pairReveal(nonce: body)
            case 0x05 where body.isEmpty: self = .pairConfirmed
            case 0x11 where !body.isEmpty: self = .proof(signature: body)
            case 0x21 where !body.isEmpty: self = .attached(signature: body)
            case 0x22 where !body.isEmpty: self = .lock(signature: body)
            case 0x1F where body.count == 1: self = .refused(Refusal(rawValue: body[0]) ?? .failed)
            default: return nil
            }
        }
    }

    // MARK: Proofs

    /// What a watch signature says. Each has its own prefix, so one can't stand in for another.
    public enum Statement: String {
        case unlock = "foldsync-unlock-proof-v1"
        case attached = "foldsync-unlock-attached-v1"
        case lock = "foldsync-unlock-lock-v1"
    }

    private static let challengePrefix = Data("foldsync-unlock-challenge-v1".utf8)
    private static let attachPrefix = Data("foldsync-unlock-attach-v1".utf8)

    public static func challenge(nonce: Data, key: P256.Signing.PrivateKey) throws -> Request {
        .challenge(nonce: nonce, signature: try key.signature(for: challengePrefix + nonce).derRepresentation)
    }

    public static func attach(nonce: Data, key: P256.Signing.PrivateKey) throws -> Request {
        .attach(nonce: nonce, signature: try key.signature(for: attachPrefix + nonce).derRepresentation)
    }

    /// Bound to this Mac's key, so what the watch signed for another Mac is worth nothing here.
    public static func verify(_ statement: Statement, signature: Data, nonce: Data, macKey: Data, watchKey: Data) -> Bool {
        verify(Data(statement.rawValue.utf8) + nonce + macKey, signature: signature, key: watchKey)
    }

    private static func verify(_ message: Data, signature: Data, key: Data) -> Bool {
        guard let key = try? P256.Signing.PublicKey(x963Representation: key),
              let signature = try? P256.Signing.ECDSASignature(derRepresentation: signature) else { return false }
        return key.isValidSignature(signature, for: message)
    }

    // MARK: Pairing (numeric comparison)

    /// The watch commits to its nonce before it sees the Mac's, so nobody in the middle can search for a
    /// key that shows the same code on both screens.
    public static func commitment(watchKey: Data, macKey: Data, watchNonce: Data) -> Data {
        Data(SHA256.hash(data: Data("foldsync-unlock-commit-v1".utf8) + watchKey + macKey + watchNonce))
    }

    /// The six digits both screens show.
    public static func code(watchKey: Data, macKey: Data, macNonce: Data, watchNonce: Data) -> String {
        let hash = SHA256.hash(data: Data("foldsync-unlock-code-v1".utf8) + watchKey + macKey + macNonce + watchNonce)
        let value = hash.prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        let digits = String(value % 1_000_000)
        return String(repeating: "0", count: 6 - digits.count) + digits
    }
}

/// When a locked Mac may look for the watch. Someone has to be at the Mac: the display just woke, or the
/// keyboard or pointer was used. Otherwise locking the Mac by hand would have the watch ask at once.
public struct UnlockPolicy {
    /// Longer than this and the password has to be typed.
    public var maxLocked: TimeInterval = 12 * 3600
    /// How long after the wake or the input the Mac keeps looking.
    public var window: TimeInterval = 10
    /// Input this soon after locking belongs to the locking itself.
    public var settle: TimeInterval = 3

    public init() {}

    /// `lockedFor` is nil when the time of locking isn't known (FoldSync started while locked).
    public func mayLook(lockedFor: TimeInterval?, sinceWake: TimeInterval?, sinceInput: TimeInterval,
                        alreadyTyped: Bool) -> Bool {
        guard !alreadyTyped, let lockedFor, lockedFor < maxLocked else { return false }
        if let sinceWake, sinceWake <= window { return true }
        return sinceInput <= window && lockedFor - sinceInput >= settle
    }
}

/// Evens out signal strength, which jumps by 10 dB and more from one reading to the next.
public struct SignalFilter {
    private static let size = 5
    /// Older readings say nothing about where the watch is now.
    private static let maxAge: TimeInterval = 8
    private static let nearFor: TimeInterval = 0.6

    private var readings: [(rssi: Int, at: Date)] = []

    public init() {}

    public mutating func add(_ rssi: Int, at now: Date) {
        readings.append((rssi, now))
        readings = Array(recent(now).suffix(Self.size))
    }

    private func recent(_ now: Date) -> [(rssi: Int, at: Date)] {
        readings.filter { now.timeIntervalSince($0.at) < Self.maxAge }
    }

    /// The middle reading (the weaker of the two middle ones), or nil when nothing was heard lately.
    public func level(at now: Date) -> Int? {
        let sorted = recent(now).map(\.rssi).sorted()
        return sorted.isEmpty ? nil : sorted[(sorted.count - 1) / 2]
    }

    /// Strong enough, and over a moment rather than in one lucky reading.
    public func isNear(_ minRSSI: Int, at now: Date) -> Bool {
        let recent = recent(now)
        guard let first = recent.first, let last = recent.last, last.at.timeIntervalSince(first.at) >= Self.nearFor,
              let level = level(at: now) else { return false }
        return level >= minRSSI && last.rssi >= minRSSI
    }
}

/// Decides when the watch has left. Counts only once the watch has been near, so a Mac used without it
/// never locks by itself.
public struct LeaveDetector {
    /// dB below the "near" level before the watch counts as gone; signal strength jumps around.
    public var margin = 12
    public var delay: TimeInterval = 10

    private var armed = false
    private var farSince: Date?

    public init() {}

    /// `rssi` is nil when the watch can't be heard. True once it has been away for `delay`.
    public mutating func sample(rssi: Int?, near: Int, at now: Date) -> Bool {
        if let rssi, rssi >= near { armed = true }
        guard armed else { return false }
        if let rssi, rssi >= near - margin {
            farSince = nil
            return false
        }
        let since = farSince ?? now
        farSince = since
        return now.timeIntervalSince(since) >= delay
    }
}
