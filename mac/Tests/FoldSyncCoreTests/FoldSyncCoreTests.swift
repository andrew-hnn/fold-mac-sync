import CryptoKit
import XCTest
@testable import FoldSyncCore

final class CryptoTests: XCTestCase {
    private func hex(_ s: String) -> Data {
        var data = Data()
        var idx = s.startIndex
        while idx < s.endIndex {
            let next = s.index(idx, offsetBy: 2)
            data.append(UInt8(s[idx..<next], radix: 16)!)
            idx = next
        }
        return data
    }

    /// RFC 5869, Appendix A.1 (Test Case 1).
    func testHKDF_RFC5869_TestCase1() {
        let ikm = SymmetricKey(data: hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"))
        let salt = hex("000102030405060708090a0b0c")
        let info = hex("f0f1f2f3f4f5f6f7f8f9")
        let okm = HKDF<SHA256>.deriveKey(inputKeyMaterial: ikm, salt: salt, info: info, outputByteCount: 42)
        let expected = hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
        XCTAssertEqual(okm.withUnsafeBytes { Data($0) }, expected)
    }

    func testSessionKeysDiffer() {
        let keys = SessionKeys(pairKey: Data(repeating: 7, count: 32))
        let a = keys.foldToMac.withUnsafeBytes { Data($0) }
        let b = keys.macToFold.withUnsafeBytes { Data($0) }
        XCTAssertNotEqual(a, b)
        XCTAssertEqual(a.count, 32)
    }

    func testEnvelopeLayoutAndRoundTrip() throws {
        let key = SymmetricKey(size: .bits256)
        let plaintext = Data("hello fold".utf8)
        let env = try Envelope.seal(plaintext, key: key)
        XCTAssertEqual(env.first, 0x01)
        XCTAssertEqual(env.count, 1 + 12 + plaintext.count + 16)
        XCTAssertEqual(try Envelope.open(env, key: key), plaintext)

        // Tampering with the version byte (AAD) or the ciphertext must fail.
        var badVersion = env
        badVersion[badVersion.startIndex] = 0x02
        XCTAssertThrowsError(try Envelope.open(badVersion, key: key))
        var flipped = env
        flipped[flipped.startIndex + 14] ^= 0xFF
        XCTAssertThrowsError(try Envelope.open(flipped, key: key))
        XCTAssertThrowsError(try Envelope.open(env, key: SymmetricKey(size: .bits256)))
        XCTAssertThrowsError(try Envelope.open(Data([1, 2, 3]), key: key))
    }

    func testMessageCodecMacToFoldRoundTrip() throws {
        let pairKey = Data((0..<32).map { UInt8($0) })
        let mac = MessageCodec(pairKey: pairKey, role: .mac)
        let fold = MessageCodec(pairKey: pairKey, role: .fold)
        let msg = try XCTUnwrap(Message.clip(from: "mac-id", text: "héllo 👋 / world"))

        let env = try mac.seal(msg)
        let decoded = try fold.open(env)
        XCTAssertEqual(decoded, msg)
        XCTAssertEqual(decoded.string("text"), "héllo 👋 / world")
        // The Mac cannot open its own direction with its receive key.
        XCTAssertThrowsError(try mac.open(env))

        let hello = Message.hello(from: "fold-id", name: "Galaxy Z Fold6")
        XCTAssertEqual(try mac.open(fold.seal(hello)), hello)
    }

    func testClipSizeLimitAndFreshness() {
        XCTAssertNotNil(Message.clip(from: "a", text: String(repeating: "x", count: 32 * 1024)))
        XCTAssertNil(Message.clip(from: "a", text: String(repeating: "x", count: 32 * 1024 + 1)))
        let now = Date()
        var m = Message.ping(from: "a")
        m.ts = Message.nowMs(now) - 11 * 60 * 1000
        XCTAssertFalse(m.isFresh(now: now))
        m.ts = Message.nowMs(now) - 60 * 1000
        XCTAssertTrue(m.isFresh(now: now))
    }

    func testUnknownTypeDecodes() throws {
        let json = #"{"id":"x","t":"future","ts":1,"from":"f","body":{"a":[1,2.5,true,null,{"b":"c"}]}}"#
        let m = try JSONDecoder().decode(Message.self, from: Data(json.utf8))
        XCTAssertEqual(m.t, "future")
    }
}

final class ChunkTests: XCTestCase {
    func testSplitAndReassemble() throws {
        let envelope = Data((0..<1000).map { UInt8($0 % 251) })
        let chunks = try Chunker.split(envelope, seq: 42, maxWriteLength: 23)
        XCTAssertEqual(chunks.count, 50) // 1000 / (23 - 3)
        XCTAssertTrue(chunks.allSatisfy { $0.count <= 23 && $0[$0.startIndex] == 42 })
        XCTAssertEqual(chunks[0][chunks[0].startIndex + 2], 50)

        var r = Reassembler()
        var result: Data?
        for chunk in chunks.shuffled() {
            XCTAssertNil(result)
            result = r.add(chunk)
        }
        XCTAssertEqual(result, envelope)
        XCTAssertEqual(r.pendingCount, 0)
    }

