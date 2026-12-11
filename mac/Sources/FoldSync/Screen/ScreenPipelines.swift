import AppKit
import CoreGraphics
import CoreMedia
import FoldSyncCore
import Foundation

/// Extend mode after the Fold has connected: virtual display (child process) -> ScreenCaptureKit ->
/// VideoToolbox -> link; the Fold's touches -> mouse events. Blocking work runs on its own queue.
/// The Fold's display controls can switch the session to the Mac's main display ("mirror" view): the
/// virtual display is then removed (no empty extra screen on the Mac), the main display is captured
/// letterboxed to the Fold's size, and touches are mapped back through the letterbox.
final class ExtendPipeline: @unchecked Sendable {
    var onFailure: ((String) -> Void)?

    private let link: ScreenLink
    private let q = DispatchQueue(label: "foldsync.extend", qos: .userInteractive)
    private let host = VirtualDisplayHost()
    private let input = InputPoster()
    private var streamer: DisplayStreamer?
    private var displayID: CGDirectDisplayID = 0
    private var size = (w: 0, h: 0, dpi: 0)
    private var view = ExtendView.extend
    /// Where the captured display sits in the Fold's frame (mirror view letterboxes). On `q`.
    private var box = Letterbox.full
    /// Set when a P-frame was dropped under backpressure; frames are skipped until the next key frame.
    private var dropping = false
    private var stopped = false
    private var appObserver: NSObjectProtocol?
    private var drawingControls: Bool?
    private var touchBarXcode: URL?
    private var touchBar: TouchBarSimulator?
    private var touchBarDisplay: VirtualDisplayHost?
    private var touchBarGeneration = 0
    private var touchBarHasFrame = false
    /// VideoToolbox callback thread only: for the "first frame" log line.
    private var sentFirst = false
    // Stats (VideoToolbox callback thread), logged about once a second.
    private var statSent = 0, statDropped = 0, statKeys = 0, statBytes = 0
    private var statSince = Date()

    init(link: ScreenLink) { self.link = link }

    func start(width: Int, height: Int, dpi: Int, view: ExtendView = .extend, supportsTouchBar: Bool = false) {
        q.async {
            self.view = view
            if supportsTouchBar { self.touchBarXcode = TouchBarSimulator.installedXcode() }
            self.observeDisplayControls()
            if view == .mirror { self.openMain(width, height, dpi) } else { self.open(width, height, dpi) }
        }
    }

