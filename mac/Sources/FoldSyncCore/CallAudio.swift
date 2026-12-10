import CryptoKit
import Foundation

/// Call audio over Wi-Fi (protocol v5). See docs/protocol.md, "Call audio (v5)".
///
/// Stream frame on the TCP socket: `[u32 big-endian length][envelope]`; envelope as everywhere else
/// (Fold -> Mac sealed with kFoldToMac, Mac -> Fold with kMacToFold). Envelope plaintext: `[u8 type][payload]`.
public enum AudioFrame {
    public enum Kind: UInt8 {
        /// PCM16 little-endian, 16 kHz, mono; normally 20 ms (640 bytes).
        case pcm = 1
        /// End of stream, empty payload.
        case end = 2
        /// First frame from the Fold: UTF-8 call id of the `audio_offer` it answers.
        case start = 3
    }

    public static let sampleRate = 16_000
    public static let frameSamples = 320
    public static let frameBytes = 640
    /// Longer envelopes are a protocol error.
    public static let maxEnvelope = 16 * 1024

    /// Length-prefixed sealed frame.
    public static func encode(type: UInt8, payload: Data = Data(), key: SymmetricKey,
                              nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> Data {
        var plain = Data([type])
        plain.append(payload)
        let env = try Envelope.seal(plain, key: key, nonce: nonce)
        var out = Data(capacity: 4 + env.count)
        let n = UInt32(env.count)
        out.append(contentsOf: [UInt8(n >> 24 & 0xFF), UInt8(n >> 16 & 0xFF), UInt8(n >> 8 & 0xFF), UInt8(n & 0xFF)])
        out.append(env)
        return out
    }

    /// (type, payload) of one envelope; throws if it does not authenticate or is empty.
    public static func open(_ envelope: Data, key: SymmetricKey) throws -> (type: UInt8, payload: Data) {
        let plain = try Envelope.open(envelope, key: key)
        guard let t = plain.first else { throw EnvelopeError.tooShort }
        return (t, Data(plain.dropFirst()))
    }

    /// PCM16 little-endian bytes of `samples`.
    public static func pcmBytes(_ samples: [Int16]) -> Data {
        var d = Data(capacity: samples.count * 2)
        for s in samples {
            let u = UInt16(bitPattern: s)
            d.append(UInt8(u & 0xFF))
            d.append(UInt8(u >> 8))
        }
        return d
    }

    /// Samples of PCM16 little-endian bytes (an odd trailing byte is ignored).
    public static func pcmSamples(_ data: Data) -> [Int16] {
        let b = [UInt8](data)
        var out = [Int16](repeating: 0, count: b.count / 2)
        for i in 0..<out.count {
            out[i] = Int16(bitPattern: UInt16(b[2 * i]) | UInt16(b[2 * i + 1]) << 8)
        }
        return out
    }

    /// Root mean square level (a number only, never content).
    public static func rms(_ samples: [Int16]) -> Int {
        guard !samples.isEmpty else { return 0 }
        var sum = 0.0
        for s in samples { sum += Double(s) * Double(s) }
        return Int((sum / Double(samples.count)).squareRoot())
    }
}

/// Splits a byte stream into length-prefixed envelopes.
public struct AudioFrameReader {
    public enum ReadError: Error, Equatable { case badLength(UInt32) }

    private var buffer = Data()

    public init() {}

    public mutating func append(_ data: Data) { buffer.append(data) }

    /// The next complete envelope, nil if more bytes are needed. Throws on a bad length (close the stream).
    public mutating func next() throws -> Data? {
        guard buffer.count >= 4 else { return nil }
        let s = buffer.startIndex
        let len = UInt32(buffer[s]) << 24 | UInt32(buffer[s + 1]) << 16 | UInt32(buffer[s + 2]) << 8 | UInt32(buffer[s + 3])
        guard len > 0, len <= UInt32(AudioFrame.maxEnvelope) else { throw ReadError.badLength(len) }
        guard buffer.count >= 4 + Int(len) else { return nil }
        let env = Data(buffer[(s + 4)..<(s + 4 + Int(len))])
        buffer = Data(buffer[(s + 4 + Int(len))...])
        return env
    }
}

/// Collects arbitrary-length PCM into fixed 20 ms frames (Mac mic -> Fold).
public struct PCMFramer {
    private var pending: [Int16] = []
    public let frameSamples: Int

    public init(frameSamples: Int = AudioFrame.frameSamples) { self.frameSamples = frameSamples }

    public mutating func push(_ samples: [Int16]) -> [[Int16]] {
        pending.append(contentsOf: samples)
        var out: [[Int16]] = []
        while pending.count >= frameSamples {
            out.append(Array(pending[0..<frameSamples]))
            pending.removeFirst(frameSamples)
        }
        return out
    }
}

/// `audio_offer` (Mac -> Fold over BLE).
public struct AudioOffer: Equatable {
    /// The Fold tries at most this many addresses.
    public static let maxAddrs = 8

    public var addrs: [String]
    public var port: UInt16
    public var call: String
    public var mic: Bool

    public init(addrs: [String], port: UInt16, call: String, mic: Bool) {
        self.addrs = addrs
        self.port = port
        self.call = call
        self.mic = mic
    }

    public init?(message: Message) {
        guard message.t == MessageType.audioOffer,
              case .array(let list)? = message.body["addrs"],
              let port = message.body["port"]?.intValue, port > 0, port <= 65535,
              let call = message.string("call"), !call.isEmpty else { return nil }
        let addrs = list.compactMap { $0.stringValue }.filter(AudioOffer.isIPv4)
        guard !addrs.isEmpty else { return nil }
        var mic = false
        if case .bool(let b)? = message.body["mic"] { mic = b }
        self.init(addrs: addrs, port: UInt16(port), call: call, mic: mic)
    }

    public var body: [String: JSONValue] {
        [
            "addrs": .array(addrs.map(JSONValue.string)),
            "port": .int(Int64(port)),
            "call": .string(call),
            "mic": .bool(mic),
        ]
    }

    public static func isIPv4(_ s: String) -> Bool {
        let parts = s.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return false }
        return parts.allSatisfy { p in
            !p.isEmpty && p.count <= 3 && p.allSatisfy { $0.isASCII && $0.isNumber } && (Int(p) ?? 999) <= 255
        }
    }
}

extension Message {
    public static func audioOffer(from: String, _ offer: AudioOffer) -> Message {
        Message(t: MessageType.audioOffer, from: from, body: offer.body)
    }
}
