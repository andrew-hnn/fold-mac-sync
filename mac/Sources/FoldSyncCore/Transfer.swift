import CryptoKit
import Foundation

public enum TransferProtocol {
    public static let capability = "transferV1"
    public static let fileClipboardCapability = "fileClipboardV1"
    public static let request = "transfer_request"
    public static let offer = "transfer_offer"
    public static let cancel = "transfer_cancel"
    public static let chunkSize = 256 * 1024
    public static let idleTimeout: TimeInterval = 20
    public static let totalTimeout: TimeInterval = 600

    public enum Purpose: String, Codable, Sendable {
        case clipboard, file, fileClipboard

        public var maxLength: Int64 {
            switch self {
            case .clipboard: return 32 * 1024 * 1024
            case .file, .fileClipboard: return 512 * 1024 * 1024
            }
        }
    }

    public struct Metadata: Codable, Equatable, Sendable {
        public let purpose: Purpose
        public let name: String
        public let mime: String
        public let length: Int64

        public init(purpose: Purpose, name: String, mime: String, length: Int64) {
            self.purpose = purpose
            self.name = name
            self.mime = mime
            self.length = length
        }

        public var isValid: Bool {
            guard length >= 0, length <= purpose.maxLength,
                  !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  name != ".", name != "..", name.utf8.count <= 200,
                  !name.contains("/"), !name.contains("\\"),
                  name.rangeOfCharacter(from: .controlCharacters) == nil,
                  mime.utf8.count <= 127, mime.contains("/"),
                  mime.utf8.allSatisfy({ (33...126).contains($0) }) else { return false }
            return purpose != .clipboard || (length > 0 && ["image/png", "image/jpeg"].contains(mime))
        }
    }

    public static func key(_ directionKey: SymmetricKey, id: String) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: directionKey,
                              salt: Data(("foldsync-transfer-v1:" + id).utf8),
                              info: Data("transfer".utf8), outputByteCount: 32)
    }
}