    func testSingleChunkAndLimits() throws {
        let small = Data([1, 2, 3])
        let chunks = try Chunker.split(small, seq: 255, maxWriteLength: 512)
        XCTAssertEqual(chunks, [Data([255, 0, 1, 1, 2, 3])])
        var r = Reassembler()
        XCTAssertEqual(r.add(chunks[0]), small)

        XCTAssertNoThrow(try Chunker.split(Data(count: 255 * 20), seq: 0, maxWriteLength: 23))
        XCTAssertThrowsError(try Chunker.split(Data(count: 255 * 20 + 1), seq: 0, maxWriteLength: 23))
        XCTAssertThrowsError(try Chunker.split(small, seq: 0, maxWriteLength: 3))
    }

    func testPartialDroppedAfterTimeout() throws {
        let chunks = try Chunker.split(Data(count: 100), seq: 1, maxWriteLength: 23)
        var r = Reassembler()
        let t0 = Date()
        for c in chunks.dropLast() { XCTAssertNil(r.add(c, now: t0)) }
        // Last chunk arrives too late: the partial was dropped, so nothing completes.
        XCTAssertNil(r.add(chunks.last!, now: t0.addingTimeInterval(16)))
    }

    func testSlowMessageThatKeepsComing() throws {
        let envelope = Data((0..<100).map { UInt8($0) })
        var r = Reassembler()
        var result: Data?
        for (i, c) in try Chunker.split(envelope, seq: 1, maxWriteLength: 23).enumerated() {
            result = r.add(c, now: Date(timeIntervalSince1970: Double(i) * 4))
        }
        XCTAssertEqual(result, envelope)
    }

    func testInterleavedSequences() throws {
        let a = Data(repeating: 0xAA, count: 50)
        let b = Data(repeating: 0xBB, count: 50)
        let ca = try Chunker.split(a, seq: 1, maxWriteLength: 23)
        let cb = try Chunker.split(b, seq: 2, maxWriteLength: 23)
        var r = Reassembler()
        var done: [Data] = []
        for (x, y) in zip(ca, cb) {
            if let d = r.add(x) { done.append(d) }
            if let d = r.add(y) { done.append(d) }
        }
        XCTAssertEqual(done, [a, b])
    }
}

final class DedupAndPairingTests: XCTestCase {
    func testRecentIdsEvictsOldest() {
        var ids = RecentIds(capacity: 2)
        XCTAssertTrue(ids.insert("a"))
        XCTAssertFalse(ids.insert("a"))
        XCTAssertTrue(ids.insert("b"))
        XCTAssertTrue(ids.insert("c"))
        XCTAssertTrue(ids.insert("a")) // evicted, so new again
    }

    func testLoopGuard() {
        var g = LoopGuard()
        XCTAssertTrue(g.shouldSend("x"))
        g.didApply("x")
        XCTAssertFalse(g.shouldSend("x"))
        XCTAssertTrue(g.shouldSend("y"))
    }