    /// On `q`: sends controls for the app currently receiving keyboard shortcuts.
    private func observeDisplayControls() {
        let workspace = NSWorkspace.shared
        appObserver = workspace.notificationCenter.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification, object: nil, queue: nil
        ) { [weak self] notification in
            let app = notification.userInfo?[NSWorkspace.applicationUserInfoKey] as? NSRunningApplication
            let bundleID = app?.bundleIdentifier
            self?.q.async { [weak self] in self?.sendDisplayControls(bundleID) }
        }
        sendDisplayControls(workspace.frontmostApplication?.bundleIdentifier)
    }

    private func sendDisplayControls(_ bundleID: String?) {
        guard !stopped else { return }
        let showDrawing = Self.isPixelmator(bundleID)
        guard showDrawing != drawingControls else { return }
        drawingControls = showDrawing
        link.send(.displayControls, Data([showDrawing ? 1 : 0, touchBarXcode == nil ? 0 : 1]))
    }

    /// On `q`; a failed simulator never ends the display session.
    private func setTouchBar(visible: Bool) {
        guard !stopped else { return }
        if !visible {
            closeTouchBar(notify: false)
            return
        }
        guard let xcode = touchBarXcode, touchBar == nil else { return }
        touchBarGeneration += 1
        let generation = touchBarGeneration
        do {
            // Removing a display while ScreenCaptureKit is streaming can invalidate its capture.
            // Retain this display for the rest of the session, even while the strip is hidden.
            if touchBarDisplay == nil {
                let parking = VirtualDisplayHost()
                _ = try parking.open(width: 2200, height: 1080, dpi: 220, forTouchBar: true)
                touchBarDisplay = parking
            }
            guard let display = touchBarDisplay?.displayID else { return }
            touchBar = try TouchBarSimulator(xcode: xcode, display: display) { [weak self] image in
                guard let self else { return }
                self.q.async {
                    guard self.touchBarGeneration == generation else { return }
                    if self.link.send(.touchBarFrame, image, droppable: self.touchBarHasFrame) {
                        if !self.touchBarHasFrame { appLog.info("Touch Bar streaming") }
                        self.touchBarHasFrame = true
                    }
                }
            } onExit: { [weak self] in
                guard let self else { return }
                self.q.async {
                    if self.touchBarGeneration == generation { self.closeTouchBar() }
                }
            }
            q.asyncAfter(deadline: .now() + 12) { [weak self] in
                guard let self, self.touchBarGeneration == generation, !self.touchBarHasFrame else { return }
                self.closeTouchBar()
            }
        } catch {
            closeTouchBar()
        }
    }

    private func closeTouchBar(notify: Bool = true) {
        touchBarGeneration += 1
        touchBar?.close()
        touchBar = nil
        touchBarHasFrame = false
        if notify { link.send(.touchBarFrame) }
    }

    private static func isPixelmator(_ bundleID: String?) -> Bool {
        bundleID == "com.apple.pixelmator" || bundleID == "com.pixelmatorteam.pixelmator.x"
    }

    /// On `q`: shows the Mac's main display instead of a virtual one.
    private func openMain(_ w: Int, _ h: Int, _ dpi: Int) {
        guard !stopped else { return }
        streamer?.stop()
        streamer = nil
        host.close()
        displayID = CGMainDisplayID()
        size = (w, h, dpi)
        startStreaming(w, h)
    }

    /// On `q`.
    private func switchView(_ v: ExtendView) {
        guard v != view, !stopped, size.w > 0 else { return }
        appLog.info("extend: view \(v.rawValue, privacy: .public)")
        if displayID != 0 { input.releaseButton() }
        view = v
        if v == .mirror { openMain(size.w, size.h, size.dpi) } else { open(size.w, size.h, size.dpi) }
    }

    /// The Fold's screen sizes seen before (most recent first), so one virtual display can carry the
    /// modes for both the inner and the cover screen and switch between them in place.
    private static let sizesKey = "screenExtendSizes"

    private static func knownSizes() -> [(w: Int, h: Int)] {
        (UserDefaults.standard.stringArray(forKey: sizesKey) ?? []).compactMap {
            let p = $0.split(separator: "x").compactMap { Int($0) }
            return p.count == 2 ? (p[0], p[1]) : nil
        }
    }

    private static func remember(_ w: Int, _ h: Int) {
        let key = "\(w)x\(h)"
        var list = UserDefaults.standard.stringArray(forKey: sizesKey) ?? []
        list.removeAll { $0 == key }
        list.insert(key, at: 0)
        UserDefaults.standard.set(Array(list.prefix(6)), forKey: sizesKey)
    }

    /// On `q`. Switches the running display's mode when it has one for this size (the Mac's own
    /// screen is not reconfigured), else creates a new display.
    private func resize(_ w: Int, _ h: Int, _ dpi: Int) {
        guard !stopped else { return }
        if displayID != 0 { input.releaseButton() }
        Self.remember(w, h)
        streamer?.stop()
        streamer = nil
        if view == .mirror {
            size = (w, h, dpi)
            startStreaming(w, h)
        } else if host.resize(width: w, height: h) {
            size = (w, h, dpi)
            startStreaming(w, h)
        } else {
            open(w, h, dpi)
        }
    }

    /// On `q`.
    private func open(_ w: Int, _ h: Int, _ dpi: Int) {
        guard !stopped else { return }
        Self.remember(w, h)
        streamer?.stop()
        streamer = nil
        host.close()
        do {
            displayID = try host.open(width: w, height: h, dpi: dpi, others: Self.knownSizes().filter { $0 != (w, h) })
            size = (w, h, dpi)
            startStreaming(w, h)
        } catch {
            appLog.error("extend: \(String(describing: error), privacy: .public)")
            onFailure?(String(describing: error))
        }
    }

    /// On `q`.
    private func startStreaming(_ w: Int, _ h: Int) {
        do {
            if view == .mirror {
                let b = CGDisplayBounds(displayID)
                box = Letterbox(source: (Double(b.width), Double(b.height)), frame: (Double(w), Double(h)))
            } else {
                box = .full
            }
            let s = DisplayStreamer(displayID: displayID, width: w, height: h)
            s.onConfig = { [weak self] cfg in self?.link.send(.videoConfig, cfg.payload) }
            s.onFrame = { [weak self] f in self?.sendFrame(f, from: s) }
            s.onError = { [weak self, weak s] error in
                guard let self, let s else { return }
                self.q.async {
                    if self.streamer === s, !self.stopped { self.onFailure?(error) }
                }
            }
            streamer = s
            let done = DispatchSemaphore(value: 0)
            let result = ErrorBox()
            Task.detached {
                do { try await s.start() } catch { result.error = error }
                done.signal()
            }
            done.wait()
            if let failure = result.error { throw failure }
            appLog.info("extend: streaming display \(self.displayID, privacy: .public) at \(w, privacy: .public)x\(h, privacy: .public)")
        } catch {
            appLog.error("extend: \(String(describing: error), privacy: .public)")
            onFailure?(String(describing: error))
        }
    }

    /// VideoToolbox callback thread (serial per session).
    private func sendFrame(_ f: VideoFrame, from s: DisplayStreamer) {
        defer { logStats(s) }
        if dropping && !f.key { statDropped += 1; return }
        if link.send(.videoFrame, f.payload, droppable: !f.key) {
            statSent += 1
            statBytes += f.payload.count
            if f.key { statKeys += 1 }
            if !sentFirst {
                sentFirst = true
                appLog.info("extend: first frame sent (\(f.payload.count, privacy: .public) bytes, key=\(f.key, privacy: .public))")
            }
            if f.key { dropping = false }
        } else {
            statDropped += 1
            dropping = true
            s.requestKeyframe()
        }
    }

    private func logStats(_ s: DisplayStreamer) {
        let dt = Date().timeIntervalSince(statSince)
        guard dt >= 1 else { return }
        let sent = statSent, dropped = statDropped, keys = statKeys, kb = statBytes / 1024
        statSent = 0; statDropped = 0; statKeys = 0; statBytes = 0
        statSince = Date()
        s.takeCaptured { captured in
            appLog.info("extend stats \(String(format: "%.1f", dt), privacy: .public)s: captured \(captured, privacy: .public) sent \(sent, privacy: .public) (keys \(keys, privacy: .public)) dropped \(dropped, privacy: .public) \(kb, privacy: .public) KB")
        }
    }

    /// Link queue.
    func handle(_ type: ScreenProto.FrameType, _ payload: Data) {
        switch type {
        case .touch:
            guard let t = TouchEvent(payload: payload) else { return }
            q.async { if self.displayID != 0 { self.input.touch(self.unbox(t), display: self.displayID) } }
        case .scroll:
            guard let s = ScrollEvent(payload: payload) else { return }
            q.async { if self.displayID != 0 { self.input.scroll(self.unbox(s), display: self.displayID) } }
        case .displayShortcut:
            guard payload.count == 1, let byte = payload.first,
                  let shortcut = ScreenProto.DisplayShortcut(rawValue: byte) else { return }
            q.async {
                guard self.displayID != 0 else { return }
                switch shortcut {
                case .paint, .erase, .smallerBrush, .largerBrush:
                    guard Self.isPixelmator(NSWorkspace.shared.frontmostApplication?.bundleIdentifier) else { return }
                case .undo, .redo, .escape:
                    break
                }
                self.input.shortcut(shortcut)
            }
        case .touchBarToggle:
            guard payload.count == 1, let show = payload.first, show <= 1 else { return }
            q.async { self.setTouchBar(visible: show == 1) }
        case .touchBarInput:
            guard let sample = TouchEvent(payload: payload), sample.pen == nil, sample.pointer == 0,
                  (0...1).contains(sample.x), (0...1).contains(sample.y) else { return }
            q.async {
                if self.touchBarHasFrame { self.touchBar?.sendTouch(payload) }
            }
        case .view:
            guard let v = ExtendView(payload: payload) else { return }
            q.async { self.switchView(v) }
        case .size:
            guard let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any],
                  let w = o["w"] as? Int, let h = o["h"] as? Int else { return }
            let dpi = o["dpi"] as? Int ?? 374
            q.async {
                if w == self.size.w, h == self.size.h {
                    self.streamer?.requestKeyframe() // new surface on the Fold: config + key frame again
                } else {
                    self.resize(w, h, dpi)
                }
            }
        case .keyframeRequest:
            q.async { self.streamer?.requestKeyframe() }
        default:
            break
        }
    }

    /// On `q`: the Fold's frame coordinates -> the captured display's.
    private func unbox(_ t: TouchEvent) -> TouchEvent {
        let p = box.toSource(Double(t.x), Double(t.y))
        return TouchEvent(action: t.action, pointer: t.pointer, x: Float(p.x), y: Float(p.y), pen: t.pen)
    }

    private func unbox(_ s: ScrollEvent) -> ScrollEvent {
        let p = box.toSource(Double(s.x), Double(s.y))
        return ScrollEvent(x: Float(p.x), y: Float(p.y), dx: s.dx, dy: s.dy)
    }

    func stop() {
        q.async {
            self.stopped = true
            self.closeTouchBar(notify: false)
            if let observer = self.appObserver {
                NSWorkspace.shared.notificationCenter.removeObserver(observer)
                self.appObserver = nil
            }
            if self.displayID != 0 { self.input.releaseButton() }
            self.streamer?.stop()
            self.streamer = nil
            self.host.close()
            self.touchBarDisplay?.close()
            self.touchBarDisplay = nil
            self.displayID = 0
        }
    }
}

