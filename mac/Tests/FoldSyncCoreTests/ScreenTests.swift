import CryptoKit
import XCTest
@testable import FoldSyncCore

final class ScreenTests: XCTestCase {
    private let pairKey = Data((0..<32).map { UInt8($0) })
    private let salt = Data((0..<16).map { UInt8(0xA0 + $0) })

    private func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }
    private func hex(_ k: SymmetricKey) -> String { k.withUnsafeBytes { hex(Data($0)) } }

    // Same vectors as the Android ScreenProtoTest (from Python `cryptography`).
    func testSessionKeys() {
        let keys = SessionKeys(pairKey: pairKey)
        XCTAssertEqual(hex(ScreenProto.sessionKey(directionKey: keys.foldToMac, salt: salt)),
                       "e9968b4661989b2de5c142d1730e4b4265cb38afecf963bb2c88252fd65c96cb")
        XCTAssertEqual(hex(ScreenProto.sessionKey(directionKey: keys.macToFold, salt: salt)),
                       "2fea6f2eee492477560e59aa404dd8e8e6b787bd13c96b779ec6de7ad98f48be")
    }

    func testCounterNonceVectors() throws {
        let k = ScreenProto.sessionKey(directionKey: SessionKeys(pairKey: pairKey).foldToMac, salt: salt)
        let c = CounterCipher(key: k)
        let plain = Data([0x30]) + Data("hi".utf8)
        XCTAssertEqual(hex(try c.seal(plain)), "9a1d0e99609e45472772eb69fb84db7d29e5f3")
        XCTAssertEqual(hex(try c.seal(plain)), "13e59e24e32802b2df618f0b362c55b32badef")

        let r = CounterCipher(key: k)
        XCTAssertEqual(try r.open(Data(hexString: "9a1d0e99609e45472772eb69fb84db7d29e5f3")), plain)
        // Replaying frame 0 as frame 1 fails.
        XCTAssertThrowsError(try r.open(Data(hexString: "9a1d0e99609e45472772eb69fb84db7d29e5f3")))
    }

    func testPayloads() {
        let t = TouchEvent(action: .move, x: 0.25, y: 0.75)
        XCTAssertEqual(TouchEvent(payload: t.payload), t)
        let s = ScrollEvent(x: 0.5, y: 0.5, dx: -1, dy: 2.5)
        XCTAssertEqual(ScrollEvent(payload: s.payload), s)
        let cfg = VideoConfig(width: 2176, height: 1812, csd: Data([0, 0, 0, 1, 0x67]))
        XCTAssertEqual(VideoConfig(payload: cfg.payload), cfg)
        let f = VideoFrame(key: true, ptsUs: 123_456_789, annexB: Data([0, 0, 1, 0x65, 1]))
        let g = VideoFrame(payload: f.payload)!
        XCTAssertTrue(g.key); XCTAssertEqual(g.ptsUs, 123_456_789); XCTAssertEqual(g.annexB, f.annexB)
    }

    func testPenPayloadFromAndroid() {
        let payload = Data(hexString: "02003e8000003f400000013f0000003f000000bf000000")
        let pen = TouchEvent.Pen(tool: .pen, pressure: 0.5, tilt: 0.5, orientation: -0.5)
        let contact = TouchEvent(action: .move, x: 0.25, y: 0.75, pen: pen)
        XCTAssertEqual(TouchEvent(payload: payload), contact)
        XCTAssertEqual(contact.payload, payload)
        XCTAssertEqual(TouchEvent(payload: Data(payload.prefix(10))),
                       TouchEvent(action: .move, x: 0.25, y: 0.75))
        XCTAssertNil(TouchEvent(payload: Data(payload.dropLast())))
    }

    func testAnnexBAvccRoundTrip() {
        let sps = Data([0x67, 1, 2]), pps = Data([0x68, 3]), idr = Data([0x65, 9, 9, 9])
        let annexB = H264.annexB(parameterSets: [sps, pps]) + Data([0, 0, 1]) + idr
        XCTAssertEqual(H264.nalUnits(annexB: annexB), [sps, pps, idr])
        let avcc = H264.avcc(fromAnnexB: annexB) // drops SPS/PPS
        XCTAssertEqual(avcc, Data([0, 0, 0, 4]) + idr)
        XCTAssertEqual(H264.annexB(fromAVCC: avcc), Data([0, 0, 0, 1]) + idr)
    }
}

private extension Data {
    init(hexString: String) {
        var d = Data()
        var i = hexString.startIndex
        while i < hexString.endIndex {
            let j = hexString.index(i, offsetBy: 2)
            d.append(UInt8(hexString[i..<j], radix: 16)!)
            i = j
        }
        self = d
    }
}
