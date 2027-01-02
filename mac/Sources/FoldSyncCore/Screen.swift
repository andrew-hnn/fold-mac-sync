import CryptoKit
import Foundation

/// Screen sharing stream (docs/protocol.md "Screen sharing"): session keys, counter-nonce
/// AES-GCM frames, payload codecs and H.264 Annex B / AVCC helpers. Foundation + CryptoKit only.
public enum ScreenProto {
    public static let screenStart = "screen_start"
    public static let screenStop = "screen_stop"
    /// Fold -> Mac: start ("extend", "mirror") or stop ("stop") screen sharing, asked by an assistant on the Fold.
    public static let screenAsk = "screen_ask"

    public enum Mode: String, Sendable {
        case extend
        case mirror
        /// One Fold app (a notification's) on its own virtual display on the Fold, shown in a Mac window.
        case app
        /// Universal Control (v8): the Mac's keyboard and mouse drive the Fold; no video.
        case control
    }

    public enum FrameType: UInt8, Sendable {
        case hello = 0x01
        case size = 0x02
        /// Fold -> Mac, extend sessions: which Mac screen to show (JSON {"view": "extend"|"mirror"}).
        case view = 0x03
        case displayControls = 0x04
        case videoConfig = 0x10
        case videoFrame = 0x11
        case keyframeRequest = 0x12
        case touchBarFrame = 0x13
        case touch = 0x20
        case scroll = 0x21
        case key = 0x22
        case text = 0x23
        /// Mac -> Fold, when the Fold's HELLO has `"kbd":"hid"`: an 8-byte boot keyboard report (HidKeyboard).
        case hidReport = 0x24
        case displayShortcut = 0x25
        case touchBarToggle = 0x26
        case touchBarInput = 0x27
        /// Mac -> Fold, control sessions: `[buttons u8][x f32][y f32]` (ControlPointer).
        case pointer = 0x28
        /// Mac -> Fold, control sessions: the pointer went back to the Mac.
        case pointerLeave = 0x29
        /// Fold -> Mac, when the Fold's HELLO has `"exit":"fold"`: `[fraction f32]`, the pointer was pushed past the
        /// Fold's edge that faces the Mac this far along it; the Mac takes it back there.
        case pointerExit = 0x2A
        /// Mac -> Fold, same sessions: `[buttons u8][dx f32][dy f32][side u8]` (ControlMove).
        case pointerMove = 0x2B
        case ping = 0x30
        /// Reply to a PING with a payload, echoing it (control sessions measure the Wi-Fi round trip).
        case pong = 0x31
        case bye = 0x3F
        case transferMetadata = 0x40
        case transferPull = 0x41
        case transferChunk = 0x42
        case transferDigest = 0x43
        case transferAck = 0x44
        /// Fold -> Mac: JSON (FilesProtocol.Request).
        case filesRequest = 0x50
        /// Mac -> Fold: JSON (FilesProtocol.Reply).
        case filesReply = 0x51
        /// Mac -> Fold: part of a file, empty at its end.
        case filesData = 0x52
    }

    public enum TouchAction: UInt8, Sendable {
        case down = 0, up = 1, move = 2, cancel = 3, hover = 4, proximityExit = 5
    }

    public enum DisplayShortcut: UInt8, Sendable {
        case undo = 0, redo = 1, escape = 2
        case paint = 3, erase = 4, smallerBrush = 5, largerBrush = 6
    }

    public static let maxFrame = 16 * 1024 * 1024
    public static let pingInterval: TimeInterval = 2
    public static let peerTimeout: TimeInterval = 6
    public static let listenTimeout: TimeInterval = 15

    static let saltPrefix = Data("foldsync-screen-v1".utf8)
    static let info = Data("screen".utf8)

