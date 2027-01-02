# AirPlay in FoldSync

The app offers a **FoldSync AirPlay** Quick Settings tile. Tap while idle to
open the receiver picker; tap while casting to stop. The tile was added to the
Fold's Samsung Quick Settings list. It is separate from Samsung's **Media
output** device list, which uses privileged system audio routing.

FoldSync's AirPlay picker opens as a sheet from the bottom of the screen, over
whatever app is showing, whether it comes from the tile, the cast notification or
the **AirPlay** card on the main screen. Swipe it down or tap **Done** to close it.
The top shows what is casting with **Stop** (or **Cancel** while connecting), then
the devices found on this Wi-Fi. Tapping a Mac or Apple TV unfolds **Screen and
audio**, **Screen only** and **Audio only** under its row; tapping a speaker starts
audio straight away. While a cast is up, other devices are disabled until it is
stopped.

The picker discovers AirPlay and RAOP receivers on the
current Wi-Fi network. Audio casting asks Android for `RECORD_AUDIO` and
MediaProjection playback capture consent, then starts a foreground service.
The service reuses Kite's AirPlay 2, RAOP and audio capture code. AirPlay 2
speakers such as HomePod use the tested transient pairing, PTP and PCM path;
mirroring-capable HAP receivers use a sound-only mirror session.

### Audio capture and volume

With Shizuku running, audio is captured as the shell user and leaves the Fold's
speaker while casting. What is captured follows the choice in Android's capture
prompt:

- **A single app:** only that app, through an AudioPolicy loopback mix of its
  uid (`MODIFY_AUDIO_ROUTING`), taken before the media volume. Other apps keep
  playing on the Fold, and the media volume bar keeps controlling them. The
  receiver's volume follows **FoldSync's own slider** in Sound Assistant's
  individual app volume (Good Lock → Sound Assistant; add Bridge). Sound
  Assistant only shows sliders for apps that are playing, so FoldSync plays a
  looping silent media track (no audio focus) for the cast. Its per-app volume
  (One UI `AudioManager.getAppVolume`, polled every 0.2 s) maps 0–100 to
  −30..0 dB, 0 mutes, and starts at the receiver's level. Samsung's per-app volume
  is applied before the loopback capture (measured: 100 → 0 dB, 75 → −10.7,
  50 → −21.9, 25 → −34.8), so the cast app's own slider is held at 100 for the cast
  and restored after. The media volume does not change what is captured (checked
  with the bar moved mid-playback). An earlier build put the speaker in
  absolute-volume mode so the media bar drove the receiver; that took volume
  control of the phone away.
  **Without Samsung's per-app volume** (Pixel, no Sound Assistant): the receiver gets a slider of its own in
  FoldSync's AirPlay sheet, and a remote-playback media session offers the same level to Android's volume panel
  and keys. It starts at the receiver's own level, or halfway when the receiver doesn't say. Classic AirPlay 1
  (RAOP) speakers have no volume control from FoldSync, and a change made on the receiver isn't read back. Checked on a
  Pixel 9 Pro Fold (Android 17) with a HomePod: capture works, the volume panel lists the slider, and the volume
  keys changed the phone's own media volume in one test and the receiver's in another.
- **Entire screen:** the whole output (REMOTE_SUBMIX). The Fold's media volume
  scales the capture, so the receiver is set to full and the Fold's bar sets the
  loudness, starting where the receiver was.

The chosen app is found from the projection's launch cookie, which Android also
puts on the chosen app's task. Shell audio goes through a 1 s jitter buffer that
releases it at a steady real-time pace: the AirPlay 2 sync beat follows how much has
been sent, so uneven capture was heard as hiccups. Stalls under 1 s are absorbed;
longer gaps become silence so the receiver keeps its clock, and a backlog more than
0.5 s past the delay is cut back to it. The capture, jitter and sender threads run at
urgent-audio priority, the sender on its own thread: the app process sits in a
background cgroup, and the sender was starved for about a second at a time. Without Shizuku, MediaProjection playback
capture is used and the Fold is muted instead.

