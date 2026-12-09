# fold-mac-sync

Clipboard (v1) and notification (v2) sync between a Galaxy Z Fold 6 and a Mac, over BLE with an
on-demand LAN fallback. Built to coexist with Quick Share <-> AirDrop, which KDE Connect breaks.

- `docs/protocol.md`: the shared wire protocol. Change it first, then both apps.
- `docs/kde-connect-diagnosis.md`: milestone 1 findings and the rules they imply.
- `android/`: Kotlin app (foreground service, GATT server, QS tile, share target). CI builds the APK.
- `mac/`: Swift menu bar app (SwiftPM + `scripts/bundle.sh`). Build on the Mac.
