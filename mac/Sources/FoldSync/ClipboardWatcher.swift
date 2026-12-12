import AppKit
import FoldSyncCore
import ImageIO
import UniformTypeIdentifiers

/// Polls NSPasteboard.general.changeCount every 0.5 s and reports new text, image, and file clips.
final class ClipboardWatcher: NSObject {
    /// Password managers mark items with these (see nspasteboard.org).
    static let ignoredTypes: Set<NSPasteboard.PasteboardType> = [
        NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"),
        NSPasteboard.PasteboardType("org.nspasteboard.TransientType"),
    ]

    var onChange: (() -> Void)?
    var imagesEnabled: (() -> Bool)?
    var filesEnabled: (() -> Bool)?
    var onImage: ((Data, String) -> Void)?
    var onFile: ((URL) -> Void)?
    var onText: ((String) -> Void)?

    private var timer: Timer?
    private var lastChangeCount = NSPasteboard.general.changeCount

    func start() {
        guard timer == nil else { return }
        // Do not send whatever was already on the clipboard at launch.
        lastChangeCount = NSPasteboard.general.changeCount
        let t = Timer(timeInterval: 0.5, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        t.tolerance = 0.1
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    func stop() {
        timer?.invalidate()
        timer = nil
    }

    func ignoreCurrent() {
        lastChangeCount = NSPasteboard.general.changeCount
    }

    @objc private func tick() {
        let pb = NSPasteboard.general
        let count = pb.changeCount
        guard count != lastChangeCount else { return }
        lastChangeCount = count

        onChange?()
        let types = Set(pb.types ?? [])
        guard types.isDisjoint(with: Self.ignoredTypes) else { return }
        if types.contains(.fileURL) {
            if filesEnabled?() == true {
                let urls = pb.readObjects(forClasses: [NSURL.self],
                                          options: [.urlReadingFileURLsOnly: true]) as? [URL] ?? []
                if urls.count == 1 { onFile?(urls[0]) }
            }
            return
        }
        if imagesEnabled?() == true, !types.contains(.fileURL) {
            let limit = TransferProtocol.Purpose.clipboard.maxLength
            for (type, mime) in [(NSPasteboard.PasteboardType.png, "image/png"), (NSPasteboard.PasteboardType(UTType.jpeg.identifier), "image/jpeg")] {
                if types.contains(type), let data = pb.data(forType: type), data.count <= limit {
                    onImage?(data, mime)
                    return
                }
            }
            if types.contains(.tiff), let tiff = pb.data(forType: .tiff), tiff.count <= limit {
                DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                    guard let source = CGImageSourceCreateWithData(tiff as CFData, nil),
                          let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                          let width = properties[kCGImagePropertyPixelWidth] as? Int,
                          let height = properties[kCGImagePropertyPixelHeight] as? Int,
                          width > 0, height > 0, width <= 16384, height <= 16384,
                          width * height <= 64 * 1024 * 1024,
                          let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return }
                    let data = NSMutableData()
                    guard let destination = CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil)
                    else { return }
                    CGImageDestinationAddImage(destination, image, nil)
                    guard CGImageDestinationFinalize(destination), data.length <= limit else { return }
                    let png = data as Data
                    DispatchQueue.main.async {
                        guard NSPasteboard.general.changeCount == count else { return }
                        self?.onImage?(png, "image/png")
                    }
                }
                return
            }
        }
        guard let text = pb.string(forType: .string), !text.isEmpty else { return }
        onText?(text)
    }
}
