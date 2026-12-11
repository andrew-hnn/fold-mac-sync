import ApplicationServices
import CoreGraphics
import FoldSyncCore
import Foundation
import IOKit.hidsystem

/// Extend mode: turns Fold touch and S Pen input into events on the selected Mac display. Posting events
/// needs the Accessibility permission (asked once, the first time a session starts).
final class InputPoster {
    private var buttonDown = false
    private var lastPoint = CGPoint.zero
    private var penTool: TouchEvent.Pen.Tool?
    private static let tabletDeviceID: Int64 = 0xF01D
    private var lastClickAt = Date.distantPast
    private var lastClickPoint = CGPoint.zero
    private var clickCount = 0
    private var penEventNumber: Int64 = 0
    private var strokePressure: ClosedRange<Double>?
    private var strokeMaxTilt = 0.0
    private var scrollRemainder = (x: 0.0, y: 0.0)

    /// Points per scroll notch (the Fold sends 1 notch per 60 px of finger travel = 30 points at 2x).
    private static let pointsPerNotch = 30.0

    static func ensurePermission() {
        if !CGPreflightPostEventAccess() {
            appLog.info("asking for Accessibility (post events)")
            _ = CGRequestPostEventAccess()
        }
    }

    func touch(_ t: TouchEvent, display: CGDirectDisplayID) {
        let p = point(x: t.x, y: t.y, display: display)
        if let pen = t.pen {
            postPen(t.action, pen: pen, at: p)
            return
        }
        if penTool != nil { releaseButton() }
        lastPoint = p
        switch t.action {
        case .down:
            let now = Date()
            if now.timeIntervalSince(lastClickAt) < 0.4, hypot(p.x - lastClickPoint.x, p.y - lastClickPoint.y) < 8 {
                clickCount += 1
            } else {
                clickCount = 1
            }
            lastClickAt = now
            lastClickPoint = p
            buttonDown = true
            post(.leftMouseDown, at: p)
        case .move:
            post(buttonDown ? .leftMouseDragged : .mouseMoved, at: p)
        case .up, .cancel:
            guard buttonDown else { return }
            buttonDown = false
            post(.leftMouseUp, at: p)
        case .hover, .proximityExit:
            break
        }
    }

    private func postPen(_ action: ScreenProto.TouchAction, pen: TouchEvent.Pen, at p: CGPoint) {
        if action == .proximityExit {
            if !buttonDown { leavePenProximity(at: p) }
            return
        }
        if action == .cancel {
            releaseButton()
            return
        }
        if penTool != pen.tool {
            releaseButton()
            penProximity(pen.tool, entering: true, at: p)
            penTool = pen.tool
            if action == .down { post(.mouseMoved, at: p, tabletPressure: 0) }
        }
        lastPoint = p
        let type: CGEventType
        switch action {
        case .down:
            buttonDown = true
            clickCount = 1
            penEventNumber = penEventNumber % 65_534 + 1
            strokePressure = nil
            strokeMaxTilt = 0
            type = .leftMouseDown
        case .move:
            guard buttonDown else { return }
            type = .leftMouseDragged
        case .up:
            guard buttonDown else { return }
            buttonDown = false
            type = .leftMouseUp
        case .hover:
            guard !buttonDown else { return }
            type = .mouseMoved
        case .proximityExit, .cancel:
            return
        }
        let pressure = buttonDown ? min(max(Double(pen.pressure), 0), 1) : 0
        let tilt = sin(min(max(Double(pen.tilt), 0), .pi / 2))
        let tiltX = tilt * sin(Double(pen.orientation))
        let tiltY = tilt * cos(Double(pen.orientation))
        if buttonDown {
            let prior = strokePressure ?? pressure...pressure
            strokePressure = min(prior.lowerBound, pressure)...max(prior.upperBound, pressure)
            strokeMaxTilt = max(strokeMaxTilt, tilt)
        }
        // One event per sample. AppKit exposes pressure on tablet-tagged mouse events.
        post(type, at: p, tabletPressure: pressure, tiltX: tiltX, tiltY: tiltY)
        if action == .up, let range = strokePressure {
            appLog.info("S Pen stroke: pressure \(range.lowerBound, privacy: .public)–\(range.upperBound, privacy: .public), peak tilt \(self.strokeMaxTilt, privacy: .public)")
            strokePressure = nil
        }
    }

