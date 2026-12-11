import Foundation

public enum MacHandoffProtocol {
    public static let offer = "mac_handoff"
    public static let open = "mac_handoff_open"
    public static let target = "mac_handoff_target"

    public static func webURL(_ string: String?) -> String? {
        guard let string, string.utf8.count <= 4096,
              let parts = URLComponents(string: string),
              let scheme = parts.scheme?.lowercased(), scheme == "https" || scheme == "http",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil
        else { return nil }
        return parts.url?.absoluteString
    }

    public static func companion(for bundleID: String) -> (package: String, url: String?)? {
        // These apps have an Android counterpart, but no shared document or account state.
        let appOnly = ["com.apple.Notes", "com.apple.iCal", "com.apple.Terminal"]
        guard !appOnly.contains(bundleID),
              let entry = HandoffResolver.apps.first(where: { $0.value.macBundleIds.contains(bundleID) })
        else { return nil }
        return (entry.key, webURL(entry.value.site))
    }
}