    func testPairURIRoundTrip() throws {
        let key = Data((0..<32).map { UInt8(255 - $0) })
        let info = PairInfo(macDeviceId: "0f8fad5b-d9cb-469f-a165-70867728950e",
                            name: "Andrew’s MacBook Air & co", pairKey: key)
        let uri = info.uri
        XCTAssertTrue(uri.hasPrefix("foldsync://pair?v=1&id=0f8fad5b-d9cb-469f-a165-70867728950e&name="))
        XCTAssertFalse(uri.hasSuffix("=")) // no base64 padding
        XCTAssertFalse(uri.contains(" "))
        XCTAssertEqual(PairInfo(uri: uri), info)
    }
}

final class NotifTests: XCTestCase {
    func testParseFullNotifFromJSON() throws {
        let png = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3])
        let json = """
        {"id":"x","t":"notif","ts":1,"from":"fold","body":{"key":"0|com.whatsapp|1|null|10123",\
        "pkg":"com.whatsapp","app":"WhatsApp","title":"Anna","text":"Hi 👋","postedAt":1765300000000,\
        "sub":"2 new","conv":true,"icon":"\(png.base64EncodedString())"}}
        """
        let m = try JSONDecoder().decode(Message.self, from: Data(json.utf8))
        let p = try XCTUnwrap(NotifPayload(message: m))
        XCTAssertEqual(p.key, "0|com.whatsapp|1|null|10123")
        XCTAssertEqual(p.pkg, "com.whatsapp")
        XCTAssertEqual(p.app, "WhatsApp")
        XCTAssertEqual(p.title, "Anna")
        XCTAssertEqual(p.text, "Hi 👋")
        XCTAssertEqual(p.postedAt, 1765300000000)
        XCTAssertEqual(p.sub, "2 new")
        XCTAssertTrue(p.conv)
        XCTAssertEqual(p.icon, png)
        XCTAssertEqual(p.displayTitle, "WhatsApp: Anna")
    }

    func testParseMinimalAndInvalid() {
        let minimal = NotifPayload(body: ["key": .string("k")])
        XCTAssertEqual(minimal, NotifPayload(key: "k", pkg: "", app: "", title: "", text: ""))
        XCTAssertNil(NotifPayload(body: ["title": .string("no key")]))
        XCTAssertNil(NotifPayload(body: ["key": .string("")]))
        // Wrong type is rejected.
        XCTAssertNil(NotifPayload(message: Message(t: MessageType.clip, from: "f", body: ["key": .string("k")])))
        // Bad base64 icon is dropped, the rest still parses.
        let p = NotifPayload(body: ["key": .string("k"), "icon": .string("***"), "sub": .string("")])
        XCTAssertNotNil(p)
        XCTAssertNil(p?.icon)
        XCTAssertNil(p?.sub)
    }

    func testBuildRoundTripsThroughCodec() throws {
        let pairKey = Data(repeating: 9, count: 32)
        let fold = MessageCodec(pairKey: pairKey, role: .fold)
        let mac = MessageCodec(pairKey: pairKey, role: .mac)
        let payload = NotifPayload(key: "k1", pkg: "com.example", app: "Example", title: "T", text: "body",
                                   postedAt: 42, sub: nil, conv: false, icon: Data([1, 2, 3]))
        let msg = Message.notif(from: "fold", payload)
        XCTAssertEqual(msg.t, "notif")
        XCTAssertNil(msg.body["conv"])
        XCTAssertNil(msg.body["sub"])
        XCTAssertEqual(msg.string("icon"), "AQID")
        let decoded = try mac.open(fold.seal(msg))
        XCTAssertEqual(NotifPayload(message: decoded), payload)
    }

    func testReplyFlag() throws {
        let p = try XCTUnwrap(NotifPayload(body: ["key": .string("k"), "reply": .bool(true)]))
        XCTAssertTrue(p.reply)
        XCTAssertEqual(p.body["reply"], .bool(true))
        XCTAssertFalse(try XCTUnwrap(NotifPayload(body: ["key": .string("k")])).reply)
        XCTAssertFalse(try XCTUnwrap(NotifPayload(body: ["key": .string("k"), "reply": .string("yes")])).reply)
        XCTAssertNil(NotifPayload(key: "k", pkg: "p", app: "", title: "", text: "").body["reply"])

        let json = #"{"id":"x","t":"notif","ts":1,"from":"fold","body":{"key":"k","reply":true,"conv":true}}"#
        let m = try JSONDecoder().decode(Message.self, from: Data(json.utf8))
        let parsed = try XCTUnwrap(NotifPayload(message: m))
        XCTAssertTrue(parsed.reply)
        XCTAssertTrue(parsed.conv)
    }

    func testNotifReplyBuildAndParse() throws {
        let m = try XCTUnwrap(Message.notifReply(from: "mac", key: "0|com.whatsapp|1|null|2", text: "on my way"))
        XCTAssertEqual(m.t, "notif_reply")
        XCTAssertEqual(m.body, ["key": .string("0|com.whatsapp|1|null|2"), "text": .string("on my way")])

        let data = try JSONEncoder().encode(m)
        let back = try JSONDecoder().decode(Message.self, from: data)
        XCTAssertEqual(back.notifReply?.key, "0|com.whatsapp|1|null|2")
        XCTAssertEqual(back.notifReply?.text, "on my way")

        let pairKey = Data(repeating: 5, count: 32)
        let sealed = try MessageCodec(pairKey: pairKey, role: .mac).seal(m)
        let opened = try MessageCodec(pairKey: pairKey, role: .fold).open(sealed)
        XCTAssertEqual(opened.notifReply?.text, "on my way")

        XCTAssertNil(Message.notifReply(from: "mac", key: "", text: "hi"))
        XCTAssertNil(Message.notifReply(from: "mac", key: "k", text: " \n "))
        let long = try XCTUnwrap(Message.notifReply(from: "mac", key: "k", text: String(repeating: "é", count: 5000)))
        XCTAssertEqual(long.string("text")?.count, Message.notifReplyMaxChars)

        XCTAssertNil(Message(t: MessageType.notifReply, from: "f", body: ["text": .string("hi")]).notifReply)
        XCTAssertNil(Message(t: MessageType.notifDismiss, from: "f",
                             body: ["key": .string("k"), "text": .string("hi")]).notifReply)
    }

    func testNotifDismissBuildAndParse() throws {
        let m = Message.notifDismiss(from: "mac", key: "0|pkg|7|tag|1")
        XCTAssertEqual(m.t, "notif_dismiss")
        XCTAssertEqual(m.body, ["key": .string("0|pkg|7|tag|1")])
        XCTAssertEqual(m.notifDismissKey, "0|pkg|7|tag|1")

        let data = try JSONEncoder().encode(m)
        let back = try JSONDecoder().decode(Message.self, from: data)
        XCTAssertEqual(back.notifDismissKey, "0|pkg|7|tag|1")

        XCTAssertNil(Message(t: MessageType.notifDismiss, from: "f", body: [:]).notifDismissKey)
        XCTAssertNil(Message(t: MessageType.notif, from: "f", body: ["key": .string("k")]).notifDismissKey)
    }

    func testDisplayTitleFallbacks() {
        XCTAssertEqual(NotifPayload(key: "k", pkg: "p", app: "App", title: "", text: "").displayTitle, "App")
        XCTAssertEqual(NotifPayload(key: "k", pkg: "p", app: "", title: "Title", text: "").displayTitle, "Title")
        XCTAssertEqual(NotifPayload(key: "k", pkg: "p", app: "", title: "", text: "").displayTitle, "p")
    }

    func testIconFileName() {
        XCTAssertEqual(NotifPayload.iconFileName(pkg: "com.whatsapp"), "com.whatsapp.png")
        XCTAssertEqual(NotifPayload.iconFileName(pkg: "../../etc/x"), "_._.._etc_x.png")
        XCTAssertEqual(NotifPayload.iconFileName(pkg: ".."), "_..png")
        XCTAssertNil(NotifPayload.iconFileName(pkg: ""))
    }
}

