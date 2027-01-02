# Bridge (fold-mac-sync)

The app is called Bridge; it was FoldSync, and the code, ids and this repo keep the old name.

Clipboard (v1) and notification (v2) sync between a Galaxy Z Fold 6 and a Mac, over BLE with an
on-demand LAN fallback. Built to coexist with Quick Share <-> AirDrop, which KDE Connect breaks.

- `docs/protocol.md`: the shared wire protocol. Change it first, then both apps.
- `docs/kde-connect-diagnosis.md`: milestone 1 findings and the rules they imply.
- The Mac's battery in Google's Battery widget (not tested on a phone yet): `docs/protocol.md`, "The Mac's battery".
- `docs/airpods.md`: AirPods Max on the phone: noise control, ear detection and battery.
- `android/`: Kotlin app (foreground service, GATT server, QS tile, share target). CI builds the APK.
- `mac/`: Swift menu bar app (SwiftPM + `scripts/bundle.sh`). Build on the Mac.

## Assistants

- **Mac (Siri, Shortcuts, Spotlight):** App Intents, see `mac/README.md` ("Siri, Shortcuts and Spotlight").
- **Fold (Gemini):** AppFunctions in `android/app/src/main/kotlin/.../assistant/FoldSyncFunctions.kt`: send text to
  the Mac's clipboard, get the connection, use the Fold as the Mac's display, mirror it on the Mac, stop screen
  sharing. Check them with `adb shell cmd app_function list-app-functions --package io.github.andrewhnn.foldsync`
  and run one with `adb shell cmd app_function execute-app-function --package io.github.andrewhnn.foldsync
  --function <id from the list> --parameters '{}'`. Gemini itself only calls apps that Google has
  approved through its Connected Apps preview (a Play-listed app), so on a sideloaded build these are ready but
  Gemini may not offer them yet.
- **Fold (shortcuts, tile, automation):** long-press the FoldSync icon for Mac display, Mirror on Mac, Stop sharing
  and Clipboard to Mac; a "Mac display" Quick Settings tile; and for Tasker / Modes and Routines, start the activity
  `io.github.andrewhnn.foldsync/.assistant.AutomationAction` with action
  `io.github.andrewhnn.foldsync.action.{USE_AS_MAC_DISPLAY,MIRROR_ON_MAC,STOP_SCREEN_SHARING,SEND_CLIPBOARD_TO_MAC,SEND_TEXT_TO_MAC}`
  (text in `android.intent.extra.TEXT`) and extra `key` = the automation key (Bridge → Config → Copy the automation key).
