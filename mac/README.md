# Bridge for macOS

Bridge was called FoldSync until December 2026. The source folders, bundle id, `foldsync://` links and Keychain
items keep the old name, so pairing and macOS permissions carry over. When installing it over an old build, remove
`FoldSync.app` from Applications: both have the same bundle id, and macOS may open the wrong one.

Menu bar app that syncs the clipboard with a Galaxy Z Fold 6 over Bluetooth LE.
Protocol: [`../docs/protocol.md`](../docs/protocol.md).

## Layout

- `Sources/FoldSyncCore`: protocol, crypto (HKDF/AES-GCM via CryptoKit), BLE chunking, dedup. No AppKit.
- `Sources/FoldSync`: the menu bar app (SwiftUI `MenuBarExtra`, CoreBluetooth central, clipboard watcher).
- `Sources/FoldMirroring`: Fold Mirroring.app, "Use my phone" as its own Dock app (see below).
- `Tests/FoldSyncCoreTests`: unit tests for the core.
- `scripts/bundle.sh`: builds and packages `build/Bridge.app`.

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
open build/Bridge.app
```

The icon appears in the menu bar (no Dock icon). To start at login, add `Bridge.app` in
System Settings > General > Login Items. Move it to `/Applications` first if you like, together with
`Fold Mirroring.app` (keep the two side by side).

The panel holds the everyday actions: **Use my phone**, **Use as display**, call audio during a call, files and
the Fold's live cards. It mentions the connection only when something is wrong. The hotspot is switched from
Control Centre (or Settings) and shows in the panel while it is on. Everything set once is in **Bridge
Settings…** (Cmd-,).

Logs: `log stream --predicate 'subsystem == "io.github.andrewhnn.foldsync.mac"'`.

`swift run FoldSync` also works for quick UI checks, but without the .app bundle there are no
notifications and Bluetooth permission is attributed to your terminal app.

## Permissions

- **Bluetooth**: macOS asks on first launch. If you clicked Don't Allow, enable Bridge in
  System Settings > Privacy & Security > Bluetooth, then quit and reopen the app.
  The menu shows "Bluetooth: No permission" until then.
- **Notifications**: macOS asks the first time a notification arrives from the Fold (not at
  launch). Clipboard sync never shows banners. If you clicked Don't Allow, enable Bridge in
  System Settings > Notifications.
- **Location**: asked only the first time you turn on **Hotspot** (macOS shows Wi-Fi network names
  to apps only with Location access; Bridge never reads your location). Without it Bridge still
  tries to join, and otherwise the menu tells you to pick the Fold's network in the Wi-Fi menu.
  Change it in System Settings > Privacy & Security > Location Services.
- **Keychain**: the pairing key is stored in the login keychain (service
  `io.github.andrewhnn.foldsync.mac`). Because the app is ad-hoc signed, each rebuild has a new
  signature and macOS may ask once to let Bridge read the item: choose Always Allow.

## Pairing

1. Start the Bridge app on the Fold and make sure Bluetooth is on for both devices.
2. On the Mac, open **Settings…** from the menu bar icon and choose **Pair new phone…** under General. A window shows a QR code
   (it contains a new random key; pairing again replaces the old phone).
3. On the Fold, scan the code from the Bridge app.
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

## Siri, Shortcuts and Spotlight

`scripts/bundle.sh` builds Bridge's App Intents in (needs full Xcode for `appintentsmetadataprocessor`), so these
work with Siri, in the Shortcuts app and in Spotlight without any setup:

| Say to Siri | Action (Shortcuts) |
|---|---|
| "Send my clipboard to my Fold with Bridge" | Send Clipboard to Fold |
| "Send text to my Fold with Bridge" (Siri asks for the text) | Send Text to Fold |
| "Bridge status" / "Is my Fold connected in Bridge" | Get Fold Status (also returns the text) |
| "Use my Fold as a display with Bridge" | Use Fold as Display |
| "Mirror my Fold with Bridge" | Mirror Fold |
| "Stop screen sharing in Bridge" | Stop Fold Screen Sharing |
| "Turn on / off my Fold hotspot with Bridge" | Turn On / Turn Off Fold Hotspot, Turn Fold Hotspot On or Off |
| (Shortcuts only) | Send File to Fold |

They run inside Bridge (launched in the background if needed) and wait up to 10 s for the phone to connect.
If Siri doesn't know the phrases after installing a new build, open Bridge once, or open the Shortcuts app
(the system indexes App Shortcuts when the app's metadata changes).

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

In **Bridge → Settings → Screen**, turn on **Universal Control** and set **Fold position** to **Auto** or a
fixed side. In Auto, push past the left or right edge. The first handoff sets that side until the session ends.
The Mac's mouse, trackpad and keyboard then drive the Fold: the Fold shows a pointer, clicks and
scrolls go to whatever is under it, and typing goes to the Fold as a hardware keyboard. Move back past the
Fold's edge facing the Mac to return, or press Control+Option+Command together. Right-click is Back, the middle
button is Home. It needs Shizuku on the Fold, both devices on the same network, and **Accessibility** for
Bridge on the Mac (asked when you turn it on). After the first push, keep the pointer at the edge while
the Fold connects. Moving away or clicking cancels that crossing. The edge cue appears when connecting,
and the Fold remembers the pointer's position while you switch between screens. Turning off the Fold's
screen or clicking **Disconnect** in Screen settings ends the connection.
Pointer speed: `defaults write io.github.andrewhnn.foldsync.mac ucSpeed -float 1.5` (0.25 to 4).

## Fold Mirroring ("Use my phone")

`Fold Mirroring.app` is the Fold's screen as its own app, like iPhone Mirroring: keep it in the Dock,
open it from Launchpad or Spotlight, or choose **Use my phone** in the menu (which opens it). It shows
"Connecting to your Fold…", then the Fold's screen in a window; clicking its Dock icon or Cmd-Tabbing to it
brings that window forward, and quitting it (or closing the window) ends the session.

It is a small separate app with no Bluetooth or keys of its own: it opens `foldsync://phone/open`, Bridge
runs the mirror session as before (waiting a few seconds for Bluetooth if it was just launched), and the two
talk over the distributed notification `io.github.andrewhnn.foldsync.phone` (`shown` / `closed`, no data).
While Fold Mirroring is open Bridge itself stays out of the Dock. Without Fold Mirroring.app next to
Bridge.app (or anywhere Launch Services knows it), **Use my phone** opens the window in Bridge as before.
`scripts/make-icons.py` packs both app icons.