/// Mirror mode after the Fold has connected: H.264 from the Fold -> AVSampleBufferDisplayLayer.
final class MirrorPipeline: @unchecked Sendable {
    /// Main thread: the stream size changed.
    var onVideoSize: (@MainActor (Int, Int) -> Void)?

    private let link: ScreenLink
    private let sink: VideoSink
    private var format: CMVideoFormatDescription?
    private var waitingForKey = true
    /// Smooth playback (link queue), nil = low latency.
    private var pacer: FramePacer?
    // Stats (link queue), logged about once a second.
    private var statFrames = 0
    private var statMaxGapMs = 0
    private var statLast: Date?
    private var statSince = Date()
    private var shownFirst = false

    init(link: ScreenLink, sink: VideoSink, bufferUs: Int64 = 0) {
        self.link = link
        self.sink = sink
        if bufferUs > 0 { pacer = FramePacer(startBufferUs: bufferUs) }
    }

    /// Link queue.
    func handle(_ type: ScreenProto.FrameType, _ payload: Data) {
        switch type {
        case .videoConfig:
            guard let cfg = VideoConfig(payload: payload) else { return }
            format = Self.formatDescription(csd: cfg.csd)
            waitingForKey = true
            pacer?.reset()
            if format == nil { appLog.error("mirror: bad SPS/PPS") } else { appLog.info("mirror: video config \(cfg.width, privacy: .public)x\(cfg.height, privacy: .public)") }
            let cb = onVideoSize
            Task { @MainActor in cb?(cfg.width, cfg.height) }
        case .videoFrame:
            guard let format, let f = VideoFrame(payload: payload) else { return }
            if waitingForKey && !f.key { return }
            waitingForKey = false
            noteFrameStats()
            var showAtUs: Int64?
            if pacer != nil, sink.paced { showAtUs = pacer!.schedule(ptsUs: Int64(f.ptsUs), nowUs: VideoSink.hostNowUs()) }
            guard let sb = Self.sampleBuffer(f, format: format, showAtUs: showAtUs) else { return }
            if !sink.enqueue(sb) {
                appLog.error("mirror: display layer failed, asking for a key frame")
                waitingForKey = true
                link.send(.keyframeRequest)
            } else if !shownFirst {
                shownFirst = true
                appLog.info("mirror: first frame enqueued (key=\(f.key, privacy: .public))")
            }
        default:
            break
        }
    }

