import AVFoundation
import CryptoKit
import Darwin
import FoldSyncCore
import Foundation
import Network
import os

private let caLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "callaudio")

/// "Hear calls on Mac" (protocol v5): a TCP listener on an ephemeral port (no Bonjour), opened while FoldSync
/// runs. For an active call the Mac sends `audio_offer` over BLE; the Fold connects, sends the far end's voice
/// (PCM16 16 kHz mono, sealed with kFoldToMac) and, with "Use Mac mic in calls", receives the Mac's mic
/// (sealed with kMacToFold). Logs carry counts and levels only, never audio, numbers or addresses.
///
/// Public methods: main thread. Networking and audio run on `queue`.
final class CallAudio {
    enum Status: Equatable {
        case off
        case idle
        case waiting
        case streaming
        case failed(String)
    }

    /// Main thread.
    var onStatus: ((Status) -> Void)?

    private let queue = DispatchQueue(label: "io.github.andrewhnn.foldsync.callaudio")
    private var listener: NWListener?
    private var port: UInt16?

    // queue state
    private var keys: SessionKeys?
    private var expectedCall: String?
    private var micEnabled = false
    private var session: Session?

    // MARK: Main-thread API

    func configure(pairKey: Data?) {
        let k = pairKey.map { SessionKeys(pairKey: $0) }
        queue.async { self.keys = k }
    }

    /// Opens the listener if needed. Calls back with the port (nil if it could not open).
    func ensureListening(_ done: @escaping (UInt16?) -> Void) {
        if let port, listener != nil { done(port); return }
        pendingDone.append(done)
        if listener != nil { return } // starting
        do {
            let params = NWParameters.tcp
            params.includePeerToPeer = false
            let l = try NWListener(using: params, on: .any)
            l.stateUpdateHandler = { [weak self] state in
                DispatchQueue.main.async { self?.listenerState(state) }
            }
            l.newConnectionHandler = { [weak self] conn in self?.accept(conn) }
            listener = l
            l.start(queue: queue)
        } catch {
            caLog.error("listener failed: \(String(describing: error), privacy: .public)")
            flushDone(nil)
        }
    }

    private func flushDone(_ port: UInt16?) {
        let all = pendingDone
        pendingDone.removeAll()
        for d in all { d(port) }
    }

    private var pendingDone: [(UInt16?) -> Void] = []

    private func listenerState(_ state: NWListener.State) {
        switch state {
        case .ready:
            port = listener?.port?.rawValue
            caLog.info("listening (ephemeral port)")
            flushDone(port)
        case .failed(let err):
            caLog.error("listener failed: \(String(describing: err), privacy: .public)")
            listener?.cancel()
            listener = nil
            port = nil
            flushDone(nil)
        default:
            break
        }
    }

    /// Expect the Fold to connect for `call` (an offer was sent). `mic`: send the Mac mic.
    func expect(call: String, mic: Bool) {
        queue.async {
            if self.session?.callId == call { self.session?.setMic(mic); return }
            self.expectedCall = call
            self.micEnabled = mic
        }
        onStatus?(.waiting)
    }

    /// The call ended or the user turned the feature off.
    func stop(reason: String) {
        queue.async {
            self.expectedCall = nil
            self.session?.close(reason: reason)
            self.session = nil
        }
        onStatus?(.idle)
    }

    func shutdown() {
        stop(reason: "shutdown")
        listener?.cancel()
        listener = nil
        port = nil
        onStatus?(.off)
    }

    /// Non-loopback IPv4 addresses of interfaces that are up (no VPN tunnels); Wi-Fi/Ethernet (en*) first.
    static func localIPv4Addresses() -> [String] {
        var found: [(name: String, addr: String)] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return [] }
        defer { freeifaddrs(ifaddr) }
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let p = ptr {
            defer { ptr = p.pointee.ifa_next }
            let flags = Int32(truncatingIfNeeded: p.pointee.ifa_flags)
            guard let sa = p.pointee.ifa_addr, sa.pointee.sa_family == sa_family_t(AF_INET),
                  flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0 else { continue }
            let name = String(cString: p.pointee.ifa_name)
            if name.hasPrefix("utun") || name.hasPrefix("ipsec") { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                let a = String(cString: host)
                if !found.contains(where: { $0.addr == a }) { found.append((name, a)) }
            }
        }
        let en = found.filter { $0.name.hasPrefix("en") }
        let rest = found.filter { !$0.name.hasPrefix("en") }
        return Array((en + rest).map(\.addr).prefix(AudioOffer.maxAddrs))
    }

    // MARK: queue

    private func accept(_ conn: NWConnection) {
        guard let call = expectedCall, let keys else {
            caLog.info("connection refused: no call expected")
            conn.cancel()
            return
        }
        if session != nil {
            caLog.info("connection refused: already streaming")
            conn.cancel()
            return
        }
        let s = Session(conn: conn, callId: call, keys: keys, mic: micEnabled, queue: queue)
        s.onEnd = { [weak self, weak s] reason in
            guard let self, let s, self.session === s else { return }
            self.session = nil
            caLog.info("stream ended: \(reason, privacy: .public)")
            DispatchQueue.main.async { self.onStatus?(.idle) }
        }
        s.onStreaming = { [weak self] in
            DispatchQueue.main.async { self?.onStatus?(.streaming) }
        }
        session = s
        s.start()
    }
}

