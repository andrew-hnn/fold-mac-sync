# FoldSync for macOS

Menu bar app that syncs the clipboard with a Galaxy Z Fold 6 over Bluetooth LE.
Protocol: [`../docs/protocol.md`](../docs/protocol.md).

## Layout

- `Sources/FoldSyncCore`: protocol, crypto (HKDF/AES-GCM via CryptoKit), BLE chunking, dedup. No AppKit.
- `Sources/FoldSync`: the menu bar app (SwiftUI `MenuBarExtra`, CoreBluetooth central, clipboard watcher).
- `Sources/FoldMirroring`: Fold Mirroring.app, "Use my phone" as its own Dock app (see below).
- `Tests/FoldSyncCoreTests`: unit tests for the core.
- `scripts/bundle.sh`: builds and packages `build/FoldSync.app`.

No third-party packages.

## Build

Needs macOS 13+ and the Xcode Command Line Tools only (`xcode-select --install`); full Xcode is not required.

```sh
cd mac
scripts/bundle.sh          # builds and ad-hoc signs both apps in build/
scripts/bundle.sh --xcode  # builds the Swift package with xcodebuild and packages the same apps
```

On macOS 26 or later, build against the current macOS SDK to get the system's Liquid Glass appearance
for standard controls. Both build commands use the SDK from the selected Xcode installation.

The native Touch Bar on the Fold uses the simulator from a compatible installed copy of Xcode. If
you build with Xcode 27.3, keep Xcode 27.1 installed alongside it for the simulator.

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
System Settings > General > Login Items. Move it to `/Applications` first if you like, together with
`Fold Mirroring.app` (keep the two side by side).

The menu holds status and the everyday actions: **Use my phone**, **Use as display**, call audio
during a call, **Hotspot**, **Settings…** (Cmd-,) and Quit. Everything set once (pairing, pause,
notifications, Dock, calls, playback) is in the Settings window.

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
2. On the Mac, open **Settings…** from the menu bar icon and choose **Pair new phone…** under General. A window shows a QR code
   (it contains a new random key; pairing again replaces the old phone).
3. On the Fold, scan the code from the FoldSync app.
4. The Fold starts advertising; the Mac connects and both sides send `hello`. When the Mac gets
   the Fold's `hello`, the menu shows the phone's name and the window says so.
5. Copy text on either device; it appears on the other one. **Pause sync** (Settings > General) stops sending and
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
whose object is `extend`, `mirror`, `stop`, `phone-stop` (end Fold Mirroring's session only), `app:<package>` (open that Fold app in a window, as a
notification click does), or `smooth` / `low-latency` (set the Playback option for the next session):

```sh
osascript -l JavaScript -e 'ObjC.import("Foundation"); $.NSDistributedNotificationCenter.defaultCenter.postNotificationNameObjectUserInfoDeliverImmediately("io.github.andrewhnn.foldsync.screen", "mirror", $(), true)'
```

It does the same as the menu items (`extend` may show the one-time Screen Recording and
Accessibility prompts). Any process of the logged-in user can post it; it carries no data.

## Universal Control (v8)

In **FoldSync → Settings → Screen**, turn on **Universal Control** and set **Fold position** to **Auto** or a
fixed side. In Auto, push past the left or right edge. The first handoff sets that side until the session ends.
The Mac's mouse, trackpad and keyboard then drive the Fold: the Fold shows a pointer, clicks and
scrolls go to whatever is under it, and typing goes to the Fold as a hardware keyboard. Move back past the
Fold's edge facing the Mac to return, or press Control+Option+Command together. Right-click is Back, the middle
button is Home. It needs Shizuku on the Fold, both devices on the same network, and **Accessibility** for
FoldSync on the Mac (asked when you turn it on). After the first push, keep the pointer at the edge while
the Fold connects. Moving away or clicking cancels that crossing. The edge cue appears when connecting,
and the Fold remembers the pointer's position while you switch between screens. Turning off the Fold's
screen or clicking **Disconnect** in Screen settings ends the connection.
Pointer speed: `defaults write io.github.andrewhnn.foldsync.mac ucSpeed -float 1.5` (0.25 to 4).

## Fold Mirroring ("Use my phone")

`Fold Mirroring.app` is the Fold's screen as its own app, like iPhone Mirroring: keep it in the Dock,
open it from Launchpad or Spotlight, or choose **Use my phone** in the menu (which opens it). It shows
"Connecting to your Fold…", then the Fold's screen in a window; clicking its Dock icon or Cmd-Tabbing to it
brings that window forward, and quitting it (or closing the window) ends the session.

It is a small separate app with no Bluetooth or keys of its own: it opens `foldsync://phone/open`, FoldSync
runs the mirror session as before (waiting a few seconds for Bluetooth if it was just launched), and the two
talk over the distributed notification `io.github.andrewhnn.foldsync.phone` (`shown` / `closed`, no data).
While Fold Mirroring is open FoldSync itself stays out of the Dock. Without Fold Mirroring.app next to
FoldSync.app (or anywhere Launch Services knows it), **Use my phone** opens the window in FoldSync as before.
Its icon is drawn by `scripts/make-mirroring-icon.py`.

## "Use Fold as display" in Control Centre

macOS has no way for an app to add itself to Control Centre's **Screen Mirroring** list: it only shows
AirPlay receivers and Sidecar iPads. FoldSync instead offers `foldsync://display/toggle` (also `/on`,
`/off`), which does what **Use as display** does (launching FoldSync if needed and waiting up to 10 s for
Bluetooth); pressing it again ends the session.

### The built-in button (macOS 26)

`ControlExtension/` is a WidgetKit `ControlWidget` extension with one button, **Use Fold as display**,
which opens `foldsync://display/toggle`. `scripts/bundle.sh` builds it and embeds it as
`FoldSync.app/Contents/PlugIns/FoldSyncControls.appex` when you give it a signing team:

```sh
brew install xcodegen                     # once; full Xcode 26+ is also needed for this part
security find-identity -v -p codesigning  # pick an "Apple Development: …" identity; its team ID is in
                                          # Xcode > Settings > Accounts, or the OU of the certificate
FOLDSYNC_TEAM_ID=ABCDE12345 \
FOLDSYNC_SIGN_IDENTITY="Apple Development: Your Name (XXXXXXXXXX)" \
scripts/bundle.sh
```

Xcode must be signed in to that team's account (Xcode > Settings > Accounts), because the build creates
a development profile for the extension's bundle ID, `io.github.andrewhnn.foldsync.mac.controls`. Change
the bundle IDs only together: the extension's (in `ControlExtension/project.yml`) must start with
FoldSync's (`BUNDLE_ID` in `bundle.sh`). Then open FoldSync once and add the button in Control Centre >
**Edit Controls** (it is listed under FoldSync). Without `FOLDSYNC_TEAM_ID` the extension is skipped.

### Without Xcode: a shortcut

1. In Shortcuts, make a shortcut named **Use Fold as display** with one action, **Open URLs**:
   `foldsync://display/toggle`. Give it the `display` symbol.
2. Control Centre > **Edit Controls** > **Shortcuts**, and drag **Use Fold as display** in. It can also go
   in the menu bar the same way.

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

`ControlExtension/` (see "Use Fold as display" in Control Centre) now provides the extension, team signing
and build steps below, so a hotspot control could be added there as a second control. A plain button opening
`foldsync://hotspot/toggle` needs nothing more; a toggle that shows the state needs steps 2 and 3.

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

