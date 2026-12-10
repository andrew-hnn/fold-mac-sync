import XCTest
@testable import FoldSyncCore

final class HidKeyboardTests: XCTestCase {
    func testPlainKeyAndModifiers() {
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [], keys: [0x04])), [0, 0, 0x04, 0, 0, 0, 0, 0])
        // Command and Control both become Ctrl; Option = Alt; Shift = Shift.
        XCTAssertEqual(HidKeyboard.report(mods: [.command], keys: [0x06])[0], 0x01)
        XCTAssertEqual(HidKeyboard.report(mods: [.control], keys: [0x06])[0], 0x01)
        XCTAssertEqual(HidKeyboard.report(mods: [.option, .shift], keys: [0x04])[0], 0x06)
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [], keys: [])), [UInt8](repeating: 0, count: 8))
    }

    func testSixKeysAtMost() {
        let r = HidKeyboard.report(mods: [], keys: [4, 5, 6, 7, 8, 9, 10])
        XCTAssertEqual(r.count, 8)
        XCTAssertEqual([UInt8](r)[2...], [4, 5, 6, 7, 8, 9])
    }

    func testMacTextNavigation() {
        // Command+Left/Right = Home/End without Ctrl; Shift kept for selection.
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [.command], keys: [0x50])), [0, 0, 0x4A, 0, 0, 0, 0, 0])
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [.command, .shift], keys: [0x4F])), [0x02, 0, 0x4D, 0, 0, 0, 0, 0])
        // Command+Up/Down = Ctrl+Home/End.
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [.command], keys: [0x52])), [0x01, 0, 0x4A, 0, 0, 0, 0, 0])
        // Option+arrow / Option+Delete = Ctrl (by word).
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [.option], keys: [0x50])), [0x01, 0, 0x50, 0, 0, 0, 0, 0])
        XCTAssertEqual([UInt8](HidKeyboard.report(mods: [.option], keys: [0x2A])), [0x01, 0, 0x2A, 0, 0, 0, 0, 0])
        // Option+letter is left alone.
        XCTAssertEqual(HidKeyboard.report(mods: [.option], keys: [0x04])[0], 0x04)
    }

    func testMacKeyCodes() {
        XCTAssertEqual(HidKeyboard.usageForMacKey[0x00], 0x04) // A
        XCTAssertEqual(HidKeyboard.usageForMacKey[0x24], 0x28) // Return
        XCTAssertEqual(HidKeyboard.usageForMacKey[0x7B], 0x50) // Left
        XCTAssertTrue(HidKeyboard.isRawKey(0x24))
        XCTAssertTrue(HidKeyboard.isRawKey(0x33)) // Delete
        XCTAssertTrue(HidKeyboard.isRawKey(0x7A)) // F1
        XCTAssertFalse(HidKeyboard.isRawKey(0x00))
        XCTAssertFalse(HidKeyboard.isRawKey(0x31)) // Space goes through the input method
        XCTAssertTrue(HidKeyboard.usageForMacKey.values.allSatisfy { $0 <= HidKeyboard.maxUsage })
    }

    func testAsciiTaps() {
        let taps = HidKeyboard.taps(for: "aB?")!
        XCTAssertEqual(taps.count, 6)
        XCTAssertEqual([UInt8](taps[0]), [0, 0, 0x04, 0, 0, 0, 0, 0])
        XCTAssertEqual([UInt8](taps[1]), [UInt8](repeating: 0, count: 8))
        XCTAssertEqual([UInt8](taps[2]), [0x02, 0, 0x05, 0, 0, 0, 0, 0])
        XCTAssertEqual([UInt8](taps[4]), [0x02, 0, 0x38, 0, 0, 0, 0, 0])
    }

    func testVietnameseIsNotTyped() {
        XCTAssertNil(HidKeyboard.taps(for: "việt"))
        XCTAssertNil(HidKeyboard.taps(for: "đ"))
    }
}
