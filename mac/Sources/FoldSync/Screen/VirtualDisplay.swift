import CGVirtualDisplayBridge
import CoreGraphics
import FoldSyncCore
import Foundation

/// Extend mode's virtual display lives in a child process (this same binary, run with
/// `--virtual-display <w> <h> <dpi> [<w>x<h> ...]`, the current size first, then other sizes of the
/// Fold seen before). Two measured quirks of the private API make that the safe shape:
/// - Once a virtual display's mode is changed (needed to pick the Retina mode), releasing the
///   CGVirtualDisplay no longer removes it; only process exit does. Killing the child always does.
/// - CoreGraphics caches display modes per process, so the process that creates a display must not
///   have enumerated displays before. A fresh child never has.
/// The child prints `ok <displayID> ...` (or `error <reason>`) and exits when its stdin closes, so it
/// cannot outlive FoldSync. Written `size <w> <h>` on its stdin, it switches the display to that size's
/// mode if it has one (`ok ...`, the Mac's own screen is not reconfigured) or answers `restart`.
final class VirtualDisplayHost {
    static let argument = "--virtual-display"

    private var process: Process?
    private var stdinPipe: Pipe?
    private var stdout: FileHandle?
    private var buffer = Data()
    private(set) var displayID: CGDirectDisplayID = 0

    /// Starts the child and waits (up to 8 s) for the display to exist. Call off the main thread.
    func open(width: Int, height: Int, dpi: Int, others: [(w: Int, h: Int)] = [],
              forTouchBar: Bool = false) throws -> CGDirectDisplayID {
        close()
        guard let exe = Bundle.main.executableURL else { throw ScreenError("no executable path") }
        let p = Process()
        p.executableURL = exe
        p.arguments = [Self.argument, "\(width)", "\(height)", "\(dpi)"] + others.map { "\($0.w)x\($0.h)" }
        if forTouchBar { p.arguments?.append("--touch-bar-display") }
        let out = Pipe(), inp = Pipe()
        p.standardOutput = out
        p.standardInput = inp
        try p.run()
        process = p
        stdinPipe = inp
        stdout = out.fileHandleForReading
        buffer = Data()

        guard let line = readLine(timeout: 8) else {
            close()
            throw ScreenError("virtual display helper did not answer")
        }
        let parts = line.split(separator: " ")
        if parts.first == "ok", parts.count >= 2, let id = UInt32(parts[1]) {
            displayID = id
            appLog.info("virtual display \(id, privacy: .public): \(line, privacy: .public)")
            return id
        }
        close()
        throw ScreenError("virtual display: \(line)")
    }

    /// Switches the running display to another size without re-creating it. False: open a new one.
    func resize(width: Int, height: Int) -> Bool {
        guard displayID != 0, let inp = stdinPipe else { return false }
        do { try inp.fileHandleForWriting.write(contentsOf: Data("size \(width) \(height)\n".utf8)) } catch { return false }
        guard let line = readLine(timeout: 4) else { return false }
        appLog.info("virtual display \(self.displayID, privacy: .public) resize: \(line, privacy: .public)")
        return line.hasPrefix("ok ")
    }

    private func readLine(timeout: TimeInterval) -> String? {
        guard let fh = stdout else { return nil }
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if let nl = buffer.firstIndex(of: 0x0A) {
                let line = String(decoding: buffer[..<nl], as: UTF8.self)
                buffer.removeSubrange(...nl)
                return line
            }
            // availableData blocks until data or EOF: read on another thread so the timeout holds even
            // when the helper hangs (the caller then closes it, which ends that read with EOF).
            let got = DispatchSemaphore(value: 0)
            let box = ChunkBox()
            DispatchQueue.global().async { box.data = fh.availableData; got.signal() }
            if got.wait(timeout: .now() + max(0, deadline.timeIntervalSinceNow)) == .timedOut { return nil }
            if box.data.isEmpty { return nil }
            buffer.append(box.data)
        }
        return nil
    }

    func close() {
        if let p = process, p.isRunning { p.terminate() }
        try? stdinPipe?.fileHandleForWriting.close()
        process = nil
        stdinPipe = nil
        stdout = nil
        displayID = 0
    }

    deinit { close() }
}

