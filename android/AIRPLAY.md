# AirPlay in FoldSync

The app offers a **FoldSync AirPlay** Quick Settings tile. Tap while idle to
open the receiver picker; tap while casting to stop. The tile was added to the
Fold's Samsung Quick Settings list. It is separate from Samsung's **Media
output** device list, which uses privileged system audio routing.

FoldSync's **AirPlay** screen (the **AirPlay** card on the main screen, or the
tile) shows what is casting at the top, with **Stop casting**, then the devices
found on this Wi-Fi. Tapping a Mac or Apple TV opens a sheet with **Mirror screen
and audio**, **Mirror screen only** and **Audio only**; tapping a speaker starts
audio straight away. While a cast is up, other devices are disabled until it is
stopped.

The picker discovers AirPlay and RAOP receivers on the
current Wi-Fi network. Audio casting asks Android for `RECORD_AUDIO` and
MediaProjection playback capture consent, then starts a foreground service.
The service reuses Kite's AirPlay 2, RAOP and audio capture code. AirPlay 2
speakers such as HomePod use the tested transient pairing, PTP and PCM path;
mirroring-capable HAP receivers use a sound-only mirror session.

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