// MARK: - One connection from the Fold

private final class Session {
    let callId: String
    private let conn: NWConnection
    private let keys: SessionKeys
    private let queue: DispatchQueue
    private var mic: Bool
    private var reader = AudioFrameReader()
    private var authenticated = false
    private var closed = false
    private var badFrames = 0

    var onEnd: ((String) -> Void)?
    var onStreaming: (() -> Void)?

    private let audio = CallAudioEngine()
    private var framesIn = 0
    private var framesOut = 0
    private var statsAt = Date()
    private var levelSq = 0.0
    private var levelN = 0

    init(conn: NWConnection, callId: String, keys: SessionKeys, mic: Bool, queue: DispatchQueue) {
        self.conn = conn
        self.callId = callId
        self.keys = keys
        self.mic = mic
        self.queue = queue
    }

    func start() {
        conn.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed(let e): self?.close(reason: "connection failed: \(e)")
            case .cancelled: self?.close(reason: "cancelled")
            default: break
            }
        }
        conn.start(queue: queue)
        // The Fold must authenticate (a start frame for this call) within 5 s.
        queue.asyncAfter(deadline: .now() + 5) { [weak self] in
            guard let self, !self.authenticated, !self.closed else { return }
            self.close(reason: "no start frame")
        }
        receive()
    }

    func setMic(_ on: Bool) {
        guard on != mic else { return }
        mic = on
        if authenticated { audio.setMic(on) }
    }

    func close(reason: String) {
        guard !closed else { return }
        closed = true
        audio.stop()
        if authenticated, let end = try? AudioFrame.encode(type: AudioFrame.Kind.end.rawValue, key: keys.macToFold) {
            conn.send(content: end, completion: .contentProcessed { [conn] _ in conn.cancel() })
        } else {
            conn.cancel()
        }
        caLog.info("session closed (\(reason, privacy: .public)) in=\(self.framesIn, privacy: .public) out=\(self.framesOut, privacy: .public)")
        onEnd?(reason)
    }

    private func receive() {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, _, isComplete, error in
            guard let self, !self.closed else { return }
            if let data, !data.isEmpty {
                self.reader.append(data)
                do {
                    while let env = try self.reader.next() {
                        self.handle(env)
                        if self.closed { return }
                    }
                } catch {
                    self.close(reason: "bad frame length")
                    return
                }
            }
            if isComplete { self.close(reason: "Fold closed"); return }
            if let error { self.close(reason: "receive error: \(error)"); return }
            self.receive()
        }
    }

    private func handle(_ env: Data) {
        guard let frame = try? AudioFrame.open(env, key: keys.foldToMac) else {
            badFrames += 1
            if !authenticated || badFrames > 5 { close(reason: "frames fail to decrypt") }
            return
        }
        switch AudioFrame.Kind(rawValue: frame.type) {
        case .start?:
            guard String(data: frame.payload, encoding: .utf8) == callId else {
                close(reason: "start for another call")
                return
            }
            authenticated = true
            caLog.info("Fold connected for the call")
            audio.onMicFrame = { [weak self] samples in self?.sendMic(samples) }
            audio.start(mic: mic)
            onStreaming?()
        case .pcm?:
            guard authenticated else { close(reason: "audio before start"); return }
            framesIn += 1
            let samples = AudioFrame.pcmSamples(frame.payload)
            let r = Double(AudioFrame.rms(samples))
            levelSq += r * r
            levelN += 1
            audio.enqueue(samples)
            logStatsIfDue()
        case .end?:
            close(reason: "end from Fold")
        case nil:
            break
        }
    }

    private func logStatsIfDue() {
        guard Date().timeIntervalSince(statsAt) >= 10 else { return }
        let level = levelN > 0 ? Int((levelSq / Double(levelN)).squareRoot()) : 0
        caLog.info("stats: in=\(self.framesIn, privacy: .public) out=\(self.framesOut, privacy: .public) rms=\(level, privacy: .public) queued=\(self.audio.queuedFrames, privacy: .public) dropped=\(self.audio.dropped, privacy: .public)")
        statsAt = Date()
        levelSq = 0
        levelN = 0
    }

    /// Audio thread: one 20 ms mic frame.
    private func sendMic(_ samples: [Int16]) {
        queue.async {
            guard !self.closed,
                  let f = try? AudioFrame.encode(type: AudioFrame.Kind.pcm.rawValue,
                                                 payload: AudioFrame.pcmBytes(samples), key: self.keys.macToFold)
            else { return }
            self.framesOut += 1
            self.conn.send(content: f, completion: .idempotent)
        }
    }
}

// MARK: - Audio: playback with a small jitter buffer, optional mic

