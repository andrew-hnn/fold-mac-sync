# Fold-Mac Sync protocol, v1 (+ v2-v8 additions)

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
| `call` | fold->mac (v3) | `{"id":"<call id>","state":"ringing"|"active"|"ended","number":"...","name":"..."|null,"dir":"in"|"out"}` |
| `call_action` | mac->fold (v3) | `{"id":"<call id>","action":"answer"|"decline"|"hangup"}` |
| `hotspot` | mac->fold (v4) | `{"on":true|false}` |
| `hotspot_state` | fold->mac (v4) | `{"on":bool,"ssid":"...","pass":"...","error":null|"..."}`; `pass` only while `on` |
| `live` | fold->mac (v7) | `{"key","pkg","app","title","status","progress"?:0..1,"indeterminate"?,"clock"?:"up"|"down"|"paused","clockAt"?:ms,"clockFrom"?:ms,"clockText"?,"color"?:"#RRGGBB","actions"?:["..."],"postedAt"}` or `{"key","ended":true}` |
| `live_action` | mac->fold (v7) | `{"key":"<sbn key>","i":0..2}` |
| `mac_battery` | mac->fold | `{"on":true,"level":0..100,"charging":bool,"address":"AA:BB:CC:DD:EE:FF","mark":bool}` or `{"on":false}` |
| `mac_battery_state` | fold->mac | `{"marked":bool,"error":null\|"not_paired"\|"shizuku"\|"failed"}` |
| `audio_offer` | mac->fold (v5) | `{"addrs":["192.168.1.20",...],"port":N,"call":"<call id>","mic":bool}` |
| `handoff` | fold->mac (v6) | `{"pkg":"..."\|null,"app":"...","link":"..."?,"iconHash":"<16 hex>"?}`; `pkg:null` = nothing open |
| `handoff_icon_req` | mac->fold (v6) | `{"pkg":"...","hash":"..."}`: the Mac has no cached icon with that hash |
| `handoff_icon` | fold->mac (v6) | `{"pkg":"...","hash":"<16 hex>","icon":"<base64 png>"}` |
| `handoff_open` | mac->fold (v6) | `{"pkg":"..."}` |
| `handoff_target` | fold->mac (v6) | `{"pkg":"...","live":bool,"link":"..."?,"url":"..."?,"place":"..."?,"media":{"title":"...","artist":"..."?}?,"web":["domain",...]?}` |
| `mac_handoff` | mac->fold | `{"offerId":"<uuid>","app":"...","icon":"<base64 PNG, max negotiated in hello>"?,"browser":true?,"pkg":"..."?}` or `{}` to clear |
| `mac_handoff_open` | fold->mac | `{"offerId":"<uuid>","requestId":"<uuid>"}` |
| `mac_handoff_target` | mac->fold | `{"requestId":"<uuid>","url":"..."?,"pkg":"..."?}`; absence of both means unavailable |

### Mac-to-Fold Handoff

A Fold that supports this feature includes `"macHandoff":true` in `hello`. The offer contains
the app display name, whether it is a browser or else the Android app that goes with it (`pkg`), an opaque ID and an optional PNG app icon. Android can advertise
`"macHandoffIconBytes":20480` to receive icons up to 128 pixels on a side. The previous default is
3 KiB at 32 pixels. The Mac sizes the PNG to fit the transport and periodically resends it with the same offer.
The Mac refreshes a live offer every
25 seconds and clears it on lock, sleep, or a switch to an unsupported app. The Fold forgets offers
after 70 seconds without a refresh or at disconnect. A user action on the Fold requests the target
for the current offer. The Mac checks that the same app is still active before it reads a browser
URL or returns a companion app. The Fold accepts a target only for its outstanding request and
opens it from the Continue activity. URLs must be HTTP(S) with a host and without URL credentials.
For companion apps, the Fold tries the Android package first and uses the URL if it is unavailable.

