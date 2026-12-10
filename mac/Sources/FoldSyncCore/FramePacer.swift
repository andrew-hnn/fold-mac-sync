import Foundation

/// "Smooth" playback: shows frames at an even cadence `bufferUs` behind their arrival, so a delivery
/// gap shorter than the buffer is not visible. Pure logic, times in microseconds; the Fold has the same
/// class (FramePacer.kt) with the same tests. See there for the rules.
public struct FramePacer {
    public static let maxStepUs: Int64 = 1_000
    private let bufferUs: Int64
    private var offset: Int64?
    private var last = Int64.min

    public init(bufferUs: Int64) { self.bufferUs = bufferUs }

    public mutating func reset() {
        offset = nil
        last = .min
    }

    /// When to show the frame with `ptsUs` that is ready at `nowUs`.
    public mutating func schedule(ptsUs: Int64, nowUs: Int64) -> Int64 {
        var off = offset ?? (nowUs + bufferUs - ptsUs)
        var t = ptsUs + off
        let target = nowUs + bufferUs
        if t < nowUs {
            off = target - ptsUs
            t = target
        } else if t > target + bufferUs / 2 {
            off -= min(t - target, Self.maxStepUs)
            t = ptsUs + off
        }
        offset = off
        if t <= last { t = last + 1 }
        last = t
        return t
    }
}