    private func noteFrameStats() {
        let now = Date()
        if let last = statLast { statMaxGapMs = max(statMaxGapMs, Int(now.timeIntervalSince(last) * 1000)) }
        statLast = now
        statFrames += 1
        let dt = now.timeIntervalSince(statSince)
        guard dt >= 1 else { return }
        appLog.info("mirror stats \(String(format: "%.1f", dt), privacy: .public)s: frames \(self.statFrames, privacy: .public) maxGap \(self.statMaxGapMs, privacy: .public)ms paced \(self.pacer != nil, privacy: .public)")
        statFrames = 0
        statMaxGapMs = 0
        statSince = now
    }

    static func formatDescription(csd: Data) -> CMVideoFormatDescription? {
        let nals = H264.nalUnits(annexB: csd)
        guard let sps = nals.first(where: { H264.nalType($0) == 7 }),
              let pps = nals.first(where: { H264.nalType($0) == 8 }) else { return nil }
        let s = [UInt8](sps), p = [UInt8](pps)
        var fd: CMVideoFormatDescription?
        let status = s.withUnsafeBufferPointer { sp in
            p.withUnsafeBufferPointer { pp in
                let ptrs: [UnsafePointer<UInt8>] = [sp.baseAddress!, pp.baseAddress!]
                let sizes = [sp.count, pp.count]
                return CMVideoFormatDescriptionCreateFromH264ParameterSets(
                    allocator: kCFAllocatorDefault, parameterSetCount: 2, parameterSetPointers: ptrs,
                    parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &fd)
            }
        }
        return status == noErr ? fd : nil
    }

