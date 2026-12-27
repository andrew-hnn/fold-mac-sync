import AppKit
import Carbon.HIToolbox
import IOKit.pwr_mgt
import OpenDirectory

/// The lock screen: its state, locking, and typing the login password into it. macOS has no API to unlock a session,
/// so the password goes in as key events, which needs the Accessibility permission.
enum LockScreen {
    static var isLocked: Bool {
        guard let session = CGSessionCopyCurrentDictionary() as? [String: Any] else { return false }
        return session["CGSSessionScreenIsLocked"] as? Bool ?? false
    }

    static var isDisplayAsleep: Bool { CGDisplayIsAsleep(CGMainDisplayID()) != 0 }

    static func wakeDisplay() {
        var id = IOPMAssertionID(0)
        IOPMAssertionDeclareUserActivity("Watch unlock" as CFString, kIOPMUserActiveLocal, &id)
    }

    /// Seconds since the last real key, click or pointer movement.
    static var sinceInput: TimeInterval {
        [.keyDown, .leftMouseDown, .mouseMoved, .scrollWheel]
            .map { CGEventSource.secondsSinceLastEventType(.hidSystemState, eventType: $0) }.min() ?? .infinity
    }

    static var sinceKey: TimeInterval {
        CGEventSource.secondsSinceLastEventType(.hidSystemState, eventType: .keyDown)
    }

    /// A password field has the keyboard.
    static var passwordFieldFocused: Bool { IsSecureEventInputEnabled() }

    /// Shift alone types nothing, but makes the lock screen show its password field.
    static func nudge() {
        for down in [true, false] {
            let e = CGEvent(keyboardEventSource: nil, virtualKey: CGKeyCode(kVK_Shift), keyDown: down)
            e?.flags = down ? .maskShift : []
            e?.post(tap: .cghidEventTap)
        }
    }

    /// Replaces whatever is in the field, then presses Return. Stops if the session unlocks or the field
    /// loses the keyboard, so the password can't land anywhere else. False if it stopped.
    static func type(_ password: String) -> Bool {
        func ready() -> Bool { isLocked && passwordFieldFocused }
        guard ready() else { return false }
        press(CGKeyCode(kVK_ANSI_A), flags: .maskCommand)
        for character in password {
            guard ready() else { return false }
            let units = Array(String(character).utf16)
            for down in [true, false] {
                let e = CGEvent(keyboardEventSource: nil, virtualKey: 0, keyDown: down)
                e?.flags = []
                e?.keyboardSetUnicodeString(stringLength: units.count, unicodeString: units)
                e?.post(tap: .cghidEventTap)
            }
            usleep(3000)
        }
        guard ready() else { return false }
        press(CGKeyCode(kVK_Return), flags: [])
        return true
    }

    private static func press(_ key: CGKeyCode, flags: CGEventFlags) {
        for down in [true, false] {
            let e = CGEvent(keyboardEventSource: nil, virtualKey: key, keyDown: down)
            e?.flags = flags
            e?.post(tap: .cghidEventTap)
        }
        usleep(3000)
    }

    /// Locks the session. There is no public API for this either: login.framework's call is what the Apple menu's
    /// Lock Screen uses; Control-Command-Q is the fallback if it is ever gone.
    static func lock() {
        typealias Lock = @convention(c) () -> Int32
        if let login = dlopen("/System/Library/PrivateFrameworks/login.framework/login", RTLD_LAZY),
           let symbol = dlsym(login, "SACLockScreenImmediate") {
            _ = unsafeBitCast(symbol, to: Lock.self)()
        } else {
            press(CGKeyCode(kVK_ANSI_Q), flags: [.maskControl, .maskCommand])
        }
    }

    /// Whether this is the current user's login password. Blocks: call off the main thread.
    static func verify(_ password: String) -> Bool {
        guard let node = try? ODNode(session: ODSession.default(), type: ODNodeType(kODNodeTypeAuthentication)),
              let record = try? node.record(withRecordType: kODRecordTypeUsers, name: NSUserName(), attributes: nil)
        else { return false }
        return (try? record.verifyPassword(password)) != nil
    }
}
