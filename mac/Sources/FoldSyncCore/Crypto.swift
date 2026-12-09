import CryptoKit
import Foundation

/// Per-direction keys: HKDF-SHA256(salt "foldsync-v1", IKM pairKey, L 32).
public struct SessionKeys {
    public static let salt = Data("foldsync-v1".utf8)
    public static let infoFoldToMac = Data("fold->mac".utf8)
    public static let infoMacToFold = Data("mac->fold".utf8)

    public let foldToMac: SymmetricKey
    public let macToFold: SymmetricKey

    public init(pairKey: Data) {
        let ikm = SymmetricKey(data: pairKey)
        foldToMac = HKDF<SHA256>.deriveKey(inputKeyMaterial: ikm, salt: Self.salt,
                                           info: Self.infoFoldToMac, outputByteCount: 32)
        macToFold = HKDF<SHA256>.deriveKey(inputKeyMaterial: ikm, salt: Self.salt,
                                           info: Self.infoMacToFold, outputByteCount: 32)
    }
}

public enum EnvelopeError: Error, Equatable {
    case tooShort
    case badVersion(UInt8)
}

/// Wire envelope: [0x01][12-byte nonce][AES-256-GCM ciphertext || 16-byte tag], AAD = version byte.
public enum Envelope {
    public static let version: UInt8 = 0x01
    public static let nonceSize = 12
    public static let tagSize = 16
    public static let overhead = 1 + nonceSize + tagSize

    public static func seal(_ plaintext: Data, key: SymmetricKey,
                            nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> Data {
        let box = try AES.GCM.seal(plaintext, using: key, nonce: nonce, authenticating: Data([version]))
        var out = Data([version])
        out.append(nonce.withUnsafeBytes { Data($0) })
        out.append(box.ciphertext)
        out.append(box.tag)
        return out
    }

    public static func open(_ envelope: Data, key: SymmetricKey) throws -> Data {
        let bytes = [UInt8](envelope)
        guard bytes.count >= overhead else { throw EnvelopeError.tooShort }
        guard bytes[0] == version else { throw EnvelopeError.badVersion(bytes[0]) }
        let nonce = try AES.GCM.Nonce(data: Data(bytes[1...nonceSize]))
        let ciphertext = Data(bytes[(1 + nonceSize)..<(bytes.count - tagSize)])
        let tag = Data(bytes[(bytes.count - tagSize)...])
        let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
        return try AES.GCM.open(box, using: key, authenticating: Data([version]))
    }
}

/// Message <-> envelope for one side of the pair.
public struct MessageCodec {
    public enum Role { case mac, fold }

    public let sendKey: SymmetricKey
    public let receiveKey: SymmetricKey

    public init(pairKey: Data, role: Role = .mac) {
        let keys = SessionKeys(pairKey: pairKey)
        switch role {
        case .mac:
            sendKey = keys.macToFold
            receiveKey = keys.foldToMac
        case .fold:
            sendKey = keys.foldToMac
            receiveKey = keys.macToFold
        }
    }

    public func seal(_ message: Message) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.withoutEscapingSlashes]
        return try Envelope.seal(encoder.encode(message), key: sendKey)
    }

    public func open(_ envelope: Data) throws -> Message {
        try JSONDecoder().decode(Message.self, from: Envelope.open(envelope, key: receiveKey))
    }
}
