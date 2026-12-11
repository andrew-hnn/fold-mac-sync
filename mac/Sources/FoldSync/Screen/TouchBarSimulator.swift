import AppKit
import CoreImage
import FoldSyncCore
import ObjectiveC
import ScreenCaptureKit
import Security

/// Runs the Apple simulator in a child so Xcode's private frameworks stay out of Fold Sync's GUI process.
final class TouchBarSimulator {
    static let argument = "--touch-bar-helper"
    static let maximumImageBytes = 512 * 1024
    private let process = Process()
    private let input = Pipe()
    private let output = Pipe()

    static func installedXcode() -> URL? {
        guard #available(macOS 14.4, *) else { return nil }
        let workspace = NSWorkspace.shared
        return workspace.urlsForApplications(withBundleIdentifier: "com.apple.dt.Xcode").first {
            FileManager.default.fileExists(atPath: service(in: $0).path)
        }
    }

    fileprivate static func kit(in xcode: URL) -> URL {
        xcode.appendingPathComponent("Contents/Frameworks/IDEKit.framework/Versions/A")
    }

    fileprivate static func service(in xcode: URL) -> URL {
        kit(in: xcode).appendingPathComponent("XPCServices/IDETouchBarSimulatorService.xpc")
    }

    init(xcode: URL, display: CGDirectDisplayID, onImage: @escaping (Data) -> Void,
         onExit: @escaping () -> Void) throws {
        guard let exe = Bundle.main.executableURL else { throw ScreenError("no executable path") }
        process.executableURL = exe
        process.arguments = [Self.argument, xcode.path, String(display)]
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        try process.run()
        let reader = output.fileHandleForReading
        DispatchQueue.global(qos: .userInitiated).async {
            while let header = Self.readExactly(4, from: reader) {
                let size = header.reduce(0) { ($0 << 8) | Int($1) }
                guard (1...Self.maximumImageBytes).contains(size), let data = Self.readExactly(size, from: reader) else { break }
                onImage(data)
            }
            onExit()
        }
    }

    func sendTouch(_ payload: Data) {
        guard process.isRunning, payload.count == 10 else { return }
        try? input.fileHandleForWriting.write(contentsOf: payload)
    }

    func close() {
        try? input.fileHandleForWriting.close()
        if process.isRunning { process.terminate() }
    }

    deinit { close() }

    fileprivate static func readExactly(_ size: Int, from handle: FileHandle) -> Data? {
        var result = Data()
        while result.count < size {
            guard let bytes = try? handle.read(upToCount: size - result.count), !bytes.isEmpty else { return nil }
            result.append(bytes)
        }
        return result
    }
}

@available(macOS 14.4, *)
@MainActor
enum TouchBarSimulatorHelper {
    private typealias ControllerFactory = @convention(c) (AnyClass, Selector) -> Unmanaged<AnyObject>?

    static func run(xcode: URL, display: CGDirectDisplayID) -> Never {
        let app = NSApplication.shared
        app.setActivationPolicy(.accessory)
        let library = TouchBarSimulator.kit(in: xcode).appendingPathComponent("IDEKit")
        let simulatorService = TouchBarSimulator.service(in: xcode)
        guard appleSigned(library), appleSigned(simulatorService),
              dlopen(library.path, RTLD_LAZY | RTLD_LOCAL) != nil,
              let cls = NSClassFromString("IDETouchBarSimulatorHostWindowController") else {
            appLog.error("Touch Bar: could not load Apple's simulator")
            exit(1)
        }
        let selector = NSSelectorFromString("simulatorHostWindowController")
        guard let method = class_getClassMethod(cls, selector) else { exit(1) }
        let factory = unsafeBitCast(method_getImplementation(method), to: ControllerFactory.self)
        guard let controller = factory(cls, selector)?.takeUnretainedValue() as? NSWindowController,
              let window = controller.window else { exit(1) }
        let deadline = Date().addingTimeInterval(2)
        while !park(window, on: display) {
            if Date() >= deadline {
                appLog.error("Touch Bar: hidden display not visible to AppKit")
                exit(1)
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.05))
        }
        controller.showWindow(nil)
        guard park(window, on: display) else {
            appLog.error("Touch Bar: hidden display disappeared while opening the window")
            exit(1)
        }
        window.orderFrontRegardless()
        let displayObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.didChangeScreenParametersNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated {
                if !park(window, on: display) {
                    appLog.error("Touch Bar: hidden display disconnected")
                    exit(1)
                }
            }
        }
        let observer = NotificationCenter.default.addObserver(
            forName: NSWindow.willCloseNotification, object: window, queue: .main
        ) { _ in exit(0) }
        let input = SimulatorTouch(window: window)
        DispatchQueue.global(qos: .userInteractive).async {
            while let data = TouchBarSimulator.readExactly(10, from: .standardInput) {
                guard let touch = TouchEvent(payload: data) else { continue }
                DispatchQueue.main.async { input.handle(touch) }
            }
            exit(0)
        }
        let capture = SimulatorCapture()
        Task {
            do { try await capture.start(window: window) }
            catch {
                appLog.error("Touch Bar: capture failed: \(String(describing: error), privacy: .public)")
                exit(1)
            }
        }
        withExtendedLifetime((controller, capture, observer, displayObserver)) { app.run() }
        exit(0)
    }

    private static func park(_ window: NSWindow, on display: CGDirectDisplayID) -> Bool {
        guard CGDisplayIsActive(display) != 0 else { return false }
        let main = CGDisplayBounds(CGMainDisplayID())
        let bounds = CGDisplayBounds(display)
        guard !bounds.isEmpty, !main.intersects(bounds) else { return false }
        window.setFrameOrigin(CGPoint(x: bounds.midX - window.frame.width / 2,
                                      y: main.maxY - bounds.midY - window.frame.height / 2))
        return true
    }

    private static func appleSigned(_ url: URL) -> Bool {
        var code: SecStaticCode?
        var requirement: SecRequirement?
        return SecStaticCodeCreateWithPath(url as CFURL, [], &code) == errSecSuccess &&
            SecRequirementCreateWithString("anchor apple" as CFString, [], &requirement) == errSecSuccess &&
            code.map { SecStaticCodeCheckValidity($0, [], requirement) == errSecSuccess } == true
    }
}