final class CallTests: XCTestCase {
    private func decode(_ json: String) throws -> Message {
        try JSONDecoder().decode(Message.self, from: Data(json.utf8))
    }

    func testParseRingingFromJSON() throws {
        let m = try decode("""
        {"id":"x","t":"call","ts":1,"from":"fold","body":{"id":"c1","state":"ringing",\
        "number":"+15551234","name":"Anna","dir":"in"}}
        """)
        let c = try XCTUnwrap(CallInfo(message: m))
        XCTAssertEqual(c, CallInfo(id: "c1", state: .ringing, number: "+15551234", name: "Anna", dir: .incoming))
        XCTAssertEqual(c.displayName, "Anna")
    }

    func testParseNullNameAndOutgoing() throws {
        let m = try decode("""
        {"id":"x","t":"call","ts":1,"from":"fold","body":{"id":"c2","state":"active","number":"999","name":null,"dir":"out"}}
        """)
        let c = try XCTUnwrap(CallInfo(message: m))
        XCTAssertNil(c.name)
        XCTAssertEqual(c.dir, .outgoing)
        XCTAssertEqual(c.state, .active)
        XCTAssertEqual(c.displayName, "999")
    }

    func testParseDefaultsAndInvalid() {
        let minimal = CallInfo(body: ["id": .string("c"), "state": .string("ended")])
        XCTAssertEqual(minimal, CallInfo(id: "c", state: .ended, number: "", name: nil, dir: .incoming))
        XCTAssertEqual(minimal?.displayName, "Unknown caller")
        XCTAssertNil(CallInfo(body: ["state": .string("ringing")]))
        XCTAssertNil(CallInfo(body: ["id": .string(""), "state": .string("ringing")]))
        XCTAssertNil(CallInfo(body: ["id": .string("c"), "state": .string("held")]))
        XCTAssertNil(CallInfo(body: ["id": .string("c"), "state": .string("ringing"), "name": .string(" ")])?.name)
        XCTAssertNil(CallInfo(message: Message(t: MessageType.notif, from: "f",
                                               body: ["id": .string("c"), "state": .string("ringing")])))
    }

    func testCallRoundTripsThroughCodec() throws {
        let pairKey = Data(repeating: 7, count: 32)
        let fold = MessageCodec(pairKey: pairKey, role: .fold)
        let mac = MessageCodec(pairKey: pairKey, role: .mac)
        let info = CallInfo(id: "c3", state: .ringing, number: "1", name: nil, dir: .incoming)
        let msg = Message.call(from: "fold", info)
        XCTAssertEqual(msg.body["name"], JSONValue.null)
        XCTAssertEqual(CallInfo(message: try mac.open(fold.seal(msg))), info)
    }

