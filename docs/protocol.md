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
Screen sharing derives per-session keys from these (see "Screen sharing").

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

Clipboard loop guard: after applying a received `clip`, each side remembers its text and does not
send it back when its own watcher sees the same text.

## Screen sharing (v3)
Two modes, both started by the Mac from its menu bar:
- `extend`: the Fold is a second display for the Mac. The Mac creates a virtual display the size of the
  Fold's screen, captures it, encodes H.264 and streams it; the Fold shows it full screen and sends touches back
  (the Mac turns them into mouse clicks, drags and scrolls).
- `mirror`: the Fold's screen is shown in a window on the Mac and controlled from it. The Fold captures and
  encodes in a Shizuku UserService running as shell (uid 2000), the way scrcpy's server does: no MediaProjection
  prompt, no accessibility service. The same process injects the Mac's mouse and key events.

The stream runs over a direct TCP connection on the LAN that exists only while a session runs. BLE carries only
the start and stop messages. The Fold never listens: the Mac opens a listener for the session and the Fold
connects to it. The Mac closes the listener as soon as the Fold has connected (or after 15 s).

| t | direction | body |
|---|---|---|
| `screen_start` | mac->fold | `{"sid":"<uuid>","mode":"extend"\|"mirror","salt":"<base64url 16 bytes, no padding>","port":n,"addrs":["192.168.1.20","100.64.1.2"],"buffer_ms":n?}` |
| `screen_stop` | both | `{"sid":"<uuid>","reason":"..."?}` (the Fold also sends it when it cannot start, with `reason`) |

`buffer_ms` (optional, extend only; absent or 0 = low latency) asks the Fold for smooth playback: each decoded
frame is shown at the cadence of its pts, starting `buffer_ms` behind its arrival, so delivery gaps shorter than
the delay are hidden (FramePacer on both sides). The delay then adapts: a frame whose slot has passed is shown at
once and shifts the schedule by its lateness (nothing is dropped or bunched); every 3 s the delay moves towards the
largest gap seen plus 8 ms, at most 1 ms per frame; it never exceeds 300 ms. The Fold paces compressed frames
before decoding and renders each one as soon as it is decoded. In mirror mode the Mac applies the same pacing to its own display; nothing changes on the wire.
The Mac menu's Playback setting (Low latency / Smooth, 120 ms) picks it.

`addrs` are the Mac's IPv4 addresses, best first (Wi-Fi/Ethernet, then Tailscale). The Fold tries each with a
2 s connect timeout and keeps the first that connects.

### Session keys and framing
Per direction, `k = HKDF-SHA256(IKM = kFoldToMac or kMacToFold, salt = ASCII "foldsync-screen-v1" || salt, info =
ASCII "screen", L = 32)`. Each frame on the TCP stream is `[length u32 BE][AES-256-GCM ciphertext || tag]`, where
length counts ciphertext plus the 16-byte tag (max 16 MiB). The nonce is 4 zero bytes then a u64 big-endian
counter that starts at 0 for each direction of each session and goes up by one per frame; there is no AAD. A
frame that fails to decrypt ends the session. The counter makes reordering or replay fail, and the per-session
salt keeps nonces from repeating across sessions.

Plaintext = `[type u8][payload]`; integers big-endian, floats IEEE 754 binary32:

| type | name | direction | payload |
|---|---|---|---|
| 0x01 | HELLO | fold->mac, first frame | UTF-8 JSON `{"sid":"...","mode":"...","w":px,"h":px,"dpi":n}`; w/h = Fold surface (extend) or screen (mirror) size |
| 0x02 | SIZE | fold->mac (extend) | UTF-8 JSON `{"w":px,"h":px,"dpi":n}` when the Fold's surface changes (folded/unfolded, rotated) |
| 0x10 | VIDEO_CONFIG | sender of video | `[w u32][h u32]` + H.264 SPS and PPS in Annex B (start codes). Sent before the first frame and on every size change |
| 0x11 | VIDEO_FRAME | sender of video | `[flags u8: bit0 = key frame][pts u64, microseconds]` + one H.264 access unit in Annex B |
| 0x12 | KEYFRAME_REQ | receiver of video | empty: send a key frame soon |
| 0x20 | TOUCH | input sender | `[action u8: 0 down, 1 up, 2 move, 3 cancel][pointer u8][x f32][y f32]`; x, y in 0..1 of the video frame |
| 0x21 | SCROLL | input sender | `[x f32][y f32][dx f32][dy f32]`; position in 0..1, dx/dy in wheel notches (positive = right/up) |
| 0x22 | KEY | mac->fold (mirror) | `[action u8: 0 down, 1 up][keycode u32 (Android KeyEvent)][meta u32 (Android meta state)]` |
| 0x23 | TEXT | mac->fold (mirror) | UTF-8 text to type |
| 0x30 | PING | both | empty, every 2 s; a side that hears nothing for 6 s ends the session |
| 0x3F | BYE | both | empty; then close |

Video goes Mac->Fold in `extend` and Fold->Mac in `mirror`; input goes the other way. Mirror mode maps the
mouse to pointer 0 (left button = touch; right button = KEY BACK; middle = KEY HOME) and the scroll wheel to
SCROLL. Extend mode sends one-finger touches as TOUCH and two-finger drags as SCROLL.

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
No WifiLock, no MulticastLock, no Wi-Fi Direct/P2P or Wi-Fi Aware, no hotspot, no long-lived
sockets on the Fold. (A screen-sharing session holds one outgoing TCP connection for as long as the user keeps it
running; nothing is open outside a session.) See `kde-connect-diagnosis.md` once it is written.