## "Use Fold as display" in Control Centre

macOS has no way for an app to add itself to Control Centre's **Screen Mirroring** list: it only shows
AirPlay receivers and Sidecar iPads. Bridge instead offers `foldsync://display/toggle` (also `/on`,
`/off`), which does what **Use as display** does (launching Bridge if needed and waiting up to 10 s for
Bluetooth); pressing it again ends the session.

### The built-in controls (macOS 26)

`ControlExtension/` is a WidgetKit extension with two controls: **Fold Hotspot**, a switch that shows whether the
hotspot is on, and **Use Fold as display**, a button. `scripts/bundle.sh` compiles and embeds it as
`Bridge.app/Contents/PlugIns/FoldSyncControls.appex` when you sign with a certificate that has a team (a free
Apple account's will do) and full Xcode 26 or later is selected:

```sh
security find-identity -v -p codesigning  # pick an "Apple Development: …" identity
FOLDSYNC_SIGN_IDENTITY="Apple Development: Your Name (XXXXXXXXXX)" scripts/bundle.sh
```

Open Bridge once, then add the controls in Control Centre > **Edit Controls** (listed under Bridge). They can
also go in the menu bar. Without such a certificate the extension is skipped.

The extension has no Bluetooth link, so it opens `foldsync://` URLs and Bridge does the work. Bridge reports
the hotspot's state back through the app group `<team>.foldsync`, which needs no provisioning profile.

### Without Xcode: a shortcut

1. In Shortcuts, make a shortcut named **Use Fold as display** with one action, **Open URLs**:
   `foldsync://display/toggle`. Give it the `display` symbol.
2. Control Centre > **Edit Controls** > **Shortcuts**, and drag **Use Fold as display** in. It can also go
   in the menu bar the same way.

## Fold apps in the Dock (v6)

With **Show Fold apps in the Dock** on (the default), Bridge gets a Dock icon while an app is open on the Fold:
the Android app's icon with a small phone badge, like macOS's Handoff icon. Click it to continue on the Mac:
the page open in the Fold's browser, the place in Google Maps, a search for what's playing (YouTube, Spotify),
the Mac version of the app if you have it (Notion, Telegram, Zalo, ChatGPT, Claude…), or the app's website.
The icon goes away when the Fold goes to the home screen, locks or turns its screen off, when the Bluetooth
link drops, or after 2 minutes without news from the Fold. It needs Shizuku on the Fold.

macOS's real Handoff icon only shows activities from Apple devices on your iCloud account, so Bridge uses
its own Dock icon instead. While it is shown Bridge also appears in Cmd-Tab.

## The Mac's battery on the phone

**Show this Mac's battery on the Fold** (Settings > General, off at first, only on a Mac with a battery) puts the
level in Google's Battery widget. Pair the phone in System Settings > Bluetooth first. The widget lists only paired
classic-Bluetooth devices with a connected profile and a level, so Bridge connects to the phone as a hands-free unit
(`HandsFree.swift`, shared with the legacy call switch) and sends the level as Apple's headsets do (`AT+XAPL`, then
`AT+IPHONEACCEV`). The phone shows steps of ten, 10 % at the lowest. Charging is left out: these commands have no
field that Android reads as charging.

**Risk with calls.** To the phone the Mac is now a headset, and macOS refuses the call audio link on Apple Silicon
(`docs/call-audio-routing.md`), so a call routed to the Mac would be silent there. With only this switch on, Bridge
never answers, ends or asks for audio through the link. It drops the link when the phone reports a call, over the link
or in Bridge's call messages, and connects again 10 seconds after the call ends. The phone may still pick the Mac in
the moment before the drop. If only the link saw the call (no phone link, or an app's call), Bridge can't see it end
and connects again after 10 minutes, which can be during a long call. Turning off "Phone calls" for the Mac on the
phone would likely take the battery away too.

**Untested on the Pixel**: that the widget lists a computer, and where calls go while the link is up.

## Instant hotspot (v4)

The **Fold Hotspot** switch (Control Centre, or Settings > General) asks the Fold to turn on its Wi-Fi hotspot and joins it (CoreWLAN). The Fold
adds Apple's vendor element to its beacon, so macOS lists it under **Personal Hotspot** and treats it
as metered (Low Data Mode). The Fold needs Shizuku running with Bridge's permission; otherwise the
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
