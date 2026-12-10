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
whose object is `extend`, `mirror` or `stop` (or `smooth` / `low-latency` to set the Playback option
for the next session):

```sh
osascript -l JavaScript -e 'ObjC.import("Foundation"); $.NSDistributedNotificationCenter.defaultCenter.postNotificationNameObjectUserInfoDeliverImmediately("io.github.andrewhnn.foldsync.screen", "mirror", $(), true)'
```

It does the same as the menu items (`extend` may show the one-time Screen Recording and
Accessibility prompts). Any process of the logged-in user can post it; it carries no data.
