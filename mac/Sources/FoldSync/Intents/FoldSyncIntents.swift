// App Intents: FoldSync's actions for Siri, Shortcuts and Spotlight ("Send my clipboard to my Fold with FoldSync").
//
// They run inside FoldSync (launched in the background if needed) and use the same code paths as the menu.
// The system only finds them through Contents/Resources/Metadata.appintents, which scripts/bundle.sh generates
// with appintentsmetadataprocessor (SwiftPM doesn't), so they exist only in bundle.sh builds.
import AppIntents
import AppKit
import FoldSyncCore
import Foundation

// MARK: - Shared

enum FoldIntentError: Error, CustomLocalizedStringResourceConvertible {
    case notRunning
    case notPaired
    case notConnected
    case emptyClipboard
    case tooLarge
    case transfersUnavailable
    case unreadableFile

    var localizedStringResource: LocalizedStringResource {
        switch self {
        case .notRunning: return "FoldSync didn't start. Open FoldSync and try again."
        case .notPaired: return "FoldSync isn't paired with a phone yet."
        case .notConnected: return "Your Fold isn't connected. Check that its Bluetooth is on and FoldSync is running on it."
        case .emptyClipboard: return "There's no text on the clipboard."
        case .tooLarge: return "That's too much text to send (the limit is 32 KB)."
        case .transfersUnavailable: return "Your Fold can't receive files right now. Update FoldSync on the phone or check Wi-Fi."
        case .unreadableFile: return "FoldSync couldn't read that file."
        }
    }
}

@MainActor
enum FoldIntentSupport {
    /// FoldSync's state. An intent can launch the app, and the state appears once SwiftUI builds the menu bar scene.
    static func state() async throws -> AppState {
        for _ in 0..<40 {
            if let state = AppState.current { return state }
            try? await Task.sleep(nanoseconds: 125_000_000)
        }
        throw FoldIntentError.notRunning
    }

    /// The state once the Bluetooth link is up (it can take a few seconds after launch).
    static func connectedState() async throws -> AppState {
        let state = try await state()
        if case .unpaired = state.pairing { throw FoldIntentError.notPaired }
        guard await state.waitUntilConnected() else { throw FoldIntentError.notConnected }
        return state
    }

    static func phoneName(_ state: AppState) -> String {
        if case .paired(let name) = state.pairing { return name }
        return "your Fold"
    }
}

// MARK: - Clipboard and text

struct SendClipboardToFoldIntent: AppIntent {
    static let title: LocalizedStringResource = "Send Clipboard to Fold"
    static let description = IntentDescription("Puts the text on this Mac's clipboard on your Fold's clipboard.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let text = NSPasteboard.general.string(forType: .string), !text.isEmpty else {
            throw FoldIntentError.emptyClipboard
        }
        let state = try await FoldIntentSupport.connectedState()
        guard text.utf8.count <= FoldSyncProtocol.maxClipBytes else { throw FoldIntentError.tooLarge }
        guard state.sendTextToFold(text) else { throw FoldIntentError.notConnected }
        return .result(dialog: "Sent the clipboard to \(FoldIntentSupport.phoneName(state)).")
    }
}

struct SendTextToFoldIntent: AppIntent {
    static let title: LocalizedStringResource = "Send Text to Fold"
    static let description = IntentDescription("Puts text on your Fold's clipboard, ready to paste.")

    @Parameter(title: "Text", requestValueDialog: "What should I send to your Fold?")
    var text: String

    static var parameterSummary: some ParameterSummary {
        Summary("Send \(\.$text) to Fold")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard !text.isEmpty else { throw FoldIntentError.emptyClipboard }
        guard text.utf8.count <= FoldSyncProtocol.maxClipBytes else { throw FoldIntentError.tooLarge }
        let state = try await FoldIntentSupport.connectedState()
        guard state.sendTextToFold(text) else { throw FoldIntentError.notConnected }
        return .result(dialog: "Sent it to \(FoldIntentSupport.phoneName(state))'s clipboard.")
    }
}

struct SendFileToFoldIntent: AppIntent {
    static let title: LocalizedStringResource = "Send File to Fold"
    static let description = IntentDescription("Sends a file to your Fold over Wi-Fi. It's saved in the phone's Downloads.")

    @Parameter(title: "File")
    var file: IntentFile

    static var parameterSummary: some ParameterSummary {
        Summary("Send \(\.$file) to Fold")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let state = try await FoldIntentSupport.connectedState()
        // The file may be in Shortcuts' sandbox and gone after this returns: stage a copy, which Transfers deletes.
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("FoldSyncIntent-\(UUID().uuidString)", isDirectory: true)
        let name = (file.filename as String?).flatMap { $0.isEmpty ? nil : ($0 as NSString).lastPathComponent } ?? "File"
        let url = directory.appendingPathComponent(name)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            if let source = file.fileURL {
                let scoped = source.startAccessingSecurityScopedResource()
                defer { if scoped { source.stopAccessingSecurityScopedResource() } }
                try FileManager.default.copyItem(at: source, to: url)
            } else {
                try file.data.write(to: url)
            }
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw FoldIntentError.unreadableFile
        }
        guard state.transfers.supported else {
            try? FileManager.default.removeItem(at: directory)
            throw FoldIntentError.transfersUnavailable
        }
        state.transfers.addFile(url, temporaryDirectory: directory)
        return .result(dialog: "Sending \(name) to \(FoldIntentSupport.phoneName(state)).")
    }
}

// MARK: - Status

