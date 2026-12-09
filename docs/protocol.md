# Fold-Mac Sync protocol, v1

One message format over every transport (BLE, LAN TCP, later USB). Both apps
must implement this file exactly; change it here first.

## Identities and pairing
- Each install has a `deviceId`: random UUID (lowercase string), generated once.
- The Mac starts pairing. It generates a 32-byte random `pairKey` and shows a QR code with:
  `foldsync://pair?v=1&id=<macDeviceId>&name=<urlencoded Mac name>&k=<base64url(pairKey), no padding>`
- The Fold scans it (Google code scanner, no camera permission), stores `macDeviceId` and `pairKey`
  (EncryptedSharedPreferences / Keystore-wrapped), then sends a `hello` message over the first
  transport that connects. The Mac stores the Fold's `deviceId` and `name` from that `hello` and
  marks pairing complete. The Mac keeps `pairKey` in the Keychain.
- One pair only in v1. Re-pairing replaces the old key on both sides.

## Keys
Derive with HKDF-SHA256 (salt = ASCII `foldsync-v1`, IKM = pairKey, L = 32):
- `kFoldToMac` with info = ASCII `fold->mac`
- `kMacToFold` with info = ASCII `mac->fold`
Separate keys per direction mean random nonces never collide across senders.

## Envelope (bytes on the wire after transport framing)
```
byte 0      version = 0x01
bytes 1-12  nonce (12 random bytes)
bytes 13-   AES-256-GCM ciphertext || 16-byte tag
```
AAD = the single version byte. Plaintext = UTF-8 JSON message (below).
Android: `Cipher("AES/GCM/NoPadding")`, GCMParameterSpec(128, nonce). Mac: CryptoKit `AES.GCM`.

## Message (plaintext JSON)
```json
{"id":"<uuid>","t":"clip","ts":1765300000000,"from":"<deviceId>","body":{...}}
```
- `id`: random UUID. Receivers keep the last 256 ids and drop repeats (the same message may
  arrive over two transports).
- `ts`: sender wall clock, ms since epoch. Drop messages older than 10 minutes (replay guard).
- Unknown `t` values are ignored (forward compatibility).

| t | direction | body |
|---|---|---|
| `hello` | both | `{"name":"Galaxy Z Fold6","platform":"android"|"macos","app":"0.1.0","proto":1}` |
| `clip` | both | `{"text":"...","source":"tile"|"share"|"shizuku"|"watcher"}`; text max 32 KiB UTF-8, else not sent |
| `ack` | both | `{"of":"<message id>"}` |
| `ping` | both | `{}` |
| `notif` | fold->mac (v2) | `{"key":"<sbn key>","pkg":"...","app":"...","title":"...","text":"...","postedAt":ms,"icon":"<base64 png, <=4 KiB>"?}` |
| `notif_dismiss` | both (v2) | `{"key":"<sbn key>"}` |
| `notif_reply` | mac->fold (v2) | `{"key":"<sbn key>","text":"..."}`; text max 4000 chars |
| `call` | fold->mac (v3) | `{"id":"<call id>","state":"ringing"|"active"|"ended","number":"...","name":"..."|null,"dir":"in"|"out"}` |
| `call_action` | mac->fold (v3) | `{"id":"<call id>","action":"answer"|"decline"|"hangup"}` |
| `hotspot` | mac->fold (v4) | `{"on":true|false}` |
| `hotspot_state` | fold->mac (v4) | `{"on":bool,"ssid":"...","pass":"...","error":null|"..."}`; `pass` only while `on` |

### Notifications (v2)
- `notif`: Fold -> Mac when a notification is posted or updated. `key` is the StatusBarNotification key and
  is the identity on both sides (an update with the same key replaces the Mac notification). Extra optional
  body fields: `"sub":"<subText>"`, `"conv":true` for messaging-style. `icon` is the app icon as a 48x48 PNG,
  base64, sent only the first time per `pkg` per connection (the Mac caches it by `pkg`).
- `notif_dismiss`: either direction. Fold -> Mac when the notification is removed on the phone (any reason);
  Mac -> Fold when the user dismisses it on the Mac (the Fold calls `cancelNotification(key)`).