    /// `showAtUs`: host-clock show time (paced layer); nil = display immediately.
    static func sampleBuffer(_ f: VideoFrame, format: CMVideoFormatDescription, showAtUs: Int64? = nil) -> CMSampleBuffer? {
        let avcc = H264.avcc(fromAnnexB: f.annexB)
        guard !avcc.isEmpty else { return nil }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: avcc.count,
                                                 blockAllocator: kCFAllocatorDefault, customBlockSource: nil,
                                                 offsetToData: 0, dataLength: avcc.count,
                                                 flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block) == noErr,
              let block else { return nil }
        let copied = avcc.withUnsafeBytes { raw in
            CMBlockBufferReplaceDataBytes(with: raw.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: avcc.count)
        }
        guard copied == noErr else { return nil }
        var timing = CMSampleTimingInfo(duration: .invalid,
                                        presentationTimeStamp: CMTime(value: showAtUs ?? Int64(f.ptsUs), timescale: 1_000_000),
                                        decodeTimeStamp: .invalid)
        var size = avcc.count
        var sb: CMSampleBuffer?
        guard CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format,
                                        sampleCount: 1, sampleTimingEntryCount: 1, sampleTimingArray: &timing,
                                        sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sb) == noErr,
              let sb else { return nil }
        if showAtUs == nil, let arr = CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: true), CFArrayGetCount(arr) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(arr, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                                 Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sb
    }
}

private final class ErrorBox: @unchecked Sendable {
    var error: Error?
}
