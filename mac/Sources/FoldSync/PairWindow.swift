import AppKit
import CoreImage
import SwiftUI

/// Plain AppKit window hosting the QR view (avoids a SwiftUI Window scene opening at launch).
@MainActor
final class PairWindowController {
    private var window: NSWindow?

    func show(state: AppState) {
        if window == nil {
            let hosting = NSHostingController(rootView: PairView().environmentObject(state))
            let w = NSWindow(contentViewController: hosting)
            w.title = "Pair new phone"
            w.styleMask = [.titled, .closable]
            w.isReleasedWhenClosed = false
            w.center()
            window = w
        }
        NSApplication.shared.activate(ignoringOtherApps: true)
        window?.makeKeyAndOrderFront(nil)
    }
}

struct PairView: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        VStack(spacing: 14) {
            if let error = state.pairError {
                Text(error).multilineTextAlignment(.center)
                Button("Try Again") { state.startPairing() }
            } else if case .paired(let name) = state.pairing {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 48))
                    .foregroundStyle(.green)
                Text("Paired with \(name)").font(.headline)
                Text("You can close this window.").foregroundStyle(.secondary)
            } else if let uri = state.pairURI, let image = QRCode.image(for: uri) {
                Image(nsImage: image)
                    .interpolation(.none)
                    .resizable()
                    .frame(width: 260, height: 260)
                Text("Scan with Bridge on your Fold").font(.headline)
                Text("Bluetooth: \(state.bleText). Pairing completes when the phone says hello.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            } else {
                Text("Choose \"Pair new phone\" in the menu bar to show a code.")
                    .foregroundStyle(.secondary)
            }
        }
        .padding(24)
        .frame(width: 340)
    }
}

enum QRCode {
    static func image(for string: String, scale: CGFloat = 10) -> NSImage? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
        filter.setValue(Data(string.utf8), forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let output = filter.outputImage?
            .transformed(by: CGAffineTransform(scaleX: scale, y: scale)) else { return nil }
        guard let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return NSImage(cgImage: cg, size: NSSize(width: output.extent.width, height: output.extent.height))
    }
}
