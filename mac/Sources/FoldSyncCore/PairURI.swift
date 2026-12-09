import Foundation

public enum Base64URL {
    public static func encode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func decode(_ string: String) -> Data? {
        var s = string
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
        let rem = s.count % 4
        if rem > 0 { s += String(repeating: "=", count: 4 - rem) }
        return Data(base64Encoded: s)
    }
}

/// foldsync://pair?v=1&id=<macDeviceId>&name=<urlencoded>&k=<base64url(pairKey), no padding>
public struct PairInfo: Equatable {
    public var macDeviceId: String
    public var name: String
    public var pairKey: Data

    public init(macDeviceId: String, name: String, pairKey: Data) {
        self.macDeviceId = macDeviceId
        self.name = name
        self.pairKey = pairKey
    }

    /// RFC 3986 unreserved characters; everything else is percent-encoded (space -> %20).
    private static let unreserved = CharacterSet(
        charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")

    private static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: unreserved) ?? ""
    }

    public var uri: String {
        "foldsync://pair?v=\(FoldSyncProtocol.version)&id=\(Self.enc(macDeviceId))"
            + "&name=\(Self.enc(name))&k=\(Base64URL.encode(pairKey))"
    }

    public init?(uri: String) {
        guard let c = URLComponents(string: uri), c.scheme == "foldsync", c.host == "pair",
              let items = c.queryItems else { return nil }
        func value(_ key: String) -> String? { items.first(where: { $0.name == key })?.value }
        guard value("v") == "\(FoldSyncProtocol.version)",
              let id = value("id"), let name = value("name"),
              let k = value("k"), let key = Base64URL.decode(k) else { return nil }
        self.init(macDeviceId: id, name: name, pairKey: key)
    }
}