    func testCallActionBuildAndParse() throws {
        let msg = try XCTUnwrap(Message.callAction(from: "mac", id: "c1", action: .answer))
        XCTAssertEqual(msg.t, "call_action")
        XCTAssertEqual(msg.string("id"), "c1")
        XCTAssertEqual(msg.string("action"), "answer")
        let parsed = try XCTUnwrap(msg.callAction)
        XCTAssertEqual(parsed.id, "c1")
        XCTAssertEqual(parsed.action, .answer)
        XCTAssertEqual(Message.callAction(from: "mac", id: "c1", action: .hangup)?.string("action"), "hangup")
        XCTAssertEqual(Message.callAction(from: "mac", id: "c1", action: .decline)?.string("action"), "decline")
        XCTAssertNil(Message.callAction(from: "mac", id: "", action: .answer))
        XCTAssertNil(Message(t: MessageType.callAction, from: "f",
                             body: ["id": .string("c1"), "action": .string("mute")]).callAction)
        XCTAssertNil(Message(t: MessageType.call, from: "f",
                             body: ["id": .string("c1"), "action": .string("answer")]).callAction)
    }

    func testNotificationIds() {
        XCTAssertEqual(CallInfo.notificationId("c1"), "call:c1")
        XCTAssertEqual(CallInfo.callId(fromNotificationId: "call:c1"), "c1")
        XCTAssertNil(CallInfo.callId(fromNotificationId: "call:"))
        XCTAssertNil(CallInfo.callId(fromNotificationId: "0|com.whatsapp|1|null|10123"))
    }
}

final class HotspotTests: XCTestCase {
    private func decode(_ json: String) throws -> Message {
        try JSONDecoder().decode(Message.self, from: Data(json.utf8))
    }

