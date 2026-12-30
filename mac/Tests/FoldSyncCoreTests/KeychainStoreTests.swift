import FoldSyncCore
import Security
import XCTest

final class KeychainStoreTests: XCTestCase {
    private let old = Data([1])
    private let new = Data([2])
    private var items: [Bool: Data] = [:]
    private var entitled = true
    private var updateStatus = errSecSuccess
    private var deleteStatus = errSecSuccess
    private var failures: [OSStatus] = []
    private var deletes: [Bool] = []

    private var store: KeychainStore {
        KeychainStore(add: { dp, data in
            if dp && !self.entitled { return errSecMissingEntitlement }
            if self.items[dp] != nil { return errSecDuplicateItem }
            self.items[dp] = data
            return errSecSuccess
        }, update: { dp, data in
            guard self.items[dp] != nil else { return errSecItemNotFound }
            // Like the login keychain: an update to empty data succeeds and changes nothing.
            if self.updateStatus == errSecSuccess, !data.isEmpty { self.items[dp] = data }
            return self.updateStatus
        }, remove: { dp in
            self.deletes.append(dp)
            if dp && !self.entitled { return errSecMissingEntitlement }
            if !dp && self.deleteStatus != errSecSuccess { return self.deleteStatus }
            return self.items.removeValue(forKey: dp) == nil ? errSecItemNotFound : errSecSuccess
        }, copy: { dp in
            if dp && !self.entitled { return (errSecMissingEntitlement, nil) }
            guard let data = self.items[dp] else { return (errSecItemNotFound, nil) }
            return (errSecSuccess, data)
        }, failure: { _, status in self.failures.append(status) })
    }

    func testRenamedAppUpdatesWithoutDeleting() {
        entitled = false
        items[false] = old
        deleteStatus = errSecInvalidOwnerEdit
        XCTAssertTrue(store.save(new))
        XCTAssertTrue(deletes.isEmpty)
        XCTAssertEqual(store.load(), new)
    }

    func testFreshSave() {
        XCTAssertTrue(store.save(new))
        XCTAssertEqual(items, [true: new])
    }

    func testMissingEntitlementUsesLoginKeychain() {
        entitled = false
        XCTAssertTrue(store.save(new))
        XCTAssertEqual(items, [false: new])
        XCTAssertEqual(store.load(), new)
    }

    func testFailedLegacyUpdateReportsOriginalStatus() {
        entitled = false
        items[false] = old
        updateStatus = errSecAuthFailed
        XCTAssertFalse(store.save(new))
        XCTAssertEqual(store.load(), old)
        XCTAssertEqual(failures, [errSecAuthFailed])
    }

    func testFailedPreferredUpdateDoesNotWriteShadowedValue() {
        items[true] = old
        updateStatus = errSecInteractionNotAllowed
        XCTAssertFalse(store.save(new))
        XCTAssertEqual(items, [true: old])
        XCTAssertEqual(failures, [errSecInteractionNotAllowed])
    }

    func testForgetBlanksUndeletableItem() {
        items[false] = old
        deleteStatus = errSecInvalidOwnerEdit
        XCTAssertTrue(store.delete())
        XCTAssertEqual(items[false], KeychainStore.erased)
        XCTAssertNil(store.load())
        XCTAssertNil(items[true])
    }

    func testEmptyPreferredItemIsAbsent() {
        items = [true: Data(), false: old]
        XCTAssertNil(store.load())
    }

    func testPreferredSaveClearsStaleLegacyValue() {
        items = [true: old, false: old]
        deleteStatus = errSecInvalidOwnerEdit
        XCTAssertTrue(store.save(new))
        XCTAssertEqual(store.load(), new)
        entitled = false
        XCTAssertNil(store.load())
    }
}