private final class ChunkBox: @unchecked Sendable { var data = Data() }

struct ScreenError: Error, CustomStringConvertible {
    let description: String
    init(_ d: String) { description = d }
}

/// Child-process side. Never returns.
enum VirtualDisplayHelper {
    private static let debug = ProcessInfo.processInfo.environment["FOLDSYNC_VD_DEBUG"] != nil

    static func run(_ args: [String]) -> Never {
        func reply(_ s: String) {
            FileHandle.standardOutput.write(Data((s + "\n").utf8))
        }
        func valid(_ v: Int) -> Bool { (64...16384).contains(v) }
        guard args.count >= 3, let w = Int(args[0]), let h = Int(args[1]), let dpi = Int(args[2]), valid(w), valid(h) else {
            reply("error bad arguments")
            exit(2)
        }
        let others: [(w: Int, h: Int)] = args.dropFirst(3).compactMap {
            let p = $0.split(separator: "x").compactMap { Int($0) }
            return p.count == 2 && valid(p[0]) && valid(p[1]) ? (p[0], p[1]) : nil
        }
        let plan = VirtualDisplayPlan(current: (w, h), others: others)

        let forTouchBar = args.contains("--touch-bar-display")
        let descriptor = CGVirtualDisplayDescriptor()
        descriptor.queue = DispatchQueue(label: "foldsync.virtual-display")
        descriptor.name = forTouchBar ? "Fold Sync Touch Bar" : "Galaxy Z Fold (FoldSync)"
        descriptor.maxPixelsWide = UInt32(plan.maxPixels.w)
        descriptor.maxPixelsHigh = UInt32(plan.maxPixels.h)
        let d = Double(max(dpi, 100))
        // From maxPixels, not the current size: macOS refuses modes that disagree with the physical shape.
        descriptor.sizeInMillimeters = CGSize(width: Double(plan.maxPixels.w) / d * 25.4, height: Double(plan.maxPixels.h) / d * 25.4)
        // Stable identity per orientation, so macOS remembers the arrangement: after the first time the
        // display comes up beside the Mac's screen instead of in a mirror set with it.
        descriptor.vendorID = 0xF01D
        descriptor.productID = 0x5C2E
        descriptor.serialNum = forTouchBar ? 0xF01D_0003 : plan.serial
        descriptor.terminationHandler = { _, _ in exit(0) }

        guard let display = CGVirtualDisplay(descriptor: descriptor) else {
            reply("error CGVirtualDisplay init failed")
            exit(1)
        }
        if debug {
            CGDisplayRegisterReconfigurationCallback({ id, flags, _ in
                FileHandle.standardError.write(Data("vd reconfig display \(id) flags 0x\(String(flags.rawValue, radix: 16))\n".utf8))
            }, nil)
        }
        // HiDPI: a mode of (w/2 x h/2) points with hiDPI on yields "w/2 x h/2 points at w x h pixels"
        // (within maxPixels), so text is the Fold's normal size. Measured on macOS 27; a (w x h) mode
        // only gets low-resolution variants.
        let settings = CGVirtualDisplaySettings()
        settings.hiDPI = 1
        settings.modes = plan.modes.map { CGVirtualDisplayMode(width: UInt($0.points.w), height: UInt($0.points.h), refreshRate: 60) }
        guard display.apply(settings) else {
            reply("error applySettings rejected \(w)x\(h)")
            exit(1)
        }
        let id = display.displayID
        let initial = VirtualDisplayPlan.mode(w, h)
        let first = select(id, initial, settle: true)
        reply("ok \(id) \(w)x\(h) points=\(initial.points.w)x\(initial.points.h) retina=\(first.retina) unmirrored=\(first.unmirrored)")

        // Commands from the parent; exit when it closes our stdin (or dies).
        DispatchQueue.global().async {
            var buf = Data()
            let fh = FileHandle.standardInput
            while true {
                let chunk = fh.availableData
                if chunk.isEmpty { exit(0) }
                buf.append(chunk)
                while let nl = buf.firstIndex(of: 0x0A) {
                    let parts = String(decoding: buf[..<nl], as: UTF8.self).split(separator: " ")
                    buf.removeSubrange(...nl)
                    guard parts.count == 3, parts[0] == "size", let nw = Int(parts[1]), let nh = Int(parts[2]) else {
                        reply("error bad command")
                        continue
                    }
                    guard let mode = plan.mode(for: nw, nh) else {
                        reply("restart")
                        continue
                    }
                    let r = DispatchQueue.main.sync { select(id, mode, settle: false) }
                    reply(r.retina ? "ok \(id) \(nw)x\(nh) points=\(mode.points.w)x\(mode.points.h) unmirrored=\(r.unmirrored)" : "restart")
                }
            }
        }
        // A run loop (not dispatchMain) so debug reconfiguration callbacks are delivered.
        withExtendedLifetime(display) { CFRunLoopRun() }
        exit(0)
    }

