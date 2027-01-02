import Foundation

public enum ChunkError: Error, Equatable {
    /// Writable length leaves no room for payload after the 3-byte header.
    case writeLengthTooSmall
    /// Envelope would need more than 255 chunks.
    case tooLarge
}

/// BLE chunking: each chunk is [msgSeq u8][index u8][count u8][payload], payload = writable length - 3.
public enum Chunker {
    public static let headerSize = 3
    public static let maxChunks = 255

    public static func split(_ envelope: Data, seq: UInt8, maxWriteLength: Int) throws -> [Data] {
        let payloadSize = maxWriteLength - headerSize
        guard payloadSize > 0 else { throw ChunkError.writeLengthTooSmall }
        let bytes = [UInt8](envelope)
        let count = max(1, (bytes.count + payloadSize - 1) / payloadSize)
        guard count <= maxChunks else { throw ChunkError.tooLarge }
        var chunks: [Data] = []
        chunks.reserveCapacity(count)
        for i in 0..<count {
            let start = i * payloadSize
            let end = min(start + payloadSize, bytes.count)
            var chunk = Data([seq, UInt8(i), UInt8(count)])
            chunk.append(contentsOf: bytes[start..<end])
            chunks.append(chunk)
        }
        return chunks
    }
}

/// Reassembles chunks by msgSeq; partial messages are dropped 15 s after their last chunk.
public struct Reassembler {
    public static let timeout: TimeInterval = 15

    private struct Partial {
        var count: Int
        var parts: [Int: Data]
        /// When its last chunk came: a large message on a slow link may take long.
        var heard: Date
    }

    private var partials: [UInt8: Partial] = [:]

    public init() {}

    public var pendingCount: Int { partials.count }

    public mutating func reset() { partials.removeAll() }

    /// Feeds one chunk; returns the full envelope when the last missing chunk arrives.
    public mutating func add(_ chunk: Data, now: Date = Date()) -> Data? {
        let bytes = [UInt8](chunk)
        guard bytes.count >= Chunker.headerSize else { return nil }
        let seq = bytes[0]
        let index = Int(bytes[1])
        let count = Int(bytes[2])
        guard count >= 1, index < count else { return nil }

        partials = partials.filter { now.timeIntervalSince($0.value.heard) <= Self.timeout }

        var partial = partials[seq] ?? Partial(count: count, parts: [:], heard: now)
        // Different count or repeated index means the sender's seq wrapped to a new message.
        if partial.count != count || partial.parts[index] != nil {
            partial = Partial(count: count, parts: [:], heard: now)
        }
        partial.heard = now
        partial.parts[index] = Data(bytes[Chunker.headerSize...])

        guard partial.parts.count == count else {
            partials[seq] = partial
            return nil
        }
        partials[seq] = nil
        var out = Data()
        for i in 0..<count {
            if let part = partial.parts[i] { out.append(part) }
        }
        return out
    }
}
