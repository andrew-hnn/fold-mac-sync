import Foundation

/// "Smooth" playback: frames are shown at the cadence of their pts, a small, self-adjusting delay
/// behind their arrival, so periodic Wi-Fi delivery gaps are not visible. Pure logic, microseconds.
/// Same rules and tests as the Fold's FramePacer.kt (see there): a late frame is shown now and shifts
/// the offset (no drop, no bunching); every window the offset moves towards the smallest slack seen
/// minus a margin, by at most `stepUs` per frame; the delay stays under `maxUs`; never backwards.
public struct FramePacer {
    private let startBufferUs: Int64
    private let maxUs: Int64
    private let marginUs: Int64
    private let windowUs: Int64
    private let stepUs: Int64
    private var offset: Int64?
    private var last = Int64.min
    private var windowStart: Int64 = 0
    private var minSlack = Int64.max
    private var maxSlack = Int64.min
    private var pending: Int64 = 0
    private var transitMin = Int64.max
    private var transitPrev = Int64.max

    public init(startBufferUs: Int64, maxUs: Int64 = 300_000, marginUs: Int64 = 8_000,
                windowUs: Int64 = 3_000_000, stepUs: Int64 = 1_000) {
        self.startBufferUs = startBufferUs
        self.maxUs = maxUs
        self.marginUs = marginUs
        self.windowUs = windowUs
        self.stepUs = stepUs
    }

    public mutating func reset() {
        offset = nil
        last = .min
        pending = 0
        transitMin = .max
        transitPrev = .max
    }

    /// When to show the frame with `ptsUs` that arrived at `nowUs`.
    public mutating func schedule(ptsUs: Int64, nowUs: Int64) -> Int64 {
        var off: Int64
        if let o = offset {
            off = o
        } else {
            windowStart = nowUs
            minSlack = .max
            maxSlack = .min
            off = nowUs + startBufferUs - ptsUs
        }
        if pending != 0 {
            let step = min(max(pending, -stepUs), stepUs)
            off += step
            pending -= step
        }
        let transit = nowUs - ptsUs
        transitMin = min(transitMin, transit)
        let floor = min(transitMin, transitPrev)
        let cap = floor == .max ? Int64.max : floor + maxUs
        var t = ptsUs + off
        if t < nowUs { off = min(off + (nowUs - t), max(cap, off)) }
        t = max(ptsUs + off, nowUs)
        let slack = t - nowUs
        minSlack = min(minSlack, slack)
        maxSlack = max(maxSlack, slack)
        if nowUs - windowStart >= windowUs {
            pending = min(marginUs - minSlack, maxUs - maxSlack)
            windowStart = nowUs
            minSlack = .max
            maxSlack = .min
            transitPrev = transitMin
            transitMin = .max
        }
        offset = off
        if t <= last { t = last + 1 }
        last = t
        return t
    }
}
