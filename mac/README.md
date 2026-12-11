# FoldSync for macOS

Menu bar app that syncs the clipboard with a Galaxy Z Fold 6 over Bluetooth LE.
Protocol: [`../docs/protocol.md`](../docs/protocol.md).

## Layout

- `Sources/FoldSyncCore`: protocol, crypto (HKDF/AES-GCM via CryptoKit), BLE chunking, dedup. No AppKit.
- `Sources/FoldSync`: the menu bar app (SwiftUI `MenuBarExtra`, CoreBluetooth central, clipboard watcher).
- `Tests/FoldSyncCoreTests`: unit tests for the core.
- `scripts/bundle.sh`: builds and packages `build/FoldSync.app`.

No third-party packages.

## Build

Needs macOS 13+ and the Xcode Command Line Tools only (`xcode-select --install`); full Xcode is not required.

```sh
cd mac
scripts/bundle.sh          # swift build -c release, writes build/FoldSync.app, ad-hoc signs it
```

Tests:

```sh
swift test
```

If `swift test` reports `no such module 'XCTest'`, your Command Line Tools ship without XCTest;
run the tests from a machine with full Xcode, or skip them (the app build does not need them).

Build output lives in `.build/` (a few hundred MB). `rm -rf .build build` frees it.

## Run

```sh
open build/FoldSync.app
```

The icon appears in the menu bar (no Dock icon). To start at login, add `FoldSync.app` in
System Settings > General > Login Items. Move it to `/Applications` first if you like.

Logs: `log stream --predicate 'subsystem == "io.github.andrewhnn.foldsync.mac"'`.

`swift run FoldSync` also works for quick UI checks, but without the .app bundle there are no
notifications and Bluetooth permission is attributed to your terminal app.

## Permissions

- **Bluetooth**: macOS asks on first launch. If you clicked Don't Allow, enable FoldSync in
  System Settings > Privacy & Security > Bluetooth, then quit and reopen the app.
  The menu shows "Bluetooth: No permission" until then.
- **Notifications**: macOS asks the first time a notification arrives from the Fold (not at
  launch). Clipboard sync never shows banners. If you clicked Don't Allow, enable FoldSync in
  System Settings > Notifications.
- **Location**: asked only the first time you turn on **Hotspot** (macOS shows Wi-Fi network names
  to apps only with Location access; FoldSync never reads your location). Without it FoldSync still
  tries to join, and otherwise the menu tells you to pick the Fold's network in the Wi-Fi menu.
  Change it in System Settings > Privacy & Security > Location Services.
- **Keychain**: the pairing key is stored in the login keychain (service
  `io.github.andrewhnn.foldsync.mac`). Because the app is ad-hoc signed, each rebuild has a new
  signature and macOS may ask once to let FoldSync read the item: choose Always Allow.

## Pairing

1. Start the FoldSync app on the Fold and make sure Bluetooth is on for both devices.
2. On the Mac, open the menu bar icon and choose **Pair new phone…**. A window shows a QR code
   (it contains a new random key; pairing again replaces the old phone).
3. On the Fold, scan the code from the FoldSync app.
4. The Fold starts advertising; the Mac connects and both sides send `hello`. When the Mac gets
   the Fold's `hello`, the menu shows **Paired with <phone name>** and the window says so.
5. Copy text on either device; it appears on the other one. **Pause sync** stops sending and
   applying clips without disconnecting.

Text copied from password managers (pasteboard items marked `org.nspasteboard.ConcealedType` or
`org.nspasteboard.TransientType`) is never sent. Clips over 32 KiB are not sent.

## Notification mirroring (v2)

With **Mirror notifications** on (the default), notifications from the Fold appear in Notification
Center, grouped by app, with the app icon (cached in
`~/Library/Caches/io.github.andrewhnn.foldsync.mac/icons/`). Updates on the phone replace the Mac
notification; removing it on the phone removes it on the Mac, and closing it on the Mac dismisses
it on the phone. Turning the toggle off ignores incoming notifications. The menu shows how many
were mirrored today.

## Automation

Screen sharing can be started and stopped without the menu, e.g. from Shortcuts (Run Shell Script)
or a script, by posting a distributed notification named `io.github.andrewhnn.foldsync.screen`
whose object is `extend`, `mirror`, `stop`, `app:<package>` (open that Fold app in a window, as a
notification click does), or `smooth` / `low-latency` (set the Playback option for the next session):