    private func penProximity(_ tool: TouchEvent.Pen.Tool, entering: Bool, at p: CGPoint) {
        guard let event = CGEvent(source: nil) else { return }
        event.type = .tabletProximity
        event.location = p
        event.setIntegerValueField(.tabletProximityEventDeviceID, value: Self.tabletDeviceID)
        let pointerType = Int64(tool == .eraser ? NX_TABLET_POINTER_ERASER : NX_TABLET_POINTER_PEN)
        event.setIntegerValueField(.tabletProximityEventTabletID, value: Self.tabletDeviceID)
        event.setIntegerValueField(.tabletProximityEventSystemTabletID, value: Self.tabletDeviceID)
        event.setIntegerValueField(.tabletProximityEventPointerID, value: pointerType)
        event.setIntegerValueField(.tabletProximityEventVendorUniqueID, value: Self.tabletDeviceID)
        event.setIntegerValueField(.tabletProximityEventPointerType, value: pointerType)
        event.setIntegerValueField(.tabletProximityEventVendorPointerType, value: pointerType)
        event.setIntegerValueField(.tabletProximityEventVendorPointerSerialNumber, value: Self.tabletDeviceID)
        let capabilities = NX_TABLET_CAPABILITY_DEVICEIDMASK | NX_TABLET_CAPABILITY_ABSXMASK
            | NX_TABLET_CAPABILITY_ABSYMASK | NX_TABLET_CAPABILITY_BUTTONSMASK
            | NX_TABLET_CAPABILITY_PRESSUREMASK | NX_TABLET_CAPABILITY_TILTXMASK | NX_TABLET_CAPABILITY_TILTYMASK
        event.setIntegerValueField(.tabletProximityEventCapabilityMask, value: Int64(capabilities))
        event.setIntegerValueField(.tabletProximityEventEnterProximity, value: entering ? 1 : 0)
        event.post(tap: .cghidEventTap)
        appLog.info("S Pen proximity \(entering ? "entered" : "exited", privacy: .public)")
    }

    private func leavePenProximity(at p: CGPoint) {
        guard let tool = penTool else { return }
        penProximity(tool, entering: false, at: p)
        penTool = nil
    }

    func shortcut(_ shortcut: ScreenProto.DisplayShortcut) {
        let key: CGKeyCode
        let flags: CGEventFlags
        switch shortcut {
        case .undo: (key, flags) = (6, .maskCommand) // ANSI Z
        case .redo: (key, flags) = (6, [.maskCommand, .maskShift])
        case .escape: (key, flags) = (53, [])
        case .paint: (key, flags) = (11, []) // B
        case .erase: (key, flags) = (14, []) // E
        case .smallerBrush: (key, flags) = (33, []) // [
        case .largerBrush: (key, flags) = (30, []) // ]
        }
        for down in [true, false] {
            guard let event = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down) else { continue }
            event.flags = flags
            event.post(tap: .cghidEventTap)
        }
    }

    func scroll(_ s: ScrollEvent, display: CGDirectDisplayID) {
        let p = point(x: s.x, y: s.y, display: display)
        // Positive wheel1 = up, positive wheel2 = left (CGEvent); the protocol's dx is positive = right.
        let y = Double(s.dy) * Self.pointsPerNotch + scrollRemainder.y
        let x = -Double(s.dx) * Self.pointsPerNotch + scrollRemainder.x
        let iy = Int32(y.rounded(.towardZero)), ix = Int32(x.rounded(.towardZero))
        scrollRemainder = (x - Double(ix), y - Double(iy))
        guard iy != 0 || ix != 0,
              let e = CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: iy, wheel2: ix, wheel3: 0)
        else { return }
        e.location = p
        e.post(tap: .cghidEventTap)
    }

    func releaseButton() {
        if buttonDown {
            buttonDown = false
            post(.leftMouseUp, at: lastPoint, tabletPressure: penTool == nil ? nil : 0)
        }
        strokePressure = nil
        leavePenProximity(at: lastPoint)
    }

    private func point(x: Float, y: Float, display: CGDirectDisplayID) -> CGPoint {
        let b = CGDisplayBounds(display)
        let cx = min(max(Double(x), 0), 1), cy = min(max(Double(y), 0), 1)
        return CGPoint(x: b.minX + cx * (b.width - 1), y: b.minY + cy * (b.height - 1))
    }

    private func post(
        _ type: CGEventType, at p: CGPoint, tabletPressure: Double? = nil, tiltX: Double = 0, tiltY: Double = 0
    ) {
        guard let e = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: .left) else { return }
        if type == .leftMouseDown || type == .leftMouseUp {
            e.setIntegerValueField(.mouseEventClickState, value: Int64(clickCount))
        }
        if let pressure = tabletPressure {
            e.setIntegerValueField(.mouseEventSubtype, value: 1) // kCGEventMouseSubtypeTabletPoint
            if type != .mouseMoved { e.setIntegerValueField(.mouseEventNumber, value: penEventNumber) }
            e.setDoubleValueField(.mouseEventPressure, value: pressure)
            populateTabletFields(e, at: p, pressure: pressure, tiltX: tiltX, tiltY: tiltY)
        }
        e.post(tap: .cghidEventTap)
    }

    private func populateTabletFields(
        _ event: CGEvent, at p: CGPoint, pressure: Double, tiltX: Double, tiltY: Double
    ) {
        event.setIntegerValueField(.tabletEventDeviceID, value: Self.tabletDeviceID)
        event.setIntegerValueField(.tabletEventPointButtons, value: buttonDown ? 1 : 0)
        event.setIntegerValueField(.tabletEventPointX, value: Int64(p.x.rounded()))
        event.setIntegerValueField(.tabletEventPointY, value: Int64(p.y.rounded()))
        event.setDoubleValueField(.tabletEventPointPressure, value: pressure)
        event.setDoubleValueField(.tabletEventTiltX, value: tiltX)
        event.setDoubleValueField(.tabletEventTiltY, value: tiltY)
    }
}
