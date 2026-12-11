import AppKit
import FoldSyncCore

/// A click-through indicator of how far the first push has progressed.
@MainActor
final class ControlEdgeCue {
    struct State: Equatable, Sendable {
        let display: CGRect
        let side: ControlSide
        let fraction: Double
        let progress: Double
    }

    private lazy var panel: NSPanel = {
        let panel = NSPanel(contentRect: .zero, styleMask: [.borderless, .nonactivatingPanel],
                            backing: .buffered, defer: true)
        panel.backgroundColor = .clear
        panel.isOpaque = false
        panel.ignoresMouseEvents = true
        panel.hasShadow = false
        panel.hidesOnDeactivate = false
        panel.level = .statusBar
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .ignoresCycle]
        let content = NSView()
        content.wantsLayer = true
        content.layer?.borderColor = NSColor.white.withAlphaComponent(0.65).cgColor
        content.layer?.borderWidth = 1
        panel.contentView = content
        return panel
    }()

    func update(_ state: State?) {
        guard let state else {
            panel.orderOut(nil)
            return
        }

        let d = state.display
        let p = ControlGeometry.edgePoint(display: d, side: state.side, fraction: state.fraction)
        let inset: CGFloat = 2
        let thickness = 6 + 6 * state.progress
        let length = 52 + 28 * state.progress
        let vertical = state.side == .left || state.side == .right
        let width = vertical ? thickness : length
        let height = vertical ? length : thickness
        let x = min(d.maxX - width - inset, max(d.minX + inset, p.x - width / 2))
        let y = min(d.maxY - height - inset, max(d.minY + inset, p.y - height / 2))
        let originY = CGDisplayBounds(CGMainDisplayID()).maxY - y - height
        panel.contentView?.layer?.cornerRadius = thickness / 2
        panel.contentView?.layer?.backgroundColor = NSColor.controlAccentColor
            .withAlphaComponent(0.65 + 0.35 * state.progress).cgColor
        panel.setFrame(CGRect(x: x, y: originY, width: width, height: height), display: true)
        if !panel.isVisible { panel.orderFrontRegardless() }
    }
}
