import ApplicationServices
import CoreGraphics
import FoldSyncCore
import Foundation

/// Extend mode: turns the Fold's touches into mouse events on the virtual display. Posting events
/// needs the Accessibility permission (asked once, the first time a session starts).
final class InputPoster {
    private var buttonDown = false
    private var lastClickAt = Date.distantPast
    private var lastClickPoint = CGPoint.zero
    private var clickCount = 0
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

    func releaseButton(display: CGDirectDisplayID) {
        if buttonDown { buttonDown = false; post(.leftMouseUp, at: lastClickPoint) }
    }

    private func point(x: Float, y: Float, display: CGDirectDisplayID) -> CGPoint {
        let b = CGDisplayBounds(display)
        let cx = min(max(Double(x), 0), 1), cy = min(max(Double(y), 0), 1)
        return CGPoint(x: b.minX + cx * (b.width - 1), y: b.minY + cy * (b.height - 1))
    }

    private func post(_ type: CGEventType, at p: CGPoint) {
        guard let e = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: p, mouseButton: .left) else { return }
        if type == .leftMouseDown || type == .leftMouseUp {
            e.setIntegerValueField(.mouseEventClickState, value: Int64(clickCount))
        }
        e.post(tap: .cghidEventTap)
    }
}