- Filtering happens on the Fold only: skip ongoing (`FLAG_ONGOING_EVENT`/foreground-service),
  group summaries, `IMPORTANCE_MIN`/`LOW` channels, notifications with no title and no text, FoldSync's own,
  and apps the user turned off. Per-app setting is a single "Mirror to Mac" switch, default on.
- Quick reply: `notif` carries `"reply":true` when the notification has an action with a `RemoteInput`
  that allows free-form input (the first such action, preferring one whose semantic action is
  `SEMANTIC_ACTION_REPLY`). The Mac then offers a text field ("Reply" / "Send"). `notif_reply` Mac -> Fold
  carries the typed text (max 4000 chars, longer is cut; empty/blank is not sent). The Fold looks up the
  notification by `key` (active notifications, else the action cached when it was mirrored), fills the
  `RemoteInput` results and fires the action's `PendingIntent`. Nothing is shown on either side; the Fold logs
  only the outcome, never the text. Apps usually re-post the notification afterwards (with the sent
  message), which mirrors as a normal update. Not queued when the link is down.
- Notifications posted while the Mac is not subscribed are not queued (stale on reconnect); dismissals aren't either.

### Calls (v3)
- `call`: Fold -> Mac on every call state change. `id` is a random UUID the Fold assigns when a call starts
  (IDLE -> RINGING is `dir:"in"`, IDLE -> OFFHOOK is `dir:"out"`) and keeps until the phone is IDLE again;
  it is the identity on both sides (a newer `call` with the same id replaces the Mac notification).
  `state`: `ringing` (incoming, not answered), `active` (answered or dialing out), `ended`.
  `number` is `""` when unknown (no READ_CALL_LOG, hidden caller ID); it may arrive in a second `call` with
  the same id and state. `name` is the contact display name (READ_CONTACTS) or `null`. Number max 64 chars,
  name max 128.
- Call waiting: a RINGING while a call is active is sent as a second call (new id, `ringing`). When the phone
  leaves RINGING that second call is sent as `ended` (Android's call-state API can't tell whether it was
  taken); the first call stays `active`.
- When the Mac subscribes mid-call, the Fold re-sends the current state of every call in progress.
  Otherwise nothing is queued.
