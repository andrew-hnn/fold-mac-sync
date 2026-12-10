import CGVirtualDisplayBridge
import CoreGraphics
import Foundation

/// Extend mode's virtual display lives in a child process (this same binary, run with
/// `--virtual-display <w> <h> <dpi>`). Two measured quirks of the private API make that the safe shape:
/// - Once a virtual display's mode is changed (needed to pick the Retina mode), releasing the
///   CGVirtualDisplay no longer removes it; only process exit does. Killing the child always does.
/// - CoreGraphics caches display modes per process, so the process that creates a display must not
///   have enumerated displays before. A fresh child never has.
/// The child prints `ok <displayID>` (or `error <reason>`) on stdout and exits when its stdin closes,
/// so it cannot outlive FoldSync.
final class VirtualDisplayHost {
    static let argument = "--virtual-display"

    private var process: Process?
    private var stdinPipe: Pipe?
    private(set) var displayID: CGDirectDisplayID = 0

    /// Starts the child and waits (up to 8 s) for the display to exist. Call off the main thread.
    func open(width: Int, height: Int, dpi: Int) throws -> CGDirectDisplayID {
        close()
        guard let exe = Bundle.main.executableURL else { throw ScreenError("no executable path") }
        let p = Process()
        p.executableURL = exe
        p.arguments = [Self.argument, "\(width)", "\(height)", "\(dpi)"]
        let out = Pipe(), inp = Pipe()
        p.standardOutput = out
        p.standardInput = inp
        try p.run()
        process = p
        stdinPipe = inp

        let deadline = Date().addingTimeInterval(8)
        var buffer = Data()
        let fh = out.fileHandleForReading
        while Date() < deadline {
            let chunk = fh.availableData // blocks until data or EOF
            if chunk.isEmpty { break }
            buffer.append(chunk)
            if let nl = buffer.firstIndex(of: 0x0A) {
                let line = String(decoding: buffer[..<nl], as: UTF8.self)
                let parts = line.split(separator: " ")
                if parts.first == "ok", parts.count >= 2, let id = UInt32(parts[1]) {
                    displayID = id
                    appLog.info("virtual display \(id, privacy: .public): \(line, privacy: .public)")
                    return id
                }
                close()
                throw ScreenError("virtual display: \(line)")
            }
        }
        close()
        throw ScreenError("virtual display helper did not answer")
    }

    func close() {
        if let p = process, p.isRunning { p.terminate() }
        try? stdinPipe?.fileHandleForWriting.close()
        process = nil
        stdinPipe = nil
        displayID = 0
    }

    deinit { close() }
}

struct ScreenError: Error, CustomStringConvertible {
    let description: String
    init(_ d: String) { description = d }
}

/// Child-process side. Never returns.
enum VirtualDisplayHelper {
    static func run(_ args: [String]) -> Never {
        func reply(_ s: String) {
            FileHandle.standardOutput.write(Data((s + "\n").utf8))
        }
        guard args.count >= 3, let w = Int(args[0]), let h = Int(args[1]), let dpi = Int(args[2]),
              (64...16384).contains(w), (64...16384).contains(h) else {
            reply("error bad arguments")
            exit(2)
        }
        let descriptor = CGVirtualDisplayDescriptor()
        descriptor.queue = DispatchQueue(label: "foldsync.virtual-display")
        descriptor.name = "Galaxy Z Fold (FoldSync)"
        descriptor.maxPixelsWide = UInt32(w)
        descriptor.maxPixelsHigh = UInt32(h)
        let d = Double(max(dpi, 100))
        descriptor.sizeInMillimeters = CGSize(width: Double(w) / d * 25.4, height: Double(h) / d * 25.4)
        // Stable identity per size, so macOS remembers the arrangement (and writes few ColorSync profiles).
        descriptor.vendorID = 0xF01D
        descriptor.productID = 0x5C2E
        descriptor.serialNum = UInt32(truncatingIfNeeded: (w & 0xFFFF) << 16 | (h & 0xFFFF))
        descriptor.terminationHandler = { _, _ in exit(0) }

        guard let display = CGVirtualDisplay(descriptor: descriptor) else {
            reply("error CGVirtualDisplay init failed")
            exit(1)
        }
        // HiDPI: a mode of (w/2 x h/2) points with hiDPI on yields "w/2 x h/2 points at w x h pixels"
        // (within maxPixels), so text is the Fold's normal size. Measured on macOS 27; a (w x h) mode
        // only gets low-resolution variants.
        let settings = CGVirtualDisplaySettings()
        settings.hiDPI = 1
        settings.modes = [CGVirtualDisplayMode(width: UInt(w / 2), height: UInt(h / 2), refreshRate: 60)]
        guard display.apply(settings) else {
            reply("error applySettings rejected \(w)x\(h)")
            exit(1)
        }
        let id = display.displayID

        // macOS puts a new display in a mirror set with the built-in one (the Mac's screen then shows a
        // copy at the Fold's size). Extend mode needs a separate display: take every display out of
        // mirroring that involves this one, and pick the HiDPI mode, in one configuration.
        var retina = false
        let opts = [kCGDisplayShowDuplicateLowResolutionModes: kCFBooleanTrue] as CFDictionary
        var unmirrored = 0
        for attempt in 0..<20 {
            var count: UInt32 = 0
            CGGetOnlineDisplayList(0, nil, &count)
            var ids = [CGDirectDisplayID](repeating: 0, count: Int(count))
            CGGetOnlineDisplayList(count, &ids, &count)
            let mirrored = ids.filter { $0 != id && CGDisplayMirrorsDisplay($0) == id }
            let selfMirrors = CGDisplayMirrorsDisplay(id) != kCGNullDirectDisplay
            let mode = (CGDisplayCopyAllDisplayModes(id, opts) as? [CGDisplayMode])?
                .first { $0.pixelWidth == w && $0.pixelHeight == h && $0.width == w / 2 }
            let needsMode = mode != nil && CGDisplayCopyDisplayMode(id)?.width != w / 2
            if !mirrored.isEmpty || selfMirrors || needsMode {
                var config: CGDisplayConfigRef?
                if CGBeginDisplayConfiguration(&config) == .success {
                    for other in mirrored { CGConfigureDisplayMirrorOfDisplay(config, other, kCGNullDirectDisplay) }
                    if selfMirrors { CGConfigureDisplayMirrorOfDisplay(config, id, kCGNullDirectDisplay) }
                    if needsMode, let mode { CGConfigureDisplayWithDisplayMode(config, id, mode, nil) }
                    if CGCompleteDisplayConfiguration(config, .forSession) == .success {
                        unmirrored += mirrored.count + (selfMirrors ? 1 : 0)
                    }
                }
            }
            retina = CGDisplayCopyDisplayMode(id)?.width == w / 2
            // macOS may mirror the display a moment after it appears: check a few times.
            if retina, attempt >= 3, mirrored.isEmpty, !selfMirrors { break }
            usleep(100_000)
        }
        reply("ok \(id) \(w)x\(h) retina=\(retina) unmirrored=\(unmirrored)")

        // Exit when the parent closes our stdin (or dies).
        DispatchQueue.global().async {
            let fh = FileHandle.standardInput
            while !fh.availableData.isEmpty {}
            exit(0)
        }
        withExtendedLifetime(display) { dispatchMain() }
    }
}
