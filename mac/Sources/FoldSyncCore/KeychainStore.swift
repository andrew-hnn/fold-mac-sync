import Foundation
import Security

/// Operations for one account. A true argument selects the data-protection keychain.
package struct KeychainStore {
    /// Stands for "deleted" where macOS refuses the deletion. Not empty: the login keychain reports success for
    /// an update to empty data but keeps the old secret.
    package static let erased = Data([0])

    package var add: (Bool, Data) -> OSStatus
    package var update: (Bool, Data) -> OSStatus
    package var remove: (Bool) -> OSStatus
    package var copy: (Bool) -> (OSStatus, Data?)
    package var failure: (String, OSStatus) -> Void

    package init(add: @escaping (Bool, Data) -> OSStatus, update: @escaping (Bool, Data) -> OSStatus,
                 remove: @escaping (Bool) -> OSStatus, copy: @escaping (Bool) -> (OSStatus, Data?),
                 failure: @escaping (String, OSStatus) -> Void) {
        self.add = add
        self.update = update
        self.remove = remove
        self.copy = copy
        self.failure = failure
    }

    package func save(_ data: Data) -> Bool {
        for dp in [true, false] {
            var status = add(dp, data)
            if status == errSecDuplicateItem { status = update(dp, data) }
            if dp && status == errSecMissingEntitlement { continue }
            // Any other error could leave an older preferred value shadowing a legacy write.
            guard status == errSecSuccess else {
                failure("save", status)
                return false
            }
            if dp { _ = clearLegacy() }
            return true
        }
        return false
    }

    package func load() -> Data? {
        let (status, data) = copy(true)
        if status == errSecSuccess { return Self.present(data) }
        guard status == errSecItemNotFound || status == errSecMissingEntitlement else {
            failure("load", status)
            return nil
        }
        let (legacyStatus, legacy) = copy(false)
        guard legacyStatus == errSecSuccess else {
            if legacyStatus != errSecItemNotFound { failure("load", legacyStatus) }
            return nil
        }
        guard let legacy = Self.present(legacy) else { return nil }
        // Migrate once, without overwriting a newer item added since the read.
        if status == errSecItemNotFound {
            let result = add(true, legacy)
            if result == errSecSuccess { _ = clearLegacy() }
            else if result != errSecMissingEntitlement { failure("migrate", result) }
        }
        return legacy
    }

    package func delete() -> Bool {
        let status = remove(true)
        let ok = status == errSecSuccess || status == errSecItemNotFound || status == errSecMissingEntitlement
        if !ok { failure("delete", status) }
        return clearLegacy() && ok
    }

    private static func present(_ data: Data?) -> Data? {
        guard let data, !data.isEmpty, data != erased else { return nil }
        return data
    }

    private func clearLegacy() -> Bool {
        var status = remove(false)
        if status == errSecInvalidOwnerEdit {
            // After an app rename the login keychain may allow edits but refuse deletion.
            failure("delete", status)
            status = update(false, Self.erased)
        }
        if status == errSecSuccess || status == errSecItemNotFound { return true }
        failure("clear legacy item", status)
        return false
    }
}
