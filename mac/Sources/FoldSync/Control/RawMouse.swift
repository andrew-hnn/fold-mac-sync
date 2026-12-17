import CoreFoundation
import IOKit.hid

/// Universal Control's raw mouse input (docs/protocol.md "Universal Control"): the mice's own X/Y counts from
/// IOHIDManager, before macOS's acceleration, so the Fold's virtual mouse gets what a mouse plugged into it
/// would send and only Android accelerates. Needs Input Monitoring; without it ControlInput uses the
/// event tap's (accelerated) deltas. Runs on the run loop it is started on (the tap thread).
final class RawMouse {
    /// Run-loop thread: counts moved since the last call (one call per run-loop pass).
    var onMove: ((Int, Int) -> Void)?

    private var manager: IOHIDManager?
    private var runLoop: CFRunLoop?
    private var pendingX = 0
    private var pendingY = 0
    private var flushScheduled = false

    static var granted: Bool { IOHIDCheckAccess(kIOHIDRequestTypeListenEvent) == kIOHIDAccessTypeGranted }
    static var undetermined: Bool { IOHIDCheckAccess(kIOHIDRequestTypeListenEvent) == kIOHIDAccessTypeUnknown }

    /// Asks for Input Monitoring (macOS shows its prompt once). True if granted.
    @discardableResult
    static func requestAccess() -> Bool { IOHIDRequestAccess(kIOHIDRequestTypeListenEvent) }

    var isRunning: Bool { manager != nil }

    /// Starts listening to every mouse and pointing device on `rl`. False without Input Monitoring.
    @discardableResult
    func start(on rl: CFRunLoop) -> Bool {
        if manager != nil { return true }
        guard Self.granted else { return false }
        let m = IOHIDManagerCreate(kCFAllocatorDefault, IOOptionBits(kIOHIDOptionsTypeNone))
        let devices: [[String: Int]] = [
            [kIOHIDDeviceUsagePageKey: kHIDPage_GenericDesktop, kIOHIDDeviceUsageKey: kHIDUsage_GD_Mouse],
            [kIOHIDDeviceUsagePageKey: kHIDPage_GenericDesktop, kIOHIDDeviceUsageKey: kHIDUsage_GD_Pointer],
        ]
        IOHIDManagerSetDeviceMatchingMultiple(m, devices as CFArray)
        let elements: [[String: Int]] = [
            [kIOHIDElementUsagePageKey: kHIDPage_GenericDesktop, kIOHIDElementUsageKey: kHIDUsage_GD_X],
            [kIOHIDElementUsagePageKey: kHIDPage_GenericDesktop, kIOHIDElementUsageKey: kHIDUsage_GD_Y],
        ]
        IOHIDManagerSetInputValueMatchingMultiple(m, elements as CFArray)
        let ctx = Unmanaged.passUnretained(self).toOpaque()
        IOHIDManagerRegisterInputValueCallback(m, { ctx, _, _, value in
            guard let ctx else { return }
            Unmanaged<RawMouse>.fromOpaque(ctx).takeUnretainedValue().value(value)
        }, ctx)
        IOHIDManagerScheduleWithRunLoop(m, rl, CFRunLoopMode.commonModes.rawValue)
        guard IOHIDManagerOpen(m, IOOptionBits(kIOHIDOptionsTypeNone)) == kIOReturnSuccess else {
            IOHIDManagerUnscheduleFromRunLoop(m, rl, CFRunLoopMode.commonModes.rawValue)
            return false
        }
        manager = m
        runLoop = rl
        return true
    }

    func stop() {
        guard let m = manager, let rl = runLoop else { return }
        IOHIDManagerRegisterInputValueCallback(m, nil, nil)
        IOHIDManagerUnscheduleFromRunLoop(m, rl, CFRunLoopMode.commonModes.rawValue)
        IOHIDManagerClose(m, IOOptionBits(kIOHIDOptionsTypeNone))
        manager = nil
        runLoop = nil
        pendingX = 0
        pendingY = 0
    }

    private func value(_ v: IOHIDValue) {
        let e = IOHIDValueGetElement(v)
        // Absolute X/Y (tablets, some trackpad interfaces) aren't moves.
        guard IOHIDElementIsRelative(e) else { return }
        let n = IOHIDValueGetIntegerValue(v)
        guard n != 0 else { return }
        switch Int(IOHIDElementGetUsage(e)) {
        case kHIDUsage_GD_X: pendingX += n
        case kHIDUsage_GD_Y: pendingY += n
        default: return
        }
        // X and Y of one report arrive as two values: send them together, after this run-loop pass.
        guard !flushScheduled, let rl = runLoop else { return }
        flushScheduled = true
        CFRunLoopPerformBlock(rl, CFRunLoopMode.commonModes.rawValue) { [weak self] in
            guard let self else { return }
            self.flushScheduled = false
            let dx = self.pendingX, dy = self.pendingY
            self.pendingX = 0
            self.pendingY = 0
            if dx != 0 || dy != 0 { self.onMove?(dx, dy) }
        }
        CFRunLoopWakeUp(rl)
    }
}