AirPlay 2 speakers get a 2 s buffer: a receiver that runs dry stays silent (0.5 s
went silent for good on a HomePod after a few minutes), and SETUP asks for a latency
window of 0 to 2 s to match. Audio is about 3 s behind the Fold in all.

Mirroring-capable receivers offer **Mirror screen and audio** and **Mirror
screen only**. FoldSync
encodes the Fold display as H.264 and sends the codec configuration and video
frames through Kite's AirPlay mirror session. Rotation updates the frame size.
The combined mode also captures playback audio as ALAC in the same AirPlay
session. The silent mode never starts audio capture. A PIN or password prompt
appears if the receiver requires one.

The AndroidX media route provider experiment is disabled. YouTube saw the Mac
as a route, but selecting it only invoked FoldSync's route callback and left
YouTube waiting for a remote playback receiver. AirPlay screen mirroring does
not implement YouTube's remote playback protocol. To show YouTube video on the
Mac, start **Mirror screen and audio** in FoldSync and play the video on the
Fold. Some protected videos may block screen or audio capture. Samsung's global
**Media output** panel did not show the HomePod during the device check.

For direct URL playback, Android's `CATEGORY_REMOTE_PLAYBACK` route sends
`ACTION_PLAY`, pause, seek, status and stop commands to a route controller. An
AirPlay URL sender could translate supported commands for a receiver that can
fetch the media URL itself. Mac AirPlay Receiver URL support has not been
verified; an unauthenticated `/play` probe returned 403. YouTube's Cast button
uses Google Cast discovery and receiver commands, so an AirPlay URL sender
alone would not make that button work.

On the Fold, FoldSync discovered **Living Room** as `AudioAccessory5,1` and
**moo** as `Mac14,2`. The user confirmed that FoldSync's audio, silent screen,
and combined screen and audio modes work.

## Why it isn't in Samsung's Media output panel or YouTube's cast button

- **Media output panel:** Android builds that panel from the system's own routes
  (phone speaker, Bluetooth, Samsung's Smart View and Google Cast) plus, for one
  app at a time, routes that app asked for. A normal app can't add a device that
  takes everyone's audio. Android has an unreleased, hidden API for this
  (`MediaRoute2ProviderService.onCreateSystemRoutingSession`, behind the
  `enable_mirroring_in_media_router_2` flag); revisit once it is public. The
  Quick Settings tile is the system-level entry until then.
- **YouTube:** its cast button only finds Google Cast receivers (and TVs linked
  by code) and then speaks the Cast protocol, so no AirPlay sender can appear
  there. Mirror screen and audio is the way to show YouTube on a Mac.

### What HomePod Bridge does differently

[HomePod Bridge](https://github.com/OneUI-Mods/HomePodBridge) (Apache-2.0) does
put HomePods in One UI's Media output panel, but only as a Vector/LSPosed module
scoped to System UI: it hooks System UI's `MediaRouter2Manager`
(`getAvailableRoutes` / `getTransferableRoutes`) to add its routes and catches
the transfer when one is picked. That needs root and an Xposed framework, so it
doesn't apply to a stock Fold. Checked on Dec 13 against its v0.2.30.

Ideas from it that a normal app can use:

- **Done here:** a low-latency Wi-Fi lock while casting, and DSCP EF (voice
  priority) on the AirPlay audio sockets. Both are FoldSync's own code.
- **Cast choosers in other apps:** its `MediaRoute2ProviderService` copies the
  `com.google.android.gms.cast.CATEGORY_*` features an app asks for onto each
  route, plus the AndroidX MediaRouter extras, so receivers show up in that
  app's cast list. Its own notes say the app's Cast router still can't accept an
  AirPlay route, which matches our YouTube result above, so this isn't worth
  adding for YouTube.
- **Now playing:** it reads the active media session's title, artist and artwork
  and sends them to the receiver. FoldSync already has notification access, so
  this is possible without root, but Kite has no metadata sender yet.
- **Start muted:** every connection starts at 0% volume and is raised by hand.

Root-only parts it has that we can't use on the Fold: the System UI panel and
volume-key hooks, forced Wi-Fi low-latency with the screen off, and its
low-latency audio HAL capture path.
