import FoldSyncCore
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

    private static func store(_ account: String) -> KeychainStore {
        func perform(_ dp: Bool, _ operation: () -> OSStatus) -> OSStatus {
            if dp && !useDP { return errSecMissingEntitlement }
            let status = operation()
            if dp { note(status) }
            return status
        }

        return KeychainStore(add: { dp, data in
            var q = baseQuery(account, dp: dp)
            q[kSecValueData as String] = data
            if dp { q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly }
            return perform(dp) { SecItemAdd(q as CFDictionary, nil) }
        }, update: { dp, data in
            let changes = [kSecValueData as String: data]
            return perform(dp) { SecItemUpdate(baseQuery(account, dp: dp) as CFDictionary, changes as CFDictionary) }
        }, remove: { dp in
            perform(dp) { SecItemDelete(baseQuery(account, dp: dp) as CFDictionary) }
        }, copy: { dp in
            var q = baseQuery(account, dp: dp)
            q[kSecReturnData as String] = true
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            var result: CFTypeRef?
            let status = perform(dp) { SecItemCopyMatching(q as CFDictionary, &result) }
            return (status, result as? Data)
        }, failure: { operation, status in
            appLog.error("keychain: \(operation, privacy: .public) failed for \(account, privacy: .public): \(status)")
        })
    }

    @discardableResult
    static func save(_ data: Data, account: String) -> Bool {
        store(account).save(data)
    }

    /// May block on a macOS keychain access prompt (legacy keychain): call off the main thread.
    static func load(account: String) -> Data? {
        store(account).load()
    }

    @discardableResult
    static func delete(account: String) -> Bool {
        store(account).delete()
    }
}
