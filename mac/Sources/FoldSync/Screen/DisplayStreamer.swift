import CoreMedia
import FoldSyncCore
import Foundation
import ScreenCaptureKit
import VideoToolbox

/// Extend mode: captures one display with ScreenCaptureKit and encodes it to H.264 (Annex B) with
/// VideoToolbox in low-latency mode. ScreenCaptureKit sends frames only when the screen changes,
/// so the last frame is kept to answer key frame requests on a static screen.
final class DisplayStreamer: NSObject, SCStreamOutput, SCStreamDelegate {
    var onConfig: ((VideoConfig) -> Void)?
    var onFrame: ((VideoFrame) -> Void)?
    var onError: ((String) -> Void)?

    private let displayID: CGDirectDisplayID
    private let width: Int
    private let height: Int
    private let queue = DispatchQueue(label: "foldsync.capture", qos: .userInteractive)
    private var stream: SCStream?
    private var session: VTCompressionSession?
    private var lastPixelBuffer: CVPixelBuffer?
    private var lastPTS = CMTime.zero
    private var forceKey = true
    /// Frames from ScreenCaptureKit since the last stats line (on `queue`).
    private(set) var captured = 0
    /// On `queue`: returns and resets the captured-frame count.
    func takeCaptured(_ done: @escaping (Int) -> Void) {
        queue.async { [self] in let n = captured; captured = 0; done(n) }
    }
    /// Written by `requestKeyframe` (on `queue`) and by `emit` (VideoToolbox's output thread): guarded by `paramLock`.
    private var lastParameterSets: Data?
    private let paramLock = NSLock()

    init(displayID: CGDirectDisplayID, width: Int, height: Int) {
        self.displayID = displayID
        self.width = width
        self.height = height
    }

    func start() async throws {
        try makeEncoder()
        // A just-created display can take a moment to appear in ScreenCaptureKit.
        var scDisplay: SCDisplay?
        for _ in 0..<30 {
            let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
            scDisplay = content.displays.first { $0.displayID == displayID }
            if scDisplay != nil { break }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        guard let scDisplay else { throw ScreenError("display \(displayID) not visible to ScreenCaptureKit") }
        let filter = SCContentFilter(display: scDisplay, excludingWindows: [])
        let cfg = SCStreamConfiguration()
        cfg.width = width
        cfg.height = height
        cfg.minimumFrameInterval = CMTime(value: 1, timescale: 60)
        cfg.pixelFormat = kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        cfg.showsCursor = true
        // Mirror view captures the Mac's main display into the Fold's size: letterbox, don't stretch.
        if #available(macOS 14, *) { cfg.preservesAspectRatio = true }
        cfg.backgroundColor = .black
        cfg.queueDepth = 4
        let s = SCStream(filter: filter, configuration: cfg, delegate: self)
        try s.addStreamOutput(self, type: .screen, sampleHandlerQueue: queue)
        try await s.startCapture()
        stream = s
    }

    func stop() {
        let s = stream
        stream = nil
        Task { try? await s?.stopCapture() }
        queue.async { [self] in
            if let session {
                VTCompressionSessionCompleteFrames(session, untilPresentationTimeStamp: .invalid)
                VTCompressionSessionInvalidate(session)
            }
            session = nil
            lastPixelBuffer = nil
        }
    }

    /// Next frame is a key frame, with VIDEO_CONFIG first. Re-encodes the last frame if the screen is idle.
    func requestKeyframe() {
        queue.async { [self] in
            forceKey = true
            paramLock.lock()
            lastParameterSets = nil
            paramLock.unlock()
            if let pb = lastPixelBuffer {
                lastPTS = CMTimeAdd(lastPTS, CMTime(value: 1, timescale: 600))
                encode(pb, pts: lastPTS)
            }
        }
    }

    // MARK: SCStreamOutput

    func stream(_ stream: SCStream, didOutputSampleBuffer sb: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, sb.isValid,
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              let raw = attachments.first?[.status] as? Int,
              SCFrameStatus(rawValue: raw) == .complete,
              let pb = sb.imageBuffer else { return }
        lastPixelBuffer = pb
        lastPTS = sb.presentationTimeStamp
        captured += 1
        encode(pb, pts: lastPTS)
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        appLog.error("capture stopped: \(error.localizedDescription, privacy: .public)")
        onError?("capture stopped: \(error.localizedDescription)")
    }

    // MARK: Encoder

    private func makeEncoder() throws {
        var s: VTCompressionSession?
        let spec = [kVTVideoEncoderSpecification_EnableLowLatencyRateControl: kCFBooleanTrue] as CFDictionary
        var status = VTCompressionSessionCreate(
            allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
            encoderSpecification: spec, imageBufferAttributes: nil, compressedDataAllocator: nil,
            outputCallback: nil, refcon: nil, compressionSessionOut: &s)
        if status != noErr {
            status = VTCompressionSessionCreate(
                allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
                encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
                outputCallback: nil, refcon: nil, compressionSessionOut: &s)
        }
        guard status == noErr, let s else { throw ScreenError("VTCompressionSessionCreate failed (\(status))") }
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: 16_000_000))
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: NSNumber(value: 60))
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: NSNumber(value: 10))
        VTCompressionSessionPrepareToEncodeFrames(s)
        session = s
    }

    /// On `queue`.
    private func encode(_ pb: CVPixelBuffer, pts: CMTime) {
        guard let session else { return }
        let props: CFDictionary? = forceKey ? [kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue] as CFDictionary : nil
        forceKey = false
        VTCompressionSessionEncodeFrame(session, imageBuffer: pb, presentationTimeStamp: pts, duration: .invalid,
                                        frameProperties: props, infoFlagsOut: nil) { [weak self] status, _, sb in
            guard status == noErr, let sb, let self else { return }
            self.emit(sb)
        }
    }

    private func emit(_ sb: CMSampleBuffer) {
        let notSync = (CMSampleBufferGetSampleAttachmentsArray(sb, createIfNecessary: false) as? [[CFString: Any]])?
            .first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false
        let key = !notSync
        if key, let fmt = sb.formatDescription {
            var sets: [Data] = []
            var count = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: 0, parameterSetPointerOut: nil,
                                                               parameterSetSizeOut: nil, parameterSetCountOut: &count,
                                                               nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: i, parameterSetPointerOut: &ptr,
                                                                      parameterSetSizeOut: &size, parameterSetCountOut: nil,
                                                                      nalUnitHeaderLengthOut: nil) == noErr, let ptr {
                    sets.append(Data(bytes: ptr, count: size))
                }
            }
            let csd = H264.annexB(parameterSets: sets)
            paramLock.lock()
            let changed = csd != lastParameterSets
            if changed { lastParameterSets = csd }
            paramLock.unlock()
            if changed { onConfig?(VideoConfig(width: width, height: height, csd: csd)) }
        }
        guard let block = sb.dataBuffer else { return }
        var length = 0
        var ptr: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length,
                                          dataPointerOut: &ptr) == noErr, let ptr else { return }
        let avcc = Data(bytes: ptr, count: length)
        let pts = sb.presentationTimeStamp
        let us = pts.isValid ? UInt64(max(0, CMTimeGetSeconds(pts) * 1_000_000)) : 0
        onFrame?(VideoFrame(key: key, ptsUs: us, annexB: H264.annexB(fromAVCC: avcc)))
    }
}