    /// Session key for one direction from that direction's pairing key and the 16-byte session salt.
    public static func sessionKey(directionKey: SymmetricKey, salt: Data) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: directionKey, salt: saltPrefix + salt, info: info, outputByteCount: 32)
    }

    static let bleSalt = Data("foldsync-control-ble".utf8)
    static let bleInfo = Data("ble".utf8)

    /// Key for a control session's frames over BLE, from that direction's session key. Separate from the
    /// TCP key so the two counters never share nonces.
    public static func bleKey(sessionKey: SymmetricKey) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: sessionKey, salt: bleSalt, info: bleInfo, outputByteCount: 32)
    }

    public static func base64url(_ d: Data) -> String {
        d.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// AES-256-GCM with nonce = 4 zero bytes || u64 BE counter, one instance per direction.
public final class CounterCipher {
    private let key: SymmetricKey
    private var counter: UInt64 = 0
    private let lock = NSLock()

    public init(key: SymmetricKey) { self.key = key }

    private func nextNonce() throws -> AES.GCM.Nonce {
        var n = Data(count: 4)
        n.appendBE(counter)
        counter += 1
        return try AES.GCM.Nonce(data: n)
    }

    /// ciphertext || tag
    public func seal(_ plain: Data) throws -> Data {
        lock.lock(); defer { lock.unlock() }
        let box = try AES.GCM.seal(plain, using: key, nonce: try nextNonce())
        return box.ciphertext + box.tag
    }

    public func open(_ sealed: Data) throws -> Data {
        lock.lock(); defer { lock.unlock() }
        guard sealed.count >= 16 else { throw EnvelopeError.tooShort }
        let bytes = Data(sealed)
        let box = try AES.GCM.SealedBox(nonce: try nextNonce(),
                                        ciphertext: bytes.prefix(bytes.count - 16),
                                        tag: bytes.suffix(16))
        return try AES.GCM.open(box, using: key)
    }

    /// `[len u32 BE][ciphertext||tag]` for `[type][payload]`.
    public func frame(_ type: ScreenProto.FrameType, _ payload: Data = Data()) throws -> Data {
        var plain = Data([type.rawValue])
        plain.append(payload)
        let sealed = try seal(plain)
        var out = Data(capacity: 4 + sealed.count)
        out.appendBE(UInt32(sealed.count))
        out.append(sealed)
        return out
    }
}

// MARK: Payloads

public struct TouchEvent: Equatable, Sendable {
    public var action: ScreenProto.TouchAction
    public var pointer: UInt8
    public var x: Float
    public var y: Float

    public struct Pen: Equatable, Sendable {
        public enum Tool: UInt8, Sendable {
            case pen = 1, eraser = 2
        }

        public var tool: Tool
        public var pressure: Float
        public var tilt: Float
        public var orientation: Float

        public init(tool: Tool, pressure: Float, tilt: Float, orientation: Float) {
            self.tool = tool
            self.pressure = pressure
            self.tilt = tilt
            self.orientation = orientation
        }
    }

    public var pen: Pen?

    public init(action: ScreenProto.TouchAction, pointer: UInt8 = 0, x: Float, y: Float, pen: Pen? = nil) {
        self.action = action; self.pointer = pointer; self.x = x; self.y = y; self.pen = pen
    }

    public var payload: Data {
        var d = Data([action.rawValue, pointer])
        d.appendBE(x.bitPattern); d.appendBE(y.bitPattern)
        if let pen {
            d.append(pen.tool.rawValue)
            for value in [pen.pressure, pen.tilt, pen.orientation] { d.appendBE(value.bitPattern) }
        }
        return d
    }

    public init?(payload p: Data) {
        let b = [UInt8](p)
        guard b.count >= 10, let a = ScreenProto.TouchAction(rawValue: b[0]) else { return nil }
        action = a; pointer = b[1]
        x = Float(bitPattern: b.readBE32(2)); y = Float(bitPattern: b.readBE32(6))
        guard x.isFinite, y.isFinite else { return nil }
        if b.count > 10 {
            guard b.count == 23, let tool = Pen.Tool(rawValue: b[10]) else { return nil }
            let pressure = Float(bitPattern: b.readBE32(11))
            let tilt = Float(bitPattern: b.readBE32(15))
            let orientation = Float(bitPattern: b.readBE32(19))
            guard pressure.isFinite, tilt.isFinite, orientation.isFinite else { return nil }
            pen = Pen(tool: tool, pressure: pressure, tilt: tilt, orientation: orientation)
        }
        if pen == nil && (a == .hover || a == .proximityExit) { return nil }
    }
}

public struct ScrollEvent: Equatable, Sendable {
    public var x: Float, y: Float, dx: Float, dy: Float

    public init(x: Float, y: Float, dx: Float, dy: Float) { self.x = x; self.y = y; self.dx = dx; self.dy = dy }

    public var payload: Data {
        var d = Data()
        for v in [x, y, dx, dy] { d.appendBE(v.bitPattern) }
        return d
    }

    public init?(payload p: Data) {
        let b = [UInt8](p)
        guard b.count >= 16 else { return nil }
        x = Float(bitPattern: b.readBE32(0)); y = Float(bitPattern: b.readBE32(4))
        dx = Float(bitPattern: b.readBE32(8)); dy = Float(bitPattern: b.readBE32(12))
    }
}

public enum KeyPayload {
    /// action 0 = down, 1 = up; Android keycode and meta state.
    public static func make(down: Bool, keycode: UInt32, meta: UInt32 = 0) -> Data {
        var d = Data([down ? 0 : 1])
        d.appendBE(keycode); d.appendBE(meta)
        return d
    }
}

public struct VideoConfig: Equatable, Sendable {
    public var width: Int, height: Int
    /// SPS and PPS in Annex B.
    public var csd: Data

    public init(width: Int, height: Int, csd: Data) { self.width = width; self.height = height; self.csd = csd }

    public var payload: Data {
        var d = Data()
        d.appendBE(UInt32(width)); d.appendBE(UInt32(height))
        d.append(csd)
        return d
    }

    public init?(payload p: Data) {
        let b = [UInt8](p)
        guard b.count >= 8 else { return nil }
        width = Int(b.readBE32(0)); height = Int(b.readBE32(4))
        csd = Data(b[8...])
    }
}

public struct VideoFrame: Sendable {
    public var key: Bool
    public var ptsUs: UInt64
    /// One access unit, Annex B.
    public var annexB: Data

    public init(key: Bool, ptsUs: UInt64, annexB: Data) { self.key = key; self.ptsUs = ptsUs; self.annexB = annexB }

    public var payload: Data {
        var d = Data([key ? 1 : 0])
        d.reserveCapacity(9 + annexB.count)
        d.appendBE(ptsUs)
        d.append(annexB)
        return d
    }

    public init?(payload p: Data) {
        let b = [UInt8](p)
        guard b.count >= 9 else { return nil }
        key = (b[0] & 1) != 0
        ptsUs = b.readBE64(1)
        annexB = Data(b[9...])
    }
}

// MARK: H.264 NAL helpers

public enum H264 {
    /// NAL units (without start codes) of an Annex B byte stream.
    public static func nalUnits(annexB: Data) -> [Data] {
        let b = [UInt8](annexB)
        var starts: [(Int, Int)] = [] // (start code index, payload index)
        var i = 0
        while i + 2 < b.count {
            if b[i] == 0, b[i + 1] == 0 {
                if b[i + 2] == 1 { starts.append((i, i + 3)); i += 3; continue }
                if i + 3 < b.count, b[i + 2] == 0, b[i + 3] == 1 { starts.append((i, i + 4)); i += 4; continue }
            }
            i += 1
        }
        var out: [Data] = []
        for (n, s) in starts.enumerated() {
            let end = n + 1 < starts.count ? starts[n + 1].0 : b.count
            if end > s.1 { out.append(Data(b[s.1..<end])) }
        }
        return out
    }

    public static func nalType(_ nal: Data) -> UInt8 { nal.first.map { $0 & 0x1F } ?? 0 }

    /// 4-byte length-prefixed NAL units (AVCC), dropping SPS/PPS/AUD (they live in the format description).
    public static func avcc(fromAnnexB annexB: Data) -> Data {
        var out = Data(capacity: annexB.count + 16)
        for nal in nalUnits(annexB: annexB) {
            let t = nalType(nal)
            if t == 7 || t == 8 || t == 9 { continue }
            out.appendBE(UInt32(nal.count))
            out.append(nal)
        }
        return out
    }

    /// AVCC (4-byte lengths) to Annex B.
    public static func annexB(fromAVCC avcc: Data) -> Data {
        let b = [UInt8](avcc)
        var out = Data(capacity: b.count + 16)
        var i = 0
        while i + 4 <= b.count {
            let len = Int(b.readBE32(i))
            i += 4
            guard len > 0, i + len <= b.count else { break }
            out.append(contentsOf: [0, 0, 0, 1])
            out.append(contentsOf: b[i..<(i + len)])
            i += len
        }
        return out
    }

    public static func annexB(parameterSets: [Data]) -> Data {
        var out = Data()
        for p in parameterSets {
            out.append(contentsOf: [0, 0, 0, 1])
            out.append(p)
        }
        return out
    }
}

// MARK: Byte helpers

extension Data {
    mutating func appendBE(_ v: UInt32) {
        append(contentsOf: [UInt8(v >> 24 & 0xFF), UInt8(v >> 16 & 0xFF), UInt8(v >> 8 & 0xFF), UInt8(v & 0xFF)])
    }

    mutating func appendBE(_ v: UInt64) {
        appendBE(UInt32(v >> 32))
        appendBE(UInt32(v & 0xFFFF_FFFF))
    }
}

extension Array where Element == UInt8 {
    func readBE32(_ i: Int) -> UInt32 {
        UInt32(self[i]) << 24 | UInt32(self[i + 1]) << 16 | UInt32(self[i + 2]) << 8 | UInt32(self[i + 3])
    }

    func readBE64(_ i: Int) -> UInt64 {
        UInt64(readBE32(i)) << 32 | UInt64(readBE32(i + 4))
    }
}

public extension Message {
    /// `bufferMs` > 0 asks the Fold for smooth playback (extend mode; see FramePacer).
    static func screenStart(from: String, sid: String, mode: ScreenProto.Mode, salt: Data, port: UInt16, addrs: [String],
                            bufferMs: Int = 0, notifKey: String? = nil, pkg: String? = nil, ble: Bool = false) -> Message {
        var body: [String: JSONValue] = [
            "sid": .string(sid),
            "mode": .string(mode.rawValue),
            "salt": .string(ScreenProto.base64url(salt)),
            "port": .int(Int64(port)),
            "addrs": .array(addrs.map { .string($0) }),
        ]
        if bufferMs > 0 { body["buffer_ms"] = .int(Int64(bufferMs)) }
        if let notifKey { body["notif_key"] = .string(notifKey) }
        if let pkg { body["pkg"] = .string(pkg) }
        if ble { body["ble"] = .bool(true) }
        return Message(t: ScreenProto.screenStart, from: from, body: body)
    }

    static func screenStop(from: String, sid: String, reason: String? = nil) -> Message {
        var body: [String: JSONValue] = ["sid": .string(sid)]
        if let reason { body["reason"] = .string(String(reason.prefix(200))) }
        return Message(t: ScreenProto.screenStop, from: from, body: body)
    }
}
