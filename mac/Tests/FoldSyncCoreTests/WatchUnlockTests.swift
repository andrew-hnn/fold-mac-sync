import CryptoKit
@testable import FoldSyncCore
import XCTest

/// The same vectors as WireTest.kt, made with a third implementation.
final class WatchUnlockTests: XCTestCase {
    private func hex(_ s: String) -> Data {
        let c = Array(s)
        return Data(stride(from: 0, to: c.count, by: 2).map { UInt8(String(c[$0...$0 + 1]), radix: 16)! })
    }
    private lazy var mac = hex("04159612ddb0085edce0abf66a2e0214b222de801b0464dddfeba9468d2e32bddc2f24874d0c6d6d282f3f1b3662c2521b6fbc33755f739ad38fc87280d0718302")
    private lazy var watch = hex("04f52cef6b4bae821ec4acfb542fe2f3ae99c17149add57bdd9e0f9f7fdb5ce6f3cb13ab1d91bf4bf07a8461dd0f2f8fcf5213d1b8b0afb969db40ea17efa7f32a")
    private let macNonce = Data(repeating: 1, count: 32)
    private let watchNonce = Data(repeating: 2, count: 32)
    private lazy var unlock = hex("3045022100affd28ad04a17b108956c8b64313ef5885152a93ecc968ba5d427cdb6ea8778102207744bd1c946cbe72bdeb20286a50f8635ad105ca8204ea95d8d94a7a72686f79")
    private lazy var lock = hex("3046022100bed5d867ea070e4d7ff21c01b9b33ade8a84586a0f94336beafc7707f9c47a0e02210086e75dcc6379e59eb27e99deed83e791cc57dbe6d1f098495255f3569380ff6d")

    func testPairing() {
        XCTAssertEqual(WatchUnlock.commitment(watchKey: watch, macKey: mac, watchNonce: watchNonce),
                       hex("49253a14146a8d77231d5778a6e6ad2bbfcec915e9bb5a6de4068c18efd117ea"))
        XCTAssertEqual(WatchUnlock.code(watchKey: watch, macKey: mac, macNonce: macNonce, watchNonce: watchNonce), "071056")
    }

    func testStatements() {
        func ok(_ s: WatchUnlock.Statement, _ signature: Data, _ nonce: Data) -> Bool {
            WatchUnlock.verify(s, signature: signature, nonce: nonce, macKey: mac, watchKey: watch)
        }
        XCTAssertTrue(ok(.unlock, unlock, macNonce))
        XCTAssertTrue(ok(.lock, lock, macNonce))
        XCTAssertFalse(ok(.unlock, lock, macNonce), "a lock request must not unlock")
        XCTAssertFalse(ok(.unlock, unlock, watchNonce), "an old proof must not unlock")
        XCTAssertFalse(WatchUnlock.verify(.unlock, signature: unlock, nonce: macNonce, macKey: watch, watchKey: watch))
    }

    func testMessagesFitOneWrite() throws {
        let key = P256.Signing.PrivateKey()
        XCTAssertLessThanOrEqual(try WatchUnlock.challenge(nonce: macNonce, key: key).encoded.count, 182)
        XCTAssertEqual(WatchUnlock.Request.pairHello(macKey: mac).encoded.count, 67)
    }

    func testReplies() {
        XCTAssertEqual(WatchUnlock.Reply(Data([0x11]) + unlock), .proof(signature: unlock))
        XCTAssertEqual(WatchUnlock.Reply(Data([0x1F, 7])), .refused(.declined))
        XCTAssertNil(WatchUnlock.Reply(Data()))
        XCTAssertNil(WatchUnlock.Reply(Data([0x02]) + watch))
    }

    func testPolicy() {
        let p = UnlockPolicy()
        XCTAssertTrue(p.mayLook(lockedFor: 600, sinceWake: 1, sinceInput: 600, alreadyTyped: false))
        XCTAssertTrue(p.mayLook(lockedFor: 600, sinceWake: 300, sinceInput: 1, alreadyTyped: false))
        // Locked by hand a moment ago: the shortcut itself isn't someone coming back.
        XCTAssertFalse(p.mayLook(lockedFor: 2, sinceWake: nil, sinceInput: 2, alreadyTyped: false))
        XCTAssertFalse(p.mayLook(lockedFor: 600, sinceWake: 60, sinceInput: 60, alreadyTyped: false))
        XCTAssertFalse(p.mayLook(lockedFor: 13 * 3600, sinceWake: 1, sinceInput: 1, alreadyTyped: false))
        XCTAssertFalse(p.mayLook(lockedFor: nil, sinceWake: 1, sinceInput: 1, alreadyTyped: false))
        XCTAssertFalse(p.mayLook(lockedFor: 600, sinceWake: 1, sinceInput: 1, alreadyTyped: true))
    }

    func testSignalFilter() {
        let t = Date(timeIntervalSince1970: 0)
        var f = SignalFilter()
        XCTAssertNil(f.level(at: t))
        f.add(-50, at: t)
        XCTAssertFalse(f.isNear(-70, at: t), "one strong reading isn't enough")
        f.add(-52, at: t + 1)
        XCTAssertTrue(f.isNear(-70, at: t + 1))

        var far = SignalFilter()
        for (i, rssi) in [-88, -86, -55, -87].enumerated() { far.add(rssi, at: t + Double(i)) }
        XCTAssertEqual(far.level(at: t + 3), -87, "a spike doesn't move the level")
        XCTAssertFalse(far.isNear(-70, at: t + 3))
        XCTAssertNil(far.level(at: t + 20), "old readings don't count")
    }

    func testLeaveDetector() {
        var d = LeaveDetector()
        let t = Date(timeIntervalSince1970: 0)
        XCTAssertFalse(d.sample(rssi: nil, near: -70, at: t))
        XCTAssertFalse(d.sample(rssi: nil, near: -70, at: t + 60), "never near: never locks")
        XCTAssertFalse(d.sample(rssi: -60, near: -70, at: t + 61))
        XCTAssertFalse(d.sample(rssi: -90, near: -70, at: t + 62))
        XCTAssertFalse(d.sample(rssi: -80, near: -70, at: t + 70), "within the margin counts as back")
        XCTAssertFalse(d.sample(rssi: nil, near: -70, at: t + 71))
        XCTAssertTrue(d.sample(rssi: -90, near: -70, at: t + 81))
    }
}