struct GetFoldStatusIntent: AppIntent {
    static let title: LocalizedStringResource = "Get Fold Status"
    static let description = IntentDescription("Tells you whether your Fold is connected, and what screen sharing and the hotspot are doing.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<String> & ProvidesDialog {
        let state = try await FoldIntentSupport.state()
        let summary: String
        switch state.pairing {
        case .unpaired, .waitingForPhone:
            summary = "FoldSync isn't paired with a phone."
        case .paired(let name):
            // Just launched: give the link a moment so the answer isn't "not connected" for no reason.
            let connected = await state.waitUntilConnected(seconds: 4)
            var parts = [connected ? "\(name) is connected." : "\(name) isn't connected (Bluetooth: \(state.bleText.lowercased()))."]
            if state.screen.isRunning { parts.append("Screen sharing: \(state.screen.statusText).") }
            if state.hotspotWanted || state.hotspotPhase != .off { parts.append("Hotspot: \(state.hotspotText).") }
            if !state.calls.isEmpty { parts.append("A call is in progress.") }
            if state.paused { parts.append("Sync is paused.") }
            summary = parts.joined(separator: " ")
        }
        return .result(value: summary, dialog: IntentDialog(stringLiteral: summary))
    }
}

// MARK: - Screen sharing

struct UseFoldAsDisplayIntent: AppIntent {
    static let title: LocalizedStringResource = "Use Fold as Display"
    static let description = IntentDescription("Extends this Mac's desktop onto your Fold, as a second display.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let state = try await FoldIntentSupport.connectedState()
        if !state.screen.isExtending { state.screen.start(.extend) }
        return .result(dialog: "Using \(FoldIntentSupport.phoneName(state)) as a display.")
    }
}

struct MirrorFoldIntent: AppIntent {
    static let title: LocalizedStringResource = "Mirror Fold"
    static let description = IntentDescription("Shows your Fold's screen in a window on this Mac, where you can use it.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let state = try await FoldIntentSupport.connectedState()
        state.openPhone()
        return .result(dialog: "Opening \(FoldIntentSupport.phoneName(state))'s screen.")
    }
}

struct StopFoldScreenSharingIntent: AppIntent {
    static let title: LocalizedStringResource = "Stop Fold Screen Sharing"
    static let description = IntentDescription("Stops using your Fold as a display, or closes its mirrored screen.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let state = try await FoldIntentSupport.state()
        guard state.screen.isRunning else { return .result(dialog: "Screen sharing isn't on.") }
        state.screen.stop()
        return .result(dialog: "Stopped screen sharing.")
    }
}

// MARK: - Hotspot

struct SetFoldHotspotStateIntent: AppIntent {
    static let title: LocalizedStringResource = "Turn Fold Hotspot On or Off"
    static let description = IntentDescription("Turns your Fold's hotspot on and joins it, or turns it off.")

    @Parameter(title: "On", default: true)
    var on: Bool

    static var parameterSummary: some ParameterSummary {
        Summary("Turn Fold hotspot \(\.$on)")
    }

    init() {}
    init(on: Bool) { self.on = on }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        let state = try await FoldIntentSupport.connectedState()
        state.setHotspot(on)
        state.publishHotspotControl(force: true)
        if case .error(let why) = state.hotspotPhase { return .result(dialog: IntentDialog(stringLiteral: why)) }
        return .result(dialog: on ? "Turning on the hotspot and joining it." : "Turning off the hotspot.")
    }
}

/// Siri phrases need a fixed value, so on and off are separate shortcuts.
struct TurnOnFoldHotspotIntent: AppIntent {
    static let title: LocalizedStringResource = "Turn On Fold Hotspot"
    static let description = IntentDescription("Turns your Fold's hotspot on and joins it.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try await SetFoldHotspotStateIntent(on: true).perform()
    }
}

struct TurnOffFoldHotspotIntent: AppIntent {
    static let title: LocalizedStringResource = "Turn Off Fold Hotspot"
    static let description = IntentDescription("Turns your Fold's hotspot off.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        try await SetFoldHotspotStateIntent(on: false).perform()
    }
}

// MARK: - Siri phrases

struct FoldSyncShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: SendClipboardToFoldIntent(), phrases: [
            "Send my clipboard to my Fold with \(.applicationName)",
            "Send clipboard to phone with \(.applicationName)",
            "\(.applicationName) send clipboard",
        ])
        AppShortcut(intent: SendTextToFoldIntent(), phrases: [
            "Send text to my Fold with \(.applicationName)",
            "\(.applicationName) send text",
        ])
        AppShortcut(intent: GetFoldStatusIntent(), phrases: [
            "Is my Fold connected in \(.applicationName)",
            "\(.applicationName) status",
            "Check my Fold with \(.applicationName)",
        ])
        AppShortcut(intent: UseFoldAsDisplayIntent(), phrases: [
            "Use my Fold as a display with \(.applicationName)",
            "Extend my screen to my Fold with \(.applicationName)",
            "\(.applicationName) extend",
        ])
        AppShortcut(intent: MirrorFoldIntent(), phrases: [
            "Mirror my Fold with \(.applicationName)",
            "Show my phone screen with \(.applicationName)",
            "\(.applicationName) mirror",
        ])
        AppShortcut(intent: StopFoldScreenSharingIntent(), phrases: [
            "Stop screen sharing in \(.applicationName)",
            "\(.applicationName) stop sharing",
        ])
        AppShortcut(intent: TurnOnFoldHotspotIntent(), phrases: [
            "Turn on my Fold hotspot with \(.applicationName)",
            "\(.applicationName) hotspot on",
        ])
        AppShortcut(intent: TurnOffFoldHotspotIntent(), phrases: [
            "Turn off my Fold hotspot with \(.applicationName)",
            "\(.applicationName) hotspot off",
        ])
    }
}
