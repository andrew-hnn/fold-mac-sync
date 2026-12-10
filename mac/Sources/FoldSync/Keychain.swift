import Foundation
import Security

/// Generic-password items for FoldSync's secrets.
///
/// Prefers the data-protection keychain (no per-binary access prompts). That needs a provisioned
/// application identifier; builds without one get errSecMissingEntitlement there and use the legacy
/// login keychain. A legacy item trusts the code signature that saved it: every build signed with the
/// same Apple Development certificate (scripts/bundle.sh with FOLDSYNC_SIGN_IDENTITY) matches, so one
/// "Always Allow" covers rebuilds. An ad-hoc signed build does not match: macOS then asks again at
/// launch, and if it is allowed it can re-save the item for itself. Don't run ad-hoc builds on a
/// paired Mac.
enum Keychain {
    static let service = "io.github.andrewhnn.foldsync.mac"

    /// nil until known; false after errSecMissingEntitlement.
    nonisolated(unsafe) private static var dataProtection: Bool?
    private static let lock = NSLock()

    private static func baseQuery(_ account: String, dp: Bool) -> [String: Any] {
        var q: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        if dp { q[kSecUseDataProtectionKeychain as String] = true }
        return q
    }

    private static var useDP: Bool {
        lock.lock(); defer { lock.unlock() }
        return dataProtection != false
    }

    private static func note(_ status: OSStatus) {
        if status == errSecMissingEntitlement {
            lock.lock()
            if dataProtection != false { appLog.info("keychain: data-protection keychain unavailable (no entitlement), using the login keychain") }
            dataProtection = false
            lock.unlock()
        } else if status == errSecSuccess || status == errSecItemNotFound || status == errSecDuplicateItem {
            lock.lock(); if dataProtection == nil { dataProtection = true }; lock.unlock()
        }
    }

    @discardableResult
    static func save(_ data: Data, account: String) -> Bool {
        delete(account: account)
        if useDP {
            var q = baseQuery(account, dp: true)
            q[kSecValueData as String] = data
            q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            let s = SecItemAdd(q as CFDictionary, nil)
            note(s)
            if s == errSecSuccess { return true }
        }
        var q = baseQuery(account, dp: false)
        q[kSecValueData as String] = data
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }

    /// May block on a macOS keychain access prompt (legacy keychain): call off the main thread.
    static func load(account: String) -> Data? {
        if useDP {
            let (s, d) = copy(baseQuery(account, dp: true))
            note(s)
            if let d { return d }
        }
        let (_, legacy) = copy(baseQuery(account, dp: false))
        // One-time move to the data-protection keychain, where later builds are never asked.
        if let legacy, useDP {
            var q = baseQuery(account, dp: true)
            q[kSecValueData as String] = legacy
            q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            let s = SecItemAdd(q as CFDictionary, nil)
            note(s)
            if s == errSecSuccess {
                SecItemDelete(baseQuery(account, dp: false) as CFDictionary)
                appLog.info("keychain: moved \(account, privacy: .public) to the data-protection keychain")
            }
        }
        return legacy
    }

    private static func copy(_ base: [String: Any]) -> (OSStatus, Data?) {
        var q = base
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let s = SecItemCopyMatching(q as CFDictionary, &result)
        return (s, s == errSecSuccess ? result as? Data : nil)
    }

    @discardableResult
    static func delete(account: String) -> Bool {
        var ok = true
        for dp in useDP ? [true, false] : [false] {
            let s = SecItemDelete(baseQuery(account, dp: dp) as CFDictionary)
            note(s)
            if s != errSecSuccess && s != errSecItemNotFound && s != errSecMissingEntitlement { ok = false }
        }
        return ok
    }
}