```sh
osascript -l JavaScript -e 'ObjC.import("Foundation"); $.NSDistributedNotificationCenter.defaultCenter.postNotificationNameObjectUserInfoDeliverImmediately("io.github.andrewhnn.foldsync.screen", "mirror", $(), true)'
```

It does the same as the menu items (`extend` may show the one-time Screen Recording and
Accessibility prompts). Any process of the logged-in user can post it; it carries no data.

## Universal Control (v8)

In **FoldSync → Settings → Screen**, turn on **Universal Control** and pick which side of your screens the Fold
is on. Push the pointer past that edge and the Mac's mouse, trackpad and keyboard drive the Fold: the Fold shows a pointer, clicks and
scrolls go to whatever is under it, and typing goes to the Fold as a hardware keyboard. Move back past the
Fold's edge facing the Mac to return, or press Control+Option+Command together. Right-click is Back, the middle
button is Home. It needs Shizuku on the Fold, both devices on the same network, and **Accessibility** for
FoldSync on the Mac (asked when you turn it on). After the first push, keep the pointer at the edge while
the Fold connects. Moving away or clicking cancels that crossing.
Pointer speed: `defaults write io.github.andrewhnn.foldsync.mac ucSpeed -float 1.5` (0.25 to 4).

## Fold apps in the Dock (v6)

With **Show Fold apps in the Dock** on (the default), FoldSync gets a Dock icon while an app is open on the Fold:
the Android app's icon with a small phone badge, like macOS's Handoff icon. Click it to continue on the Mac:
the page open in the Fold's browser, the place in Google Maps, a search for what's playing (YouTube, Spotify),
the Mac version of the app if you have it (Notion, Telegram, Zalo, ChatGPT, Claude…), or the app's website.
The icon goes away when the Fold goes to the home screen, locks or turns its screen off, when the Bluetooth
link drops, or after 2 minutes without news from the Fold. It needs Shizuku on the Fold.

macOS's real Handoff icon only shows activities from Apple devices on your iCloud account, so FoldSync uses
its own Dock icon instead. While it is shown FoldSync also appears in Cmd-Tab.

## Instant hotspot (v4)

The **Hotspot** toggle asks the Fold to turn on its Wi-Fi hotspot and joins it (CoreWLAN). The Fold
adds Apple's vendor element to its beacon, so macOS lists it under **Personal Hotspot** and treats it
as metered (Low Data Mode). The Fold needs Shizuku running with FoldSync's permission; otherwise the
menu shows the error the Fold reports.

It is strictly on demand, because the Fold turns AirDrop off while its hotspot runs. The Fold turns
it off again when you switch the toggle off, when the Bluetooth link to the Mac has been gone for
2 minutes, or after 10 minutes without a connected client (60 minutes if the phone can't tell).
Turning it off on the Mac only tells the Fold; macOS rejoins your usual network by itself.

### URL scheme and Shortcuts

`foldsync://hotspot/toggle` (also `/on` and `/off`) switches it from anywhere:

```sh
open foldsync://hotspot/toggle
```

In Shortcuts, use **Open URLs** with that URL. On macOS 26 a shortcut can be added to Control Centre
(Edit Controls > Shortcuts), which gives a Control Centre button without an app extension.

### Design note: a native Control Centre toggle

A real Control Centre control is a WidgetKit `ControlWidget` (macOS 26), which lives in an app
extension. SwiftPM can't build or embed app extensions, so it is not built here. It would take:

1. An Xcode project (hand-made or generated with xcodegen from a `project.yml`) with the app target
   and a **Widget Extension** target, both signed with the same team (ad-hoc signing is not enough for
   extensions to load reliably) and sharing an App Group.
2. In the extension: a `ControlWidgetToggle` whose value comes from a small `ControlValueProvider`
   reading the current hotspot state from the App Group's `UserDefaults` (written by the app on every
   `hotspot_state`).
3. A `SetValueIntent` (App Intent) for the toggle. The extension has no BLE link, so the intent must
   hand off to the main app: either set `openAppWhenRun`/run it in the app process (App Intents in the
   app target with `@available(macOS 26, *)`), or have it open `foldsync://hotspot/on|off`. The app then
   calls `ControlCenter.shared.reloadControls(ofKind:)` when the state changes.
4. Move `FoldSyncCore` into a shared framework or keep it a SwiftPM package dependency of both targets.

Until then the URL scheme + Shortcut route above covers it.