    /// The exact JSON the Fold (org.json) sends.
    func testParseFoldStateOn() throws {
        let msg = try decode(#"{"id":"m1","t":"hotspot_state","ts":1,"from":"fold","body":{"on":true,"ssid":"Galaxy Fold","pass":"p4ss word","error":null}}"#)
        let s = try XCTUnwrap(HotspotState(message: msg))
        XCTAssertTrue(s.on)
        XCTAssertEqual(s.ssid, "Galaxy Fold")
        XCTAssertEqual(s.pass, "p4ss word")
        XCTAssertNil(s.error)
    }

    func testParseFoldStateOffWithError() throws {
        let msg = try decode(#"{"id":"m2","t":"hotspot_state","ts":1,"from":"fold","body":{"on":false,"ssid":"","error":"Shizuku is not running on the phone"}}"#)
        let s = try XCTUnwrap(HotspotState(message: msg))
        XCTAssertFalse(s.on)
        XCTAssertEqual(s.pass, "")
        XCTAssertEqual(s.error, "Shizuku is not running on the phone")
    }

    func testParseIgnoresPassWhenOffAndRejectsBadBodies() throws {
        let s = try XCTUnwrap(HotspotState(body: ["on": .bool(false), "ssid": .string("x"), "pass": .string("secret")]))
        XCTAssertEqual(s, HotspotState(on: false))
        XCTAssertNil(HotspotState(body: ["on": .string("true")]))
        XCTAssertNil(HotspotState(body: ["ssid": .string("x")]))
        XCTAssertNil(HotspotState(body: ["on": .int(1)]))
        XCTAssertNil(HotspotState(message: Message(t: MessageType.hotspot, from: "f", body: ["on": .bool(true)])))
        // Blank error counts as none.
        XCTAssertNil(HotspotState(body: ["on": .bool(true), "error": .string(" ")])?.error)
    }

    func testStateBodyOmitsPassWhenOff() {
        XCTAssertNil(HotspotState(on: false, ssid: "s", pass: "secret").body["pass"])
        XCTAssertEqual(HotspotState(on: false, ssid: "s").body["ssid"], .string(""))
        XCTAssertEqual(HotspotState(on: true, ssid: "s", pass: "pw").body["pass"], .string("pw"))
        XCTAssertEqual(HotspotState(on: true).body["error"], JSONValue.null)
        // An older Fold sends no "by": the Mac asked for it.
        XCTAssertEqual(HotspotState(body: ["on": .bool(true)])?.byPhone, false)
        XCTAssertEqual(HotspotState(body: ["on": .bool(true), "by": .string("phone")])?.byPhone, true)
        XCTAssertEqual(HotspotState(body: ["on": .bool(false), "by": .string("phone")])?.byPhone, false)
    }

    func testHotspotRequestRoundTripsThroughCodec() throws {
        let pairKey = Data(repeating: 9, count: 32)
        let fold = MessageCodec(pairKey: pairKey, role: .fold)
        let mac = MessageCodec(pairKey: pairKey, role: .mac)
        let on = Message.hotspot(from: "mac", on: true)
        XCTAssertEqual(on.t, "hotspot")
        XCTAssertEqual(try fold.open(mac.seal(on)).hotspotRequest, true)
        XCTAssertEqual(Message.hotspot(from: "mac", on: false).hotspotRequest, false)
        XCTAssertNil(Message(t: MessageType.hotspot, from: "m", body: ["on": .string("yes")]).hotspotRequest)
        let state = HotspotState(on: true, ssid: "Fold", pass: "pw")
        XCTAssertEqual(HotspotState(message: try mac.open(fold.seal(Message.hotspotState(from: "fold", state)))), state)
    }

    func testURLCommands() throws {
        func cmd(_ s: String) -> HotspotURLCommand? { HotspotURLCommand(url: URL(string: s)!) }
        XCTAssertEqual(cmd("foldsync://hotspot/toggle"), .toggle)
        XCTAssertEqual(cmd("foldsync://hotspot"), .toggle)
        XCTAssertEqual(cmd("FOLDSYNC://hotspot/ON"), .on)
        XCTAssertEqual(cmd("foldsync://hotspot/off"), .off)
        XCTAssertNil(cmd("foldsync://hotspot/explode"))
        XCTAssertNil(cmd("foldsync://pair?v=1"))
        XCTAssertNil(cmd("https://hotspot/toggle"))
        XCTAssertNil(cmd("foldsync://hotspot/toggle/extra"))
        XCTAssertTrue(HotspotURLCommand.toggle.resolve(current: false))
        XCTAssertFalse(HotspotURLCommand.toggle.resolve(current: true))
        XCTAssertTrue(HotspotURLCommand.on.resolve(current: true))
        XCTAssertFalse(HotspotURLCommand.off.resolve(current: false))
    }

    func testDisplayURLCommands() throws {
        func cmd(_ s: String) -> DisplayURLCommand? { DisplayURLCommand(url: URL(string: s)!) }
        XCTAssertEqual(cmd("foldsync://display/toggle"), .toggle)
        XCTAssertEqual(cmd("foldsync://display"), .toggle)
        XCTAssertEqual(cmd("foldsync://display/ON"), .on)
        XCTAssertEqual(cmd("foldsync://display/off"), .off)
        XCTAssertNil(cmd("foldsync://display/mirror"))
        XCTAssertNil(cmd("foldsync://hotspot/toggle"))
        XCTAssertNil(cmd("foldsync://display/on/extra"))
        XCTAssertTrue(DisplayURLCommand.toggle.resolve(current: false))
        XCTAssertFalse(DisplayURLCommand.toggle.resolve(current: true))
    }
}

final class AudioFrameTests: XCTestCase {
    private func hex(_ s: String) -> Data {
        var data = Data()
        var idx = s.startIndex
        while idx < s.endIndex {
            let next = s.index(idx, offsetBy: 2)
            data.append(UInt8(s[idx..<next], radix: 16)!)
            idx = next
        }
        return data
    }

    private var keys: SessionKeys { SessionKeys(pairKey: Data((0..<32).map { UInt8($0) })) }

    /// Shared with the Android tests (AudioFramesTest.vector_pcmFrame).
    func testVector() throws {
        let nonce = try AES.GCM.Nonce(data: Data((0..<12).map { UInt8($0) }))
        let frame = try AudioFrame.encode(type: AudioFrame.Kind.pcm.rawValue, payload: hex("1000f0ff"),
                                          key: keys.foldToMac, nonce: nonce)
        XCTAssertEqual(frame, hex("0000002201000102030405060708090a0b29dc20e921d9a9e29e096f5a7e33161a199a06c7b9"))
        var reader = AudioFrameReader()
        reader.append(frame)
        let env = try XCTUnwrap(try reader.next())
        let opened = try AudioFrame.open(env, key: keys.foldToMac)
        XCTAssertEqual(opened.type, 1)
        XCTAssertEqual(AudioFrame.pcmSamples(opened.payload), [16, -16])
    }

    func testReaderHandlesSplitAndJoinedFrames() throws {
        let k = keys.macToFold
        var stream = Data()
        stream.append(try AudioFrame.encode(type: AudioFrame.Kind.start.rawValue, payload: Data("call-1".utf8), key: k))
        stream.append(try AudioFrame.encode(type: AudioFrame.Kind.pcm.rawValue, payload: Data(count: 640), key: k))
        stream.append(try AudioFrame.encode(type: AudioFrame.Kind.end.rawValue, key: k))
        var reader = AudioFrameReader()
        var got: [(UInt8, Data)] = []
        // Feed 7 bytes at a time.
        var i = stream.startIndex
        while i < stream.endIndex {
            let j = min(i + 7, stream.endIndex)
            reader.append(stream[i..<j])
            while let env = try reader.next() {
                let f = try AudioFrame.open(env, key: k)
                got.append((f.type, f.payload))
            }
            i = j
        }
        XCTAssertEqual(got.map { $0.0 }, [3, 1, 2])
        XCTAssertEqual(String(data: got[0].1, encoding: .utf8), "call-1")
        XCTAssertEqual(got[1].1.count, 640)
        XCTAssertEqual(got[2].1.count, 0)
        XCTAssertNil(try reader.next())
    }

    func testWrongKeyAndBadLength() throws {
        let f = try AudioFrame.encode(type: 1, payload: Data([1, 2]), key: keys.foldToMac)
        XCTAssertThrowsError(try AudioFrame.open(Data(f.dropFirst(4)), key: keys.macToFold))
        var reader = AudioFrameReader()
        reader.append(Data([0x00, 0x01, 0x00, 0x00, 0x01]))
        XCTAssertThrowsError(try reader.next())
        var zero = AudioFrameReader()
        zero.append(Data([0, 0, 0, 0]))
        XCTAssertThrowsError(try zero.next())
    }

    func testPCMHelpers() {
        let s: [Int16] = [1, -1, 0x1234, Int16.min]
        let b = AudioFrame.pcmBytes(s)
        XCTAssertEqual(b, hex("0100ffff34120080"))
        XCTAssertEqual(AudioFrame.pcmSamples(b), s)
        XCTAssertEqual(AudioFrame.rms([]), 0)
        XCTAssertEqual(AudioFrame.rms([1000, -1000, 1000, -1000]), 1000)
        var framer = PCMFramer()
        XCTAssertEqual(framer.push([Int16](repeating: 1, count: 300)).count, 0)
        let frames = framer.push([Int16](repeating: 2, count: 700))
        XCTAssertEqual(frames.count, 3)
        XCTAssertTrue(frames.allSatisfy { $0.count == 320 })
        XCTAssertEqual(framer.push([]).count, 0)
    }

    func testOfferRoundTrip() throws {
        let offer = AudioOffer(addrs: ["192.168.1.20", "10.0.0.5"], port: 50123, call: "abc", mic: true)
        let pairKey = Data(repeating: 3, count: 32)
        let mac = MessageCodec(pairKey: pairKey, role: .mac)
        let fold = MessageCodec(pairKey: pairKey, role: .fold)
        let msg = Message.audioOffer(from: "mac", offer)
        XCTAssertEqual(msg.t, "audio_offer")
        XCTAssertEqual(AudioOffer(message: try fold.open(mac.seal(msg))), offer)
        let bad = Message(t: MessageType.audioOffer, from: "m", body: [
            "addrs": .array([.string("fe80::1"), .string("300.1.1.1")]), "port": .int(1), "call": .string("x"),
        ])
        XCTAssertNil(AudioOffer(message: bad))
        XCTAssertTrue(AudioOffer.isIPv4("10.0.0.1"))
        XCTAssertFalse(AudioOffer.isIPv4("10.0.0"))
        XCTAssertFalse(AudioOffer.isIPv4("a.b.c.d"))
    }
}

final class CallAudioRouteTests: XCTestCase {
    func testOnlyCallsAnsweredOrMovedToMacAreOffered() {
        var r = CallAudioRoute()
        // Answered on the Fold: never offered.
        XCTAssertFalse(r.shouldOffer(callId: "a", active: true, enabled: true, streaming: false))
        r.answeredOnMac("b")
        XCTAssertFalse(r.shouldOffer(callId: "b", active: false, enabled: true, streaming: false)) // still ringing
        XCTAssertTrue(r.shouldOffer(callId: "b", active: true, enabled: true, streaming: false))
        XCTAssertFalse(r.shouldOffer(callId: "b", active: true, enabled: true, streaming: true))
        XCTAssertFalse(r.shouldOffer(callId: "b", active: true, enabled: false, streaming: false))
        r.moveToMac("a")
        XCTAssertTrue(r.shouldOffer(callId: "a", active: true, enabled: true, streaming: false))
    }

    func testMoveToFoldAndEndStopOffers() {
        var r = CallAudioRoute()
        r.answeredOnMac("a")
        r.moveToFold("a")
        XCTAssertFalse(r.shouldOffer(callId: "a", active: true, enabled: true, streaming: false))
        r.moveToMac("a")
        r.ended("a")
        XCTAssertFalse(r.wantsMac("a"))
        r.moveToMac("b")
        r.clear()
        XCTAssertTrue(r.macCalls.isEmpty)
    }

    // MARK: Live activities (v7)

    func testLiveCountdownParses() throws {
        let json = ##"{"id":"x","t":"live","ts":1,"from":"fold","body":{"key":"0|clock|0|null|1","app":"Clock","title":"Timer","status":"15 m / 14:36","clock":"down","clockAt":2000,"clockFrom":1000,"color":"#998E8E","actions":["Cancel","Pause","x","y"]}}"##
        let msg = try JSONDecoder().decode(Message.self, from: Data(json.utf8))
        guard case .update(let p)? = LivePayload.event(from: msg) else { return XCTFail("no update") }
        XCTAssertEqual(p.clock, .down(until: Date(timeIntervalSince1970: 2), from: Date(timeIntervalSince1970: 1)))
        XCTAssertEqual(p.actions, ["Cancel", "Pause", "x"])
        XCTAssertEqual(p.remainingFraction(at: Date(timeIntervalSince1970: 1.5)) ?? -1, 0.5, accuracy: 1e-9)
        XCTAssertEqual(p.headline, "Timer")
        XCTAssertNotNil(p.rgb)
    }

    func testLiveEndedAndPaused() throws {
        let end = try JSONDecoder().decode(Message.self, from: Data(#"{"id":"x","t":"live","ts":1,"from":"f","body":{"key":"k","ended":true}}"#.utf8))
        XCTAssertEqual(LivePayload.event(from: end), .ended(key: "k"))
        let paused = try JSONDecoder().decode(Message.self, from: Data(#"{"id":"x","t":"live","ts":1,"from":"f","body":{"key":"k","clock":"paused","clockText":"09:41","progress":0.4,"color":"bad"}}"#.utf8))
        guard case .update(let p)? = LivePayload.event(from: paused) else { return XCTFail("no update") }
        XCTAssertEqual(p.clock, .paused(text: "09:41"))
        XCTAssertEqual(p.progress, 0.4)
        XCTAssertNil(p.color)
        let noKey = try JSONDecoder().decode(Message.self, from: Data(#"{"id":"x","t":"live","ts":1,"from":"f","body":{}}"#.utf8))
        XCTAssertNil(LivePayload.event(from: noKey))
    }

    func testLiveRichFieldsParse() throws {
        let json = ##"{"id":"y","t":"live","from":"f","ts":1,"body":{"key":"k","pkg":"org.nsh07.pomodoro","app":"Tomato","title":"Focus","status":"","sub":"Pomodoro","text":"Up next: Short break (05:00)","chip":"24m","whenAt":1700000000000,"progress":0.1,"segments":[{"f":0.4,"color":"#3D8BFF"},{"f":0.6},{"f":"x"}],"points":[{"f":2,"color":"#FF0000"}],"styled":false,"metrics":[{"label":"Left","text":"","clock":"down","at":1700000060000},{"label":"Steps","text":"1,204","unit":"steps"},{"label":"","text":""}],"critical":1,"icon":"AAE="}}"##
        let msg = try JSONDecoder().decode(Message.self, from: Data(json.utf8))
        guard case .update(let p)? = LivePayload.event(from: msg) else { return XCTFail("not an update") }
        XCTAssertEqual(p.sub, "Pomodoro")
        XCTAssertEqual(p.detail, "Up next: Short break (05:00)")
        XCTAssertEqual(p.chip, "24m")
        XCTAssertEqual(p.whenAt, Date(timeIntervalSince1970: 1_700_000_000))
        XCTAssertEqual(p.segments, [.init(f: 0.4, color: "#3D8BFF"), .init(f: 0.6)])
        XCTAssertEqual(p.points, [.init(f: 1, color: "#FF0000")]) // clamped
        XCTAssertFalse(p.styledByProgress)
        XCTAssertEqual(p.metrics.count, 2) // the empty one is dropped
        XCTAssertEqual(p.metrics[0].clock, "down")
        XCTAssertEqual(p.metrics[1].unit, "steps")
        XCTAssertEqual(p.critical, 1)
        XCTAssertEqual(p.icon, Data([0, 1]))
        // Older Folds: no rich fields, detail falls back to status.
        let old = LivePayload(body: ["key": .string("k"), "status": .string("15 m / 14:36")])!
        XCTAssertEqual(old.detail, "15 m / 14:36")
        XCTAssertTrue(old.segments.isEmpty && old.styledByProgress && old.metrics.isEmpty)
    }

    func testLiveActionURLRoundTrip() throws {
        let a = LiveActionURL(key: "0|com.sec.android.app.clockpackage|0|null|10123", index: 1)
        XCTAssertEqual(LiveActionURL(url: a.url), a)
        XCTAssertNil(LiveActionURL(url: URL(string: "foldsync://live/action?key=k&i=5")!))
        XCTAssertNil(LiveActionURL(url: URL(string: "foldsync://hotspot/on")!))
        let m = try XCTUnwrap(Message.liveAction(from: "mac", key: "k", index: 2))
        XCTAssertEqual(m.t, "live_action")
        XCTAssertEqual(m.body["i"], .int(2))
        XCTAssertNil(Message.liveAction(from: "mac", key: "", index: 0))
    }
}