/// One AVAudioEngine per call. Plays 16 kHz mono PCM to the default output: waits for 100 ms (5 frames)
/// before starting and drops audio when more than 400 ms is queued (bounded latency). With the mic on, the
/// input node runs with voice processing (echo cancelling against what this engine plays) and is converted
/// to 16 kHz mono PCM16 in 20 ms frames. Called on the session queue; buffer completions on the audio thread.
private final class CallAudioEngine {
    var onMicFrame: (([Int16]) -> Void)?

    private let engine = AVAudioEngine()
    private let node = AVAudioPlayerNode()
    private let format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(AudioFrame.sampleRate),
                                       channels: 1, interleaved: false)!
    private let micFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: Double(AudioFrame.sampleRate),
                                          channels: 1, interleaved: true)!
    private let lock = NSLock()
    private var queued = 0
    private var running = false
    private var primed = false
    private var pending: [AVAudioPCMBuffer] = []
    private(set) var dropped = 0
    private var micOn = false
    private var converter: AVAudioConverter?
    private var framer = PCMFramer()

    private let startFrames = 5
    private let maxFrames = 20

    var queuedFrames: Int { lock.lock(); defer { lock.unlock() }; return queued }

    func start(mic: Bool) {
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: format)
        if mic { configureMic() }
        do {
            try engine.start()
            running = true
            caLog.info("audio engine started mic=\(self.micOn, privacy: .public)")
        } catch {
            caLog.error("audio engine failed: \(String(describing: error), privacy: .public)")
        }
    }

    /// Turns the mic on or off mid-call (restarts the engine; a short gap in playback).
    func setMic(_ on: Bool) {
        guard running, on != micOn else { return }
        node.stop()
        engine.stop()
        primed = false
        lock.lock(); queued = 0; lock.unlock()
        if on { configureMic() } else { removeMic() }
        do {
            try engine.start()
            caLog.info("audio engine restarted mic=\(self.micOn, privacy: .public)")
        } catch {
            caLog.error("audio engine restart failed: \(String(describing: error), privacy: .public)")
            running = false
        }
    }

    private func configureMic() {
        guard AVCaptureDevice.authorizationStatus(for: .audio) == .authorized else {
            caLog.info("microphone not authorized; Mac mic not sent")
            return
        }
        let input = engine.inputNode
        do {
            try input.setVoiceProcessingEnabled(true)
        } catch {
            caLog.info("voice processing unavailable: \(String(describing: error), privacy: .public)")
        }
        let inFormat = input.outputFormat(forBus: 0)
        guard inFormat.sampleRate > 0, let conv = AVAudioConverter(from: inFormat, to: micFormat) else {
            caLog.error("mic: no usable input format")
            return
        }
        converter = conv
        framer = PCMFramer()
        input.installTap(onBus: 0, bufferSize: 1024, format: inFormat) { [weak self] buf, _ in
            self?.convert(buf)
        }
        micOn = true
        caLog.info("mic tap (\(Int(inFormat.sampleRate), privacy: .public) Hz, \(inFormat.channelCount, privacy: .public) ch)")
    }

    private func removeMic() {
        guard micOn else { return }
        engine.inputNode.removeTap(onBus: 0)
        try? engine.inputNode.setVoiceProcessingEnabled(false)
        converter = nil
        micOn = false
    }

    /// Audio thread.
    private func convert(_ buf: AVAudioPCMBuffer) {
        guard let conv = converter else { return }
        let ratio = micFormat.sampleRate / buf.format.sampleRate
        let cap = AVAudioFrameCount(Double(buf.frameLength) * ratio) + 32
        guard let out = AVAudioPCMBuffer(pcmFormat: micFormat, frameCapacity: cap) else { return }
        var fed = false
        var err: NSError?
        conv.convert(to: out, error: &err) { _, status in
            if fed { status.pointee = .noDataNow; return nil }
            fed = true
            status.pointee = .haveData
            return buf
        }
        guard err == nil, out.frameLength > 0, let data = out.int16ChannelData else { return }
        let samples = Array(UnsafeBufferPointer(start: data[0], count: Int(out.frameLength)))
        for frame in framer.push(samples) { onMicFrame?(frame) }
    }

    func enqueue(_ samples: [Int16]) {
        guard running, !samples.isEmpty,
              let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(samples.count)) else { return }
        buf.frameLength = AVAudioFrameCount(samples.count)
        let ch = buf.floatChannelData![0]
        for i in 0..<samples.count { ch[i] = Float(samples[i]) / 32768.0 }

        if queuedFrames >= maxFrames { dropped += 1; return }
        if !primed {
            pending.append(buf)
            if pending.count < startFrames { return }
            primed = true
            for b in pending { schedule(b) }
            pending.removeAll()
            node.play()
            return
        }
        schedule(buf)
    }

    private func schedule(_ buf: AVAudioPCMBuffer) {
        lock.lock(); queued += 1; lock.unlock()
        node.scheduleBuffer(buf) { [weak self] in
            guard let self else { return }
            self.lock.lock(); self.queued = max(0, self.queued - 1); self.lock.unlock()
        }
    }

    func stop() {
        guard running else { return }
        running = false
        removeMic()
        node.stop()
        engine.stop()
        pending.removeAll()
    }
}