    /// Takes the display out of any mirror set and switches it to `mode`, in one configuration.
    /// `settle`: right after creation, macOS may mirror the display a moment after it appears, so keep
    /// checking for a few rounds.
    private static func select(_ id: CGDirectDisplayID, _ mode: VirtualDisplayPlan.Mode, settle: Bool) -> (retina: Bool, unmirrored: Int) {
        let opts = [kCGDisplayShowDuplicateLowResolutionModes: kCFBooleanTrue] as CFDictionary
        func isCurrent() -> Bool {
            guard let c = CGDisplayCopyDisplayMode(id) else { return false }
            return c.width == mode.points.w && c.height == mode.points.h && c.pixelWidth == mode.pixels.w
        }
        var unmirrored = 0
        var retina = false
        for attempt in 0..<20 {
            var count: UInt32 = 0
            CGGetOnlineDisplayList(0, nil, &count)
            var ids = [CGDirectDisplayID](repeating: 0, count: Int(count))
            CGGetOnlineDisplayList(count, &ids, &count)
            // Only awake displays: with the lid closed, macOS keeps the sleeping built-in display in a
            // mirror set with the new one, and reconfiguring it blocks forever (measured). Not "active": a
            // display that mirrors another reports inactive, so that test skipped exactly the displays to fix.
            let mirrored = ids.filter {
                $0 != id && CGDisplayMirrorsDisplay($0) == id && CGDisplayIsAsleep($0) == 0
            }
            let selfMirrors = CGDisplayMirrorsDisplay(id) != kCGNullDirectDisplay
            let target = (CGDisplayCopyAllDisplayModes(id, opts) as? [CGDisplayMode])?.first {
                $0.width == mode.points.w && $0.height == mode.points.h && $0.pixelWidth == mode.pixels.w
            }
            let needsMode = target != nil && !isCurrent()
            if !mirrored.isEmpty || selfMirrors || needsMode {
                var config: CGDisplayConfigRef?
                if CGBeginDisplayConfiguration(&config) == .success {
                    for other in mirrored { CGConfigureDisplayMirrorOfDisplay(config, other, kCGNullDirectDisplay) }
                    if selfMirrors { CGConfigureDisplayMirrorOfDisplay(config, id, kCGNullDirectDisplay) }
                    if needsMode, let target { CGConfigureDisplayWithDisplayMode(config, id, target, nil) }
                    let err = CGCompleteDisplayConfiguration(config, .forSession)
                    if err == .success { unmirrored += mirrored.count + (selfMirrors ? 1 : 0) }
                    if debug {
                        FileHandle.standardError.write(Data("vd \(attempt): mirrored=\(mirrored) self=\(selfMirrors) mode=\(target != nil) usable=\(target?.isUsableForDesktopGUI() ?? false) err=\(err.rawValue)\n".utf8))
                    }
                }
            }
            retina = isCurrent()
            if retina, mirrored.isEmpty, !selfMirrors, !settle || attempt >= 3 { break }
            usleep(100_000)
        }
        return (retina, unmirrored)
    }
}