On Android 17 the Fold can also show an offer at the end of Android's own taskbar (Config, "Your Mac in the
taskbar", off at first). This changes nothing between the two apps: the shell service registers a companion
device, attaches a local socket pair as its link and offers a task there, and a tap sends the same
`mac_handoff_open`. A browser offer is shown as the default browser and opens the address the Mac answers with.
The Mac only makes offers for browsers and for the apps in its own list (`MacHandoffProtocol.companion`).
Any other offer is shown as the Android app named in `pkg`, or else a launcher app with the Mac app's name
(not at all if there is neither), and opens that app, whether or not the Mac answers; the Mac's address is not
used. Turning it off removes the companion device and puts Android's Handoff setting back.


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
- Permissions on the phone: Bridge's Config tab asks for them, or grant them with `adb shell pm grant`.
  Without READ_PHONE_STATE call mirroring is inactive. While it is active the notification listener skips
  `CATEGORY_CALL` notifications (the dialer's incoming/ongoing call) so the Mac doesn't get both.
- The Mac shows `ringing` as a time-sensitive notification with Answer / Decline, `active` with Hang up,
  and removes it on `ended`. With the legacy "Bluetooth hands-free" toggle on (default off; macOS refuses the
  HFP audio link (SCO) with the Fold, so it only carries Answer / Hang up) those go over HFP; otherwise
  `call_action` is sent. Call audio goes over Wi-Fi instead, see "Call audio (v5)".
- Logs on both sides never contain numbers or names.

### Hotspot (v4)
Instant hotspot: the Mac asks the Fold to turn its Wi-Fi hotspot on and joins it. Strictly on demand:
the Fold turns AirDrop off while its hotspot runs, so it never turns the hotspot on by itself.
- Both messages go **only over the encrypted BLE link** (never queued for LAN): `hotspot_state` carries the
  passphrase.
- `hotspot` Mac -> Fold, `{"on":true}` or `{"on":false}`. A body without a boolean `on` is ignored.
- `hotspot_state` Fold -> Mac after every attempt and change: `on`, `ssid` (`""` when off), `pass` (only when
  `on`; `""` for an open network), `error` (`null`, or a short human-readable reason, max 200 chars, e.g.
  Shizuku not running, tethering error code), and while on `by`: `"mac"` or `"phone"` (who turned it on; absent =
  `"mac"`). The Fold also sends it whenever the hotspot changes on the phone itself (soft AP broadcasts) and each
  time the Mac subscribes, so the Mac shows the real state. For `by:"phone"`, `pass` is `""` unless the Mac asked
  with `on:true`, and the Mac joins only then. The Mac treats "no answer in 45 s" as an error.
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
  A hotspot turned on on the phone has no auto-off. `on:true` for it only sends its state with the passphrase;
  `on:false` turns it off, since the Mac's switch shows it as on.
- Logs on both sides contain outcomes only, never the SSID or passphrase.
- The Mac joins with CoreWLAN (`scanForNetworks(withName:)` then `associate(to:password:)`), which needs
  Location permission to see SSIDs; it asks for it the first time the user presses Hotspot. Turning it off
  only sends `on:false`; macOS rejoins its usual network by itself.

### Call audio (v5)
"Hear calls on Mac" (Mac, default on) plays the active cell call on the Mac; "Use Mac mic in calls" (Mac, default
off, experimental) sends the Mac's mic into the call. macOS refuses Bluetooth HFP audio (SCO) with the Fold and
Samsung's `AudioManager.getCallDownlinkExtractionAudioRecord` / `getCallUplinkInjectionAudioTrack` throw
UnsupportedOperationException, so the audio goes over Wi-Fi, captured and played by the Fold's Shizuku
UserService (shell, uid 2000: CAPTURE_AUDIO_OUTPUT, CALL_AUDIO_INTERCEPTION, MODIFY_AUDIO_ROUTING).
- **No mDNS/Bonjour** (KDE Connect's mDNS is the AirDrop suspect). While FoldSync runs the Mac listens on one
  TCP port, ephemeral, on all interfaces; nothing is advertised.
- When a `call` with `state:"active"` arrives (including a repeat after a BLE reconnect while not streaming)
  and "Hear calls on Mac" is on, the Mac sends `audio_offer` **over BLE only**: `addrs` = its non-loopback IPv4
  addresses of interfaces that are up, VPN tunnels excluded, `en*` first, at most 8; `port`; `call` = the call
  id; `mic` = "Use Mac mic in calls" (informational: the Fold plays whatever mic frames arrive).
- The Fold accepts an offer only for its current active call id and only with Shizuku usable. The app passes
  the addresses, port, call id and both direction keys (`kFoldToMac`, `kMacToFold`, from PairingStore) to the
  UserService over AIDL (`startCallAudio` / `stopCallAudio`). The UserService connects out (the Fold never
  listens), trying each address with a 1.5 s connect timeout, streams, and closes when the phone leaves the
  call (app: call state IDLE -> `stopCallAudio`; UserService: `AudioManager.getMode()` not IN_CALL for 5 s),
  on an end frame or when the socket closes. An offer for the call that is already streaming is answered
  `busy same call`; an offer for another call replaces the stream. No reconnect: the Mac re-offers.
- **Stream framing** on that socket, both directions: `[u32 big-endian length][envelope]`, envelope exactly as
  above (Fold -> Mac sealed with `kFoldToMac`, Mac -> Fold with `kMacToFold`), length 1..16384. Envelope
  plaintext is `[u8 type][payload]`:

  | type | dir | payload |
  |---|---|---|
  | 1 `pcm` | both | PCM16 **little-endian**, 16 kHz, mono, normally 20 ms (320 samples, 640 bytes) |
  | 2 `end` | both | empty; the sender closes after it |
  | 3 `start` | fold->mac | UTF-8 call id; must be the first frame |

  The Mac accepts a connection only while it expects an offered call, closes it unless the first frame is a
  `start` (within 5 s) that decrypts and names that call, and closes after more than 5 frames that fail to
  decrypt. One stream at a time. Raw PCM (32 KB/s each way) is fine on a LAN; no codec.
- **Fold capture**: `AudioRecord` built with the shell Context (scrcpy-style FakeContext, `CallAudioProbe`)
  at 16 kHz mono PCM16. Prefers `VOICE_DOWNLINK` (3), with a `VOICE_UPLINK` (2) record as a level monitor;
  per 2 s window, if the downlink RMS is < 30 while the uplink RMS is >= 200 (or, without a monitor, after
  three silent windows) it switches to `VOICE_CALL` (4, both sides mixed) for the rest of the call and starts
  later calls on it (per UserService process). A downlink window with RMS >= 30 settles on the downlink.
- **Uplink injection (experimental)**: on the first Mac mic frame the UserService creates an `AudioTrack`
  (USAGE_VOICE_COMMUNICATION, CONTENT_TYPE_SPEECH, 16 kHz mono) with `setPreferredDevice` = the
  `AudioDeviceInfo` of type `TYPE_TELEPHONY` (18) from `getDevices(GET_DEVICES_OUTPUTS)` and plays the frames.
  It logs whether the sink exists, `setPreferredDevice`'s result and the routed device type. The Fold's own mic
  is not muted (`setMicrophoneMute` mutes the whole uplink on most HALs, injected audio included).
- **Fold earpiece**: while a stream runs, the UserService sets Samsung's HAL parameter
  `l_all_sound_mute_enable=true` (`SoundMuteGuard`) and sets it back to `false` when the session ends, when the
  service/app dies, and at UserService start if a marker file (`/data/local/tmp/foldsync_all_sound_mute`) shows it
  was left on. Tested on the Fold 6: it silences the earpiece while `VOICE_DOWNLINK` capture keeps the caller's
  voice. It mutes every sound on the phone for the call's duration. The framework STREAM_VOICE_CALL volume/mute
  is accepted by AudioService but ignored by the modem path, so it is no longer used.
- **Mac playback**: AVAudioEngine + AVAudioPlayerNode (16 kHz mono float, the mixer resamples) to the default
  output; starts after 100 ms (5 frames) are buffered and drops frames while more than 400 ms is queued.
  **Mac mic**: the same engine's input node with voice processing (echo cancelling) enabled, converted to
  16 kHz mono PCM16 and sent in 20 ms frames.
- The Mac's Info.plist has `NSLocalNetworkUsageDescription` (local network privacy for the listener) and
  `NSMicrophoneUsageDescription` (asked when "Use Mac mic in calls" is turned on).
- Logs on both sides: counts, RMS levels, sources, outcomes. Never audio, numbers, names or addresses.

### Handoff (v6)
A Handoff-style Dock icon on the Mac for the app open on the Fold. Like Handoff it is temporary: it shows only
while an app is open on the Fold and clicking it opens the same thing on the Mac. macOS's own Handoff icon can't
be fed by a third-party app (its activities come from `sharingd` over encrypted Apple-only adverts).
- **Fold, foreground**: while the Mac is subscribed, the app polls the Shizuku UserService every 0.5 s for the top
  task (`IActivityTaskManager.getTasks`, shell uid, ~0.4 ms; no dumpsys). Screen off or keyguard up skips the
  call and counts as "nothing open". The home app (any `CATEGORY_HOME` package except Settings' boot-time `FallbackHome`, and Samsung's launcher, which
  also hosts recents), FoldSync itself, and two failed reads in a row (Shizuku down; one alone keeps the
  previous app, so a stray empty read does not flicker the icon) are "nothing open". Momentary windows
  (`android` chooser, `com.android.systemui`, permission controller, share sheet) keep the previous app.
- `handoff` Fold -> Mac on every change and, while an app stays open, every 30 s as a heartbeat. "Nothing open"
  is sent once per change (`{"pkg":null}`), no heartbeat. Also re-sent on every new subscription.
  `app` = the app label. `link` = the task's intent data when its scheme is `http`, `https`, `geo` or `mailto`
  (max 2048 chars), i.e. the deep link the app was opened with (it doesn't follow navigation inside the app).
  `iconHash` = first 16 hex chars of the SHA-256 of the app icon rendered as a 128x128 PNG (re-rendered when the
  app updates). The icon bytes (~10-40 KB of base64) are not on `handoff`, so the tile shows without waiting for
  them: the Mac keeps icons on disk by pkg and hash (`~/Library/Caches/io.github.andrewhnn.foldsync.mac/handoff-icons/`)
  and sends `handoff_icon_req` once per connection for a hash it lacks; the Fold answers `handoff_icon`. Until it
  arrives the tile shows an older icon of that app, else its notification icon, else a generic one.
- **Mac**: shows a Dock icon (the app becomes `.regular`; menu-bar-only `.accessory` again when hidden) with the
  Android app's icon and a small phone badge. Hidden on `pkg:null`, when the BLE link drops, and 2 minutes after
  the last `handoff`. Setting "Show Fold apps in the Dock" (default on).
- `handoff_open` Mac -> Fold when the Dock icon is clicked. The Fold answers `handoff_target` after a deep read
  for that `pkg` (Shizuku UserService, a few seconds at most):
  - `media`: title/artist of that app's media session (`dumpsys media_session`; YouTube gives no video id).
  - `web`: the app's verified web domains (`pm get-app-links`), shortest first, max 8.
  - `url` (browsers) / `place` (Google Maps): from `uiautomator dump --windows` (2.5-3.3 s; fails while a
    video plays, 6 s timeout), only when that app is still in front. `url` is the address-bar text with
    `https://` added when the browser hides the scheme. `place` is the place in "Directions to <place>", else
    the search box text (English UI strings).
  - `link`: the link from the last `handoff`, when the app is still in front. `live` false = it no longer is.
- The Mac opens, in order: `url` (http/https) in the default browser; `link` (http/https) the same way; a place
  (`place`, or `link` with `geo:`) in Google Maps on the web; `mailto:` in the mail app; `media` as a search on
  the app's site (YouTube, Spotify) or a web search; the matching Mac app if installed (fixed table by `pkg`);
  the app's site (fixed table, else the first `web` domain). Nothing found: a short notification. If no
  `handoff_target` arrives within 8 s the Mac uses what it has from `handoff`.
- Logs on both sides: outcomes and counts only, never links, titles or places.

Clipboard loop guard: after applying a received `clip`, each side remembers its text and does not
send it back when its own watcher sees the same text.

## Screen sharing (v6)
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
| `screen_start` | mac->fold | `{"sid":"<uuid>","mode":"extend"\|"mirror"\|"app","salt":"<base64url 16 bytes, no padding>","port":n,"addrs":["192.168.1.20","100.64.1.2"],"buffer_ms":n?}` |

Mode `app` (v6): the Mac's user clicked a mirrored notification. The body adds `"notif_key"` (the notification's key) and `"pkg"`. The Fold creates a new virtual display of its own (1080x2336, 420 dpi; public, own content only, touch, trusted, own focus, destroy content on removal), opens the notification's content intent on it (sent as shell with the launch display set; else the package's launcher activity via `am start --display`) and streams it exactly like `mirror` (HELLO `"mode":"app"`; the Mac shows it in a window titled with the app name and its input is injected into that display). Ending the session removes the display; the app's activities on it are closed.
| `screen_stop` | both | `{"sid":"<uuid>","reason":"..."?}` (the Fold also sends it when it cannot start, with `reason`) |
| `screen_ask` | fold->mac | `{"mode":"extend"\|"mirror"\|"stop"}`: an assistant on the Fold (Gemini, through FoldSync's AppFunctions) asks the Mac to start or stop a session. The Mac acts as if its menu item was chosen (`mirror` opens Fold Mirroring when installed) and then sends `screen_start` / `screen_stop` as usual. Older Macs ignore it. |

`buffer_ms` (optional, extend only; absent or 0 = low latency) asks the Fold for smooth playback: each decoded
frame is shown at the cadence of its pts, starting `buffer_ms` behind its arrival, so delivery gaps shorter than
the delay are hidden (FramePacer on both sides). The delay then adapts: a frame whose slot has passed is shown at
once and shifts the schedule by its lateness (nothing is dropped or bunched); every 3 s the delay moves towards the
largest gap seen plus 8 ms, at most 1 ms per frame; it never exceeds 300 ms. The Fold paces compressed frames
before decoding and renders each one as soon as it is decoded. In mirror mode the Mac applies the same pacing to its own display; nothing changes on the wire.
The Mac menu's Playback setting (Low latency / Smooth, 120 ms) picks it.

`addrs` are the Mac's IPv4 addresses, best first (Wi-Fi/Ethernet, then Tailscale). The Fold tries each with a
2 s connect timeout and keeps the first that connects.

In `mirror` and `app` mode the Fold follows the link's speed (BitrateControl): it starts at 12 Mbps, or at 3 Mbps
when it connected to a Tailscale address (100.64.0.0/10), and moves between 1 and 12 Mbps depending on how long the
unacknowledged bytes in its socket would take to drain. Nothing changes on the wire.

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
| 0x01 | HELLO | fold->mac, first frame | UTF-8 JSON `{"sid":"...","mode":"...","w":px,"h":px,"dpi":n}` (+ `"view"` in extend, see VIEW); w/h = Fold surface (extend) or screen (mirror) size |
| 0x02 | SIZE | fold->mac (extend) | UTF-8 JSON `{"w":px,"h":px,"dpi":n}` when the Fold's surface changes (folded/unfolded, rotated) |
| 0x03 | VIEW | fold->mac (extend) | UTF-8 JSON `{"view":"extend"\|"mirror"}`: show the virtual display, or the Mac's main display letterboxed to the Fold's size (the Mac then removes the virtual display, maps touches through the letterbox and sends a new VIDEO_CONFIG). Sent from the Fold's bottom bar; the HELLO carries the last choice |
| 0x04 | DISPLAY_CONTROLS | mac->fold (extend) | First optional byte: 0 for general controls, 1 when Pixelmator Pro is active. Second optional byte: 1 if the Mac can start the Touch Bar simulator. |
| 0x10 | VIDEO_CONFIG | sender of video | `[w u32][h u32]` + H.264 SPS and PPS in Annex B (start codes). Sent before the first frame and on every size change |
| 0x11 | VIDEO_FRAME | sender of video | `[flags u8: bit0 = key frame][pts u64, microseconds]` + one H.264 access unit in Annex B |
| 0x12 | KEYFRAME_REQ | receiver of video | empty: send a key frame soon |
| 0x13 | TOUCH_BAR_FRAME | mac->fold (extend) | JPEG of the simulator controls (up to 512 KiB). Empty hides the strip. |
| 0x20 | TOUCH | input sender | `[action u8: 0 down, 1 up, 2 move, 3 cancel][pointer u8][x f32][y f32]`; x, y in 0..1 of the video frame. Extend can append S Pen data (below). |
| 0x21 | SCROLL | input sender | `[x f32][y f32][dx f32][dy f32]`; position in 0..1, dx/dy in wheel notches (positive = right/up) |
| 0x22 | KEY | mac->fold (mirror) | `[action u8: 0 down, 1 up][keycode u32 (Android KeyEvent)][meta u32 (Android meta state)]` |
| 0x23 | TEXT | mac->fold (mirror) | UTF-8 text to type (from the Mac's input method; see Keyboard) |
| 0x24 | HID_REPORT | mac->fold (mirror, app) | 8-byte HID boot keyboard report `[modifiers][0][key1..key6]`; only when the HELLO had `"kbd":"hid"` |
| 0x25 | DISPLAY_SHORTCUT | fold->mac (extend) | One byte: 0 Undo, 1 Redo, 2 Escape, 3 Paint, 4 Erase, 5 Smaller Brush, 6 Larger Brush. Drawing shortcuts require active Pixelmator Pro. |
| 0x26 | TOUCH_BAR_TOGGLE | fold->mac (extend) | One byte: 0 close, 1 open. Only sent when DISPLAY_CONTROLS advertises the simulator. |
| 0x27 | TOUCH_BAR_INPUT | fold->mac (extend) | The original 10-byte TOUCH payload in strip coordinates, with pointer 0 and action 0–3. |
| 0x30 | PING | both | empty, every 2 s; a side that hears nothing for 6 s ends the session |
| 0x3F | BYE | both | empty; then close |

Video goes Mac->Fold in `extend` and Fold->Mac in `mirror`; input goes the other way. Mirror mode maps the
mouse to pointer 0 (left button = touch; right button = KEY BACK; middle = KEY HOME) and the scroll wheel to
SCROLL. Extend mode sends one-finger touches as TOUCH and two-finger drags as SCROLL.

### S Pen and display controls (extend sessions)

S Pen input uses the standard TOUCH prefix, then appends `[tool u8: 1 pen, 2 eraser][pressure f32][tilt f32][orientation f32]`.
The pressure is normalized to 0..1. Angles are in radians, with tilt measured from vertical and orientation measured
clockwise from the top of the Fold. Actions 4 and 5 on pen frames mean hover and proximity exit. An older Mac applies
the original mouse behavior to contact events and ignores hover and exit. Finger input keeps the original payload.
The Mac posts tablet-tagged mouse events and advertises pressure and tilt capabilities in proximity events. It releases any active
stroke on a display change or disconnect.

The Fold reserves a bottom bar inside Android's gesture insets. Its menu contains display mode, disconnect
and Mac keyboard shortcuts. Paint, Erase and brush size appear in that menu when Pixelmator Pro is active.
When the Fold includes `"touchBar":true` in its extend HELLO and an installed Xcode bundles
`IDETouchBarSimulatorService.xpc`, the Fold starts the native Touch Bar automatically. The Mac runs the
simulator in a child process, keeps its window on a separate virtual display and captures its content without
the title bar. The native controls reflect the foreground Mac app. The Fold preserves the strip's aspect ratio
and keeps the Fold Sync menu alongside it. The virtual display is released when the screen session ends.

### Keyboard (mirror and app sessions)
For each mirror or app session the Fold creates a virtual USB-style boot keyboard with the kernel's UHID driver
(`/dev/uhid`, open to the shell user, as in scrcpy's `--keyboard=uhid`), named "FoldSync Mac keyboard", and
removes it when the session ends. It is created on the USB bus (BUS_USB): Android counts only USB and Bluetooth
keyboards as external, and only an external keyboard counts as "a hardware keyboard is connected". While a
session holds it, the Fold also turns the secure setting `show_ime_with_hard_keyboard` (Physical keyboard >
Show on-screen keyboard) off if it was on, and turns it back on when the last session ends; a marker file
(`/data/local/tmp/foldsync-show-ime-restore`) puts it back after a session that did not end cleanly, when the
screen service next starts. So the on-screen keyboard stays hidden from the start of the session, not only after
the first key. Android treats it as a real hardware keyboard: Ctrl shortcuts work, and the layout set for it under Settings > General management > Physical keyboard
applies (leave it at English (US)). When the keyboard exists the HELLO carries `"kbd":"hid"`; a Fold that can't
create it (or an older build) leaves it out and the Mac falls back to KEY events.

The Mac window sends:
- Raw keys (Return, Tab, Delete, Esc, arrows, Home/End/Page, F-keys, and any key with Control or Command) as
  HID_REPORTs carrying the whole keyboard state. Shift = Shift, Command and Control = Ctrl, Option = Alt. Mac
  text navigation is translated: Option+arrow/Delete = Ctrl+arrow/Delete, Command+Left/Right = Home/End,
  Command+Up/Down = Ctrl+Home/End. Command+Q/H/M/W/`/, stay on the Mac. Android repeats held keys itself.
- Everything else goes through the Mac's input method first (Vietnamese Telex, dead keys, other layouts); the
  text being composed is shown over the bottom of the window. Committed text that is plain ASCII is typed as
  HID key taps on the US layout; anything else is sent as TEXT.
- TEXT on the Fold: typed as key events when every character is on the virtual key map, else pasted: the Fold
  puts it on the clipboard as shell (marked sensitive, with SystemUI's suppress-overlay extra and
  `io.github.andrewhnn.foldsync.TYPING`), sends Ctrl+V (or KEYCODE_PASTE without the HID keyboard), and puts the
  user's clip back 1.5 s after the last paste. Clipboard sync skips clips with the TYPING extra.

### Universal Control (v8, `control` sessions)
The Mac's own keyboard and mouse drive the Fold when the pointer is pushed past the Mac's screen edge on the
side where the Fold sits (Settings → Screen → Universal Control). A fixed placement uses that edge. Auto uses
the first left or right edge that successfully hands off the pointer and keeps it for the session. No video is sent: the
user looks at the Fold itself. It is a screen session with mode `control`, started by the Mac the first time
the pointer is pushed past the edge (`screen_start` as above, without `buffer_ms`). If the pointer stays
at that edge, it crosses as soon as the Fold connects. Moving away or clicking cancels the pending crossing.
A progress cue appears at the Mac's edge for the initial connection. Universal Control is off while an extend,
mirror or app session runs or starts: the Mac ends the control session (`screen_stop`), turns its event tap off
and turns it back on when screen sharing ends. Otherwise the session stays connected while the pointer is back on the Mac. Turning off the Fold's
screen, disconnecting, or disabling Universal Control ends it. The next push starts a new session.

The Fold's HELLO is `{"sid","mode":"control","w","h","dpi"}` with display 0's logical size (rotation applied)
and density; it sends SIZE (same JSON) when that changes (folded/unfolded, rotated). Mac -> Fold:

| type | name | payload |
|---|---|---|
| 0x28 | POINTER | `[buttons u8: bit0 primary][x f32][y f32]`, x, y in 0..1 of display 0. The whole pointer state: the first one after start or POINTER_LEAVE means the pointer has entered the Fold |
| 0x29 | POINTER_LEAVE | empty: the pointer went back to the Mac |
| 0x2B | POINTER_MOVE | `[buttons u8][dx f32][dy f32][side u8]`, only when the Fold's HELLO has `"exit":"fold"`: a mouse move in Fold pixels (Mac delta × `dpi / 160 * speed`) and where the Fold sits (0 left, 1 right, 2 above, 3 below of the Mac). Sent instead of POINTER for moves; POINTER still comes on entry and button changes |
| 0x2A | POINTER_EXIT | Fold -> Mac, same sessions: `[fraction f32]`, the pointer was pushed past the Fold's edge that faces the Mac, this far along it (0..1) |
| 0x21 | SCROLL | as above, at the pointer |
| 0x22 | KEY | right button = BACK, middle = HOME, side buttons = BACK |
| 0x24 | HID_REPORT | the Mac keyboard's whole state, as in Keyboard below, sent only while the pointer is on the Fold |

The Mac keeps the pointer position itself. Mouse deltas (already accelerated by macOS) move it by
`dpi / 160 * speed` Fold pixels per Mac point, clamped to the display. Pushing past the Fold's edge that faces the Mac sends
POINTER_LEAVE and puts the Mac pointer back at the matching place on its edge. A Fold whose HELLO has
`"exit":"fold"` owns its pointer instead: the Mac sends its moves as POINTER_MOVE, keeps its own copy only
inside the Fold's screen, and leaves when the Fold sends POINTER_EXIT (at that fraction), then sends
POINTER_LEAVE as usual. The Fold sends it once the pointer, at its Mac-facing edge, has been pushed 24 dp
further with no button held. The next handoff restores the
last position on the Fold, even if the display size changed in the meantime. While the pointer is on the Fold
the Mac hides its own pointer, freezes it, and swallows mouse, scroll and key events (an event tap, which needs
Accessibility); pressing Control+Option+Command together brings it back at once. Entering needs a push of 24 points past the edge, with no button held, so a scroll bar
at the edge stays usable. If the link drops, the Mac gets its pointer back at once.

The Fold (shell UserService) injects mouse events (SOURCE_MOUSE: hover moves, primary button press/release,
scroll) into display 0 only until its virtual mouse exists. On entry the Fold creates a virtual USB mouse
with UHID ("FoldSync Mac mouse", 3 buttons, relative 16-bit X/Y), so Android draws its default arrow above every
window, the lock screen and shade included, and from then on the mouse carries the moves and the primary button:
Android clicks, drags and runs its gestures under its own arrow, as with a real mouse (injected events from a
second device would cancel the mouse's, and the other way round). The new arrow is put at the entry point once
(into the corner, across, and one fix from IInputManager.getCursorPositionInLogicalDisplay); after that Android
owns its position, and nothing moves it but the Mac's moves (divided by Android's dpi/160 pixels per count).
The Mac's moves are already accelerated by macOS (mouse or trackpad), so while the pointer is on the Fold it
turns Android's mouse acceleration off and the pointer speed to default (system settings
mouse_pointer_acceleration_enabled = 0, pointer_speed = 0) and puts the user's values back when it leaves; a
marker file (/data/local/tmp/foldsync-mouse-restore) keeps them, so the next start fixes a session that died. The Fold reads the arrow's position when a move pushes towards the Mac-facing edge, to
decide POINTER_EXIT. Scrolls stay injected, at the arrow. If /dev/uhid can't be opened, and until the mouse
exists, the Fold tracks the position itself from the moves, injects mouse events (SOURCE_MOUSE: hover moves,
primary button press/release) and the app draws a pointer in an overlay window instead (SYSTEM_ALERT_WINDOW,
granted by shell with appops,
no prompt; offset one pixel from the hot spot, never takes touches, hidden under the lock screen). On entry it
wakes the screen and creates the UHID keyboard from Keyboard below; on POINTER_LEAVE it releases any held button,
removes the keyboard (the on-screen keyboard comes back) and the mouse, and hides the pointer. Keys are raw HID only: the Mac's input method is not used here, so
text is typed with the Fold's physical keyboard layout.

### Universal Control over Bluetooth (v9)
A `control` session can run over BLE instead of the Wi-Fi, so the cursor keeps working when the Wi-Fi is slow
or missing (around 15-30 ms per update instead of a few ms, but steady). The GATT service gains a third
characteristic, `ctl` `6b0f0004-...`: the Mac writes to it **without response**, the Fold notifies on it. Each
write or notification is exactly one sealed frame, `[ciphertext || tag]` of `[type u8][payload]` (no length
prefix, no chunking; every control frame fits one ATT packet at the MTU macOS negotiates). Frames, PING/BYE and
the counter nonces are as on the TCP link, with keys of their own so the two never share a nonce:
`kBle = HKDF-SHA256(IKM = the direction's session key, salt = ASCII "foldsync-control-ble", info = ASCII "ble", L = 32)`.
The Mac subscribes to `ctl` after `tx`; an older Fold has no `ctl`, and the Mac then never offers BLE.

`screen_start` for `control` adds `"ble":true` when the Mac can take the session over BLE. The Fold tries the
`addrs` as before; if none connects (or `addrs` is empty, with `port` 0: Bluetooth only), it sends its HELLO on
`ctl` instead and the session runs there. The Mac accepts the HELLO from whichever transport brings it first.

The Mac starts with Bluetooth only when the user turned on "Use Bluetooth only", when it has no LAN address,
or for 10 minutes after the Wi-Fi was found bad. Mid-session, on the TCP link it sends each PING with an 8-byte
payload (its monotonic clock, ns); the Fold echoes it as PONG (0x31; only for PINGs with a payload, so older
Macs never see it). Two round trips of 150 ms or more in the last four, one of 500 ms, a ping unanswered by
the next one, or the link dropping makes the Mac switch: it ends the TCP session with BYE and starts a new
`control` session over Bluetooth only. The pointer stays where it was: once the new session is ready the Mac
sends POINTER again and the Fold re-enters. While a BLE link is backed up, the Mac collapses consecutive
POINTERs with the same buttons into the latest and adds up consecutive SCROLLs.

The Fold's shell service can't reach the GATT server, so in a BLE session the app decrypts the Mac's frames and
hands them over (`IScreenService.controlFrame`), and encrypts the service's frames
(`IScreenCallback.onControlSend`).

### Live activities (v7)
- `live`: Fold -> Mac for ongoing "live" cards: Android 16 promoted notifications (`FLAG_PROMOTED_ONGOING`,
  `ProgressStyle`) and Samsung Now Bar cards (`android.ongoingActivityNoti.*` extras, e.g. Clock timer and
  stopwatch). Sent before the normal filter, which still drops other ongoing notifications. Calls (CallStyle) and
  group summaries are excluded. Same master and per-app switches as notifications.
- `title`: Samsung `nowbarPrimaryInfo`/`primaryInfo`, else the title. `status`: Samsung `secondaryInfo`, else
  `shortCriticalText`, else the text.
- Clock: `up` counts from `clockAt`; `down` counts to `clockAt` (started at `clockFrom`, so the Mac draws the
  remaining fraction); `paused` shows `clockText`. The Mac draws the ticking itself, so a running clock needs no
  updates. For Samsung the Fold inflates `chronometerRemoteView` and reads its Chronometer (base and direction);
  for the Clock timer it falls back to `when` + the total in `secondaryInfo` ("15 m / 14:36"). Paused = an action
  titled Resume.
- Rate: a visible change goes at once; progress-only changes at most once per 2 s (latest value flushed).
- `{"key","ended":true}` when the notification is removed. Not queued while the Mac is not subscribed; instead the
  Fold re-sends every live card on each new subscription. The Mac ends all cards when the link drops.
- `actions`: up to 3 button titles (actions without a RemoteInput). `live_action` Mac -> Fold fires action `i` of
  the notification `key`. On the Mac, Live Activity buttons are `foldsync://live/action?key=..&i=..` links.
- Optional richer fields (all may be absent; older Macs ignore them), matching what Android's Live Update card shows:
  - `sub` (subText, header), `text` (contentText or bigText; the Mac shows it instead of `status` when present;
    empty for Samsung cards, whose detail stays in `status`), `chip` (`shortCriticalText`, the status-bar chip text).
  - `whenAt`: the header time, sent only when it lies in the future (an end or arrival time) and there is no clock.
  - `ProgressStyle` (Android 16): `segments` `[{"f":share,"color":"#RRGGBB"?}]` (shares of the bar, summing to 1;
    a single plain segment is omitted), `points` `[{"f":position,"color"?}]` (0..1), `"styled":false` when
    `isStyledByProgress` is off (default: the part ahead of the progress is faded). A colour comes from the
    segment/point colour, else its semantic style (INFO blue, SAFE green, CAUTION amber, DANGER red), else the
    card accent. Up to 24 segments and 12 points. Start/end/tracker icons are not sent.
  - `MetricStyle` (Android 17): `metrics` (up to 3) `[{"label","text","unit"?,"clock":"up"|"down"|"paused"?,"at":ms?,
    "color"?}]` and `critical` (index). Fixed values (text, int, float, date, time) arrive formatted in the
    Fold's locale; timers and stopwatches as a clock (`at` = zero time) that the Mac ticks itself.
  - `icon`: the app icon as a 48x48 PNG (base64), with the first card of each app per subscription.
  - The Fold reads these styles with `Notification.Builder.recoverBuilder` and the styles' public getters (the
    extras keys are not public), so a failure only drops the rich fields.
- Mac: a Live Activity per key (ActivityKit, macOS 27.3+, needs FoldSyncLive.appex built by `bundle.sh`), plus the
  cards in the menu; without Live Activities the menu bar label shows the newest card's clock (else `chip`).
  The card follows Android's layout: header (icon, app, sub-text, end time), title with the clock, text, metrics,
  the segmented bar with points, and the buttons sharing one row. The icon is downscaled to 40 px for ActivityKit.

### The Mac's battery

The Mac's level and charging in Google's Battery widget on the Fold. Off at first, turned on in Bridge's settings on the
Mac. The widget lists paired devices with a connected profile and reads the level (metadata key 18) and charging (19)
from the phone's Bluetooth record, which the Fold writes through Shizuku.

- `mac_battery`: sent after `hello`, on a change of level or charging, and every 30 minutes; `{"on":false}` when off.
  `address` is the Mac's classic Bluetooth address. `mark` is false while the Mac's legacy call switch is on.
- The Fold, for the paired device with that address: with `mark`, first sets its device type (key 17) to `Watch`, which
  keeps Android from using it for calls, then writes 18 and 19. It answers `mac_battery_state`; `marked` is true only
  when the type is in place.
- The Mac opens a hands-free link to the Fold only after `marked:true` (with the call switch on, as before, without it),
  drops it when switched off or on `marked:false`, and after a drop waits for a new answer. Once connected it also sends
  `AT+ANDROID=SINKAUDIOPOLICY,1,2,1`, which the Fold remembers, and closes any audio link that opens.
- The Fold removes 18 and 19 on `on:false`, when the hands-free link or the pairing is gone, and after 2 hours without a
  `mac_battery`. Key 17 goes back to what it was only if Bridge wrote it, and only once the hands-free link is down.

Not tested on a phone yet: any of this with a Mac.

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
Fold (the call-audio connection lives only for one call, outgoing from the Fold; a screen-sharing session holds one
outgoing TCP connection, and a low-latency WifiLock in extend mode, for as long as the user keeps it running), no
mDNS, and no hotspot except the instant hotspot above (only on the Mac's explicit request, with auto-off). See
`kde-connect-diagnosis.md` once it is written.

## Image and file transfers (transferV1)

Both apps must advertise boolean `transferV1` in their authenticated BLE `hello`. The
existing text `clip` message is unchanged. A Fold-originated transfer starts with
`transfer_request` carrying a lowercase UUID `id` and `purpose` (`clipboard` or
`file`). The Mac replies with `transfer_offer` or can initiate with an unsolicited
offer. The offer carries a fresh lowercase UUID `id`, `purpose`, TCP `port`,
and up to six IPv4 addresses in `addrs`. A reply also carries the Fold's request UUID
in `request`. Either side can stop negotiation or transfer with `transfer_cancel`
and the associated UUID. A busy Mac may respond with `busy: true` to let the Fold retry.

The Fold opens the TCP socket to the Mac. Transfer frames reuse the screen TCP length
prefix and counter-nonce AES-GCM. Per-direction keys use HKDF-SHA256 with the corresponding
directional pairing key, UTF-8 salt `foldsync-transfer-v1:<offer UUID>`, UTF-8 info
`transfer`, and 32-byte output. The Fold sends frame `0x01` with the offer UUID as
UTF-8. The Mac accepts a connection only after authenticating that frame.

| Frame | Payload |
| --- | --- |
| `0x40` Metadata | JSON with `purpose`, `name` (basename), `mime` and `length` (bytes) |
| `0x41` Pull | Empty. Receiver asks for the next chunk or digest. |
| `0x42` Chunk | 1 to 256 KiB of file data |
| `0x43` Digest | Raw SHA-256 of all file data, in order |
| `0x44` Acknowledgement | Empty. Receiver validated and published the payload. |

The receiver stages bytes in temporary storage and validates length, purpose, and digests
before publication. Clipboard accepts PNG and JPEG up to 32 MiB. Regular files can be up
to 512 MiB. One transfer runs at a time on a separate socket from mirroring and Universal
Control. Offers expire after 15 seconds. An established exchange has a 20-second read
or progress timeout and a 10-minute overall limit.

Peers also advertise `fileClipboardV1` to enable the `fileClipboard` purpose. It uses the
file size limit and the same encrypted stream, but the receiver publishes the validated
file as a clipboard file URL on macOS or a `content://` item on Android. The receiver
checks that the clipboard has not changed since the offer before publishing it. A peer
without this capability continues to use text and image clipboard and explicit file drops.
The first implementation accepts one file clipboard item per copy.

## The Mac's files

The Mac's home folder in Android's Files app and file pickers, read only. Off at first, turned on in Bridge's settings
on the Mac. After `hello` and on a change the Mac sends `files_state` `{"on":bool}`. While it is on, the Fold sends
`files_open` `{"id":"<uuid>"}` when somebody looks at the files, and the Mac answers `files_offer`
`{"id":"<fresh uuid>","request":"<uuid>","port":n,"addrs":[...]}`. The Mac accepts one connection at a time, and a new
request ends the one before.

The Fold connects to the Mac with the frames of a transfer. The keys use HKDF-SHA256 with the directional pairing key,
salt `foldsync-files-v1:<offer id>`, info `files`, 32 bytes. The first frame is `0x01` with the offer id. Then the Fold
asks, one question at a time:

| Frame | Payload |
| --- | --- |
| `0x50` Request, fold->mac | `{"op":"list"\|"stat"\|"read","path":"...","at":n?,"count":n?,"size":n?,"modified":ms?}` |
| `0x51` Reply, mac->fold | `{"entries":[{"name","dir","size","modified"}]?,"more":bool?,"error":"missing"\|"denied"\|"changed"\|"waiting"\|"failed"?}` |
| `0x52` Data, mac->fold | 0 to 256 KiB of a file, empty at its end |

`path` starts at the home folder, empty for the folder itself. `at` is the number of entries to skip for a list (up to
400 in one reply) and the byte to start at for a read. The next page starts after all the entries sent, also any that the
Fold leaves out. Hidden files, links and the Library folder answer `missing`. `denied` means that macOS hasn't given
Bridge the folder. A connection without questions for two minutes ends. The Fold gives one that it left alone for over
5 s only 3 s to answer before it asks for a new one.

A read carries the `size` and `modified` that `stat` gave when the Fold opened the file. When the Mac opens the file for
it and they differ, it answers `changed`, so that the Fold never joins two versions; an already open file is read on.
Without these fields there is no check. A file that is only in iCloud answers `waiting`, and the Mac starts to download
it. The Fold reads the first part while it opens a file, so that this fails the open.