@MainActor
private final class SimulatorTouch {
    private let window: NSWindow
    private var pressed = false
    private var eventNumber: Int64 = 0
    private var priorCursor: CGPoint?

    init(window: NSWindow) { self.window = window }

    func handle(_ touch: TouchEvent) {
        guard window.isVisible, let mainScreen = NSScreen.screens.first else { return }
        let type: CGEventType
        switch touch.action {
        case .down:
            guard !pressed else { return }
            eventNumber = eventNumber % 65_534 + 1
            priorCursor = CGEvent(source: nil)?.location
            pressed = true
            type = .leftMouseDown
        case .move:
            guard pressed else { return }
            type = .leftMouseDragged
        case .up, .cancel:
            guard pressed else { return }
            pressed = false
            type = .leftMouseUp
        case .hover, .proximityExit:
            return
        }
        let bounds = window.contentLayoutRect
        let local = CGPoint(
            x: bounds.minX + CGFloat(touch.x) * max(1, bounds.width - 1),
            y: bounds.minY + (1 - CGFloat(touch.y)) * max(1, bounds.height - 1)
        )
        let screen = window.convertPoint(toScreen: local)
        let target = CGPoint(x: screen.x, y: mainScreen.frame.maxY - screen.y)
        if touch.action == .down {
            CGEvent(mouseEventSource: nil, mouseType: .mouseMoved, mouseCursorPosition: target, mouseButton: .left)?
                .post(tap: .cghidEventTap)
        }
        guard let event = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: target, mouseButton: .left)
        else { return }
        event.setIntegerValueField(.mouseEventNumber, value: eventNumber)
        event.setIntegerValueField(.mouseEventClickState, value: 1)
        // AppKit's remote simulator view receives mouse events routed by WindowServer.
        event.post(tap: .cghidEventTap)
        if !pressed, let cursor = priorCursor {
            priorCursor = nil
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [weak self] in
                guard let self, !self.pressed, let current = CGEvent(source: nil)?.location,
                      hypot(current.x - target.x, current.y - target.y) < 2 else { return }
                CGWarpMouseCursorPosition(cursor)
            }
        }
    }

}

@available(macOS 14.4, *)
private final class SimulatorCapture: NSObject, SCStreamOutput, SCStreamDelegate {
    private let queue = DispatchQueue(label: "foldsync.touch-bar.capture")
    private let ci = CIContext()
    private var stream: SCStream?
    private var contentHeight = 0.0
    private var lastImage: Data?

    @MainActor
    func start(window: NSWindow) async throws {
        let content = try await SCShareableContent.currentProcess
        guard let source = content.windows.first(where: { $0.windowID == window.windowNumber }) else {
            throw ScreenError("Touch Bar window not visible")
        }
        contentHeight = window.contentLayoutRect.height / window.frame.height
        let config = SCStreamConfiguration()
        config.width = Int(window.frame.width * 2)
        config.height = Int(window.frame.height * 2)
        config.minimumFrameInterval = CMTime(value: 1, timescale: 24)
        config.pixelFormat = kCVPixelFormatType_32BGRA
        config.showsCursor = false
        config.ignoreShadowsSingleWindow = true
        let stream = SCStream(filter: SCContentFilter(desktopIndependentWindow: source), configuration: config, delegate: self)
        try stream.addStreamOutput(self, type: .screen, sampleHandlerQueue: queue)
        self.stream = stream
        try await stream.startCapture()
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen, let buffer = sample.imageBuffer,
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              attachments.first?[.status] as? Int == SCFrameStatus.complete.rawValue else { return }
        let image = CIImage(cvPixelBuffer: buffer)
        var crop = image.extent
        crop.size.height = (crop.height * contentHeight).rounded()
        let content = image.cropped(to: crop)
        guard let jpeg = ci.jpegRepresentation(of: content, colorSpace: CGColorSpaceCreateDeviceRGB(), options: [:]),
              jpeg.count <= TouchBarSimulator.maximumImageBytes, jpeg != lastImage else { return }
        lastImage = jpeg
        var size = UInt32(jpeg.count).bigEndian
        var packet = withUnsafeBytes(of: &size) { Data($0) }
        packet.append(jpeg)
        do { try FileHandle.standardOutput.write(contentsOf: packet) }
        catch { exit(0) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) { exit(1) }
}