- `call_action`: Mac -> Fold. `answer` and `decline` apply to the ringing call, `hangup` to the active one
  (or declines a ringing one). Ids that are not the current call are ignored, and so is `hangup` while
  another call is ringing (Android's `endCall()` would reject the ringing call instead). The Fold uses
  `TelecomManager.acceptRingingCall()` / `endCall()` (ANSWER_PHONE_CALLS) and logs only the outcome.
- Permissions on the Fold are never requested at runtime; they are granted with `adb shell pm grant`.
  Without READ_PHONE_STATE call mirroring is inactive. While it is active the notification listener skips
  `CATEGORY_CALL` notifications (the dialer's incoming/ongoing call) so the Mac doesn't get both.
- The Mac shows `ringing` as a time-sensitive notification with Answer / Decline, `active` with Hang up,
  and removes it on `ended`. With "Use Mac for call audio" on and the Fold connected over Bluetooth
  hands-free (HFP, classic Bluetooth, separate from this BLE link), Answer / Hang up go over HFP and the
  call audio moves to the Mac; otherwise `call_action` is sent.
- Logs on both sides never contain numbers or names.

### Hotspot (v4)
Instant hotspot: the Mac asks the Fold to turn its Wi-Fi hotspot on and joins it. Strictly on demand:
the Fold turns AirDrop off while its hotspot runs, so it never turns the hotspot on by itself.
- Both messages go **only over the encrypted BLE link** (never queued for LAN): `hotspot_state` carries the
  passphrase.
- `hotspot` Mac -> Fold, `{"on":true}` or `{"on":false}`. A body without a boolean `on` is ignored.
- `hotspot_state` Fold -> Mac after every attempt and change: `on`, `ssid` (`""` when off), `pass` (only when
  `on`; `""` for an open network), `error` (`null`, or a short human-readable reason, max 200 chars, e.g.
  Shizuku not running, tethering error code). It is also re-sent when the Mac subscribes again, if the
  Fold reported a state since the service started. The Mac treats "no answer in 45 s" as an error.
- On `on:true` the Fold (as shell, in the Shizuku UserService):
  1. reads the soft AP config (`IWifiManager.getSoftApConfiguration`) and, if it lacks the Apple vendor
     element, adds it and writes the config back (`SoftApConfiguration.Builder#setVendorElements`, API 33,
     `setSoftApConfiguration`). Element: id 221 (`DD`), payload `00 17 F2 06 01 01 03 01 00 00`
     (Apple OUI, type 6). With it macOS lists the network under "Personal Hotspot" (link icon, Low Data
     Mode / metered). Other vendor elements are kept; an older Apple type-6 element is replaced.
     The element applies from the next start of the hotspot.
  2. starts Wi-Fi tethering through the `tethering` binder: `ITetheringConnector.startTethering(request
     {type=TETHERING_WIFI}, "com.android.shell", [attributionTag=null], IIntResultListener)`; the
     method is picked by name and parameter count per release. An app's own `TetheringManager` fails
     (error 14, package does not match uid).
  3. waits up to 15 s for `WIFI_AP_STATE_ENABLED`, then sends `hotspot_state` with SSID and passphrase.
     Without Shizuku (or on any failure) it sends `{"on":false,"error":"..."}`.
- Auto-off (only for a hotspot the Mac turned on): the Fold stops tethering when (a) the Mac sends
  `on:false`, (b) the BLE link to the Mac has been down for 2 minutes, (c) no client has been active for
  10 minutes (received packets on the AP interface or a REACHABLE/DELAY/PROBE neighbour, polled every 30 s),
  or, if client activity can't be measured on the device, 60 minutes after start. Also when the FoldSync
  service stops. If the hotspot is turned off on the phone, the Fold sends `on:false`.
  `on:false` for a hotspot the Mac did not start only reports state; it does not turn the user's hotspot off.
- Logs on both sides contain outcomes only, never the SSID or passphrase.
- The Mac joins with CoreWLAN (`scanForNetworks(withName:)` then `associate(to:password:)`), which needs
  Location permission to see SSIDs; it asks for it the first time the user presses Hotspot. Turning it off
  only sends `on:false`; macOS rejoins its usual network by itself.

Clipboard loop guard: after applying a received `clip`, each side remembers its text and does not
send it back when its own watcher sees the same text.

## BLE transport
- The Fold is the GATT **peripheral/server**. It advertises only the service UUID (no name, to
  keep the advert small) while the foreground service runs. The Mac is the **central**.
- Service UUID `6b0f0001-5f2e-4d4c-9a51-46d0c0a51a00`
  - `rx` `6b0f0002-...` (same suffix): Mac writes to the Fold, Write With Response.
  - `tx` `6b0f0003-...`: Fold notifies the Mac. Mac subscribes (CCCD) after connecting.
- The Mac requests the largest MTU it gets (macOS negotiates itself; read
  `maximumWriteValueLength(for: .withResponse)`). Android uses the MTU from `onMtuChanged`, default 23.
- **Chunking**: each envelope is split into chunks; every chunk is
  `[msgSeq u8][index u8][count u8][payload...]`, payload size = (writable length - 3).
  `count` max 255. Receiver reassembles by `msgSeq`, drops partial messages after 5 s.
  `msgSeq` wraps per sender.
- On connect, both sides send `hello`. Either side may send `ping`; no reply needed beyond the
  BLE link-layer.
- Reconnect: the Mac retries with `connect` (CoreBluetooth waits indefinitely, no timeout needed)
  and re-scans for the service UUID on power/state changes.

## LAN transport (milestone 5)
- The **Mac** advertises `_foldsync._tcp` via Bonjour and listens on that port; TXT `id=<macDeviceId>`.
- The **Fold never listens**. When BLE is unavailable or a payload is too large for BLE, it resolves
  the service with `NsdManager` (no MulticastLock held by the app), opens a TCP connection, sends,
  reads any queued Mac->Fold messages, and closes within a few seconds.
- Framing: `[length u32 big-endian][envelope]`. Connection idle timeout 5 s.
- Mac->Fold over LAN happens only on a Fold-opened connection: the Mac queues messages and
  flushes them when the Fold connects.

## Things neither app may do (from the KDE Connect diagnosis)
No WifiLock, no MulticastLock, no Wi-Fi Direct/P2P or Wi-Fi Aware, no long-lived sockets on the
Fold, and no hotspot except the instant hotspot above (only on the Mac's explicit request, with auto-off). See `kde-connect-diagnosis.md` once it is written.
