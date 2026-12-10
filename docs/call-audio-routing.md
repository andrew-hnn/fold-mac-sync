# Call audio: routing it to the Mac, and silencing the Fold

How FoldSync carries a cellular call to the Mac, why the Fold's earpiece is hard to
silence, and every route we looked at for making the Mac a *real* Bluetooth headset so
Android does the switching natively. Written Dec 10, 2026 (Fold 6, SM-F956N, Android 17 /
One UI 9; Mac on macOS 27.3, Apple Silicon, BCM4387).

## What works today (shipping)

- **Capture on the Fold, stream over Wi-Fi.** The Shizuku UserService (shell uid 2000)
  records `VOICE_DOWNLINK` (with a `VOICE_UPLINK` monitor, falling back to `VOICE_CALL`)
  and sends 16 kHz PCM to the Mac over a TCP socket it dials out to. See
  `protocol.md` → "Call audio (v5)". Mac plays it through AVAudioEngine to its current
  output, **including any Bluetooth headset the Mac is using** — so the Mac-headset case is
  already covered on the Mac side.
- **Silencing the Fold's earpiece: `l_all_sound_mute_enable`.** While a stream runs, the
  UserService sets Samsung's audio-HAL parameter `l_all_sound_mute_enable=true`
  (`SoundMuteGuard`) and `=false` when the session ends / the app or service dies / at
  startup if a marker file shows it was left on. Live-tested: the earpiece goes silent and
  the `VOICE_DOWNLINK` capture to the Mac keeps the caller's voice at normal levels.
  - The unmute **must run as the shell uid** — wrap it in `Binder.clearCallingIdentity()`.
    A call arriving over Binder from the app process carries the app's uid, and the HAL
    refuses it (`Permission Denied cuid=<app uid> param=l_all_sound_mute_enable=false`).
  - It mutes **all** phone output (notifications, media, and a second call's ringtone),
    so the restore paths above are load-bearing; the marker file is cleared only after the
    value reads back `false`.

### Things that did NOT silence the Fold's earpiece

The modem/DSP call-downlink path ignores the Android audio framework on this phone:

- `AudioManager`/`IAudioService` `setStreamVolume` on `STREAM_VOICE_CALL` (min index is 1,
  not 0) and `adjustStreamVolume(ADJUST_MUTE)` — **accepted** by AudioService
  (`muting by muteAliasStreams`, index reads back 0) but the earpiece still plays.
- `setDeviceVolume` → `IllegalStateException: unsupported`.
- Samsung `semSetFineVolume` / `semSetStreamVolume` — present but not effective on the
  call path.
- `l_voice_rx_control_mode=1` (Samsung's Text Call / Live Translate caller-voice mute) and
  `l_screen_call=on` (Text Call mode) — reached the driver but did not silence the earpiece.
- The official **call-audio interception** API
  (`getCallDownlinkExtractionAudioRecord` / `getCallUplinkInjectionAudioTrack`,
  Android 14+) throws `UnsupportedOperationException`: the Samsung HAL does not declare
  call-audio-interception support, so the API fails before any permission check. Shell uid
  already holds `CALL_AUDIO_INTERCEPTION`, so permissions are not the blocker.

## The goal behind "make the Mac a real headset"

If Android saw the Mac as a genuine Bluetooth **HFP Hands-Free** headset, call audio would
move off the earpiece by the OS, mid-call switching would use the native in-call audio
picker, and no mute trick or Wi-Fi stream would be needed. Everything below is about
getting there.

### Not available: official / supported APIs

- **macOS `IOBluetoothHandsFreeDevice`** establishes the HFP service-level connection (the
  Mac sees the call, can answer/hang up), but the **audio** half is dead on Apple Silicon:
  when the Fold opens SCO, the controller rejects it (`HOST_REJ_RESOURCES`) and
  `transferAudioToComputer` returns `kIOReturnUnsupported`. Private IOBluetooth methods for
  accepting SCO / sending raw HCI are **empty stubs** that return success and do nothing on
  this macOS. Confirmed by disassembly and a probe app (`fold-mac-sync-diag/hfp-probe`).
  Several public projects hit the same wall (PhoneBridge, phonebt, kaaka, geekbridge-phone).
- **Samsung "Call & text on other devices"** (MDEC/MDX) hands the whole call — audio
  included — to another device, but only to Galaxy tablets / Galaxy Book, never a Mac.
  "Link to Windows" is Windows-only; Apple's Continuity calling is iPhone-only.
- **Android `CallStreamingService` / `SYSTEM_CALL_STREAMING` role.** The role exists on the
  Fold and shell could force-grant it (role-qualification bypass), but Android only lets an
  app stream calls **it owns** via the transactional `CallControl` API (VoIP). SIM calls
  belong to the carrier telephony `ConnectionService`; Samsung's dialer exposes no
  streaming endpoint. So the "stream to another device" picker option never appears for
  cellular calls. Dead end for our use.
- **No kext route on Apple Silicon.** The built-in controller sits behind Apple's PCIe/IPC
  drivers; there is no third-party kext or DriverKit Bluetooth family, and a kext would
  itself need reduced security in Recovery.

### Works, SIP on: BTstack on the controller via Skywalk (HFPilot / shengqiao)

[HFPilot](https://github.com/maratsarbasov/HFPilot) and
[shengqiao](https://github.com/L1nktus/shengqiao) run the open-source **BTstack** (which
implements the HF role and does the mSBC/CVSD codec itself) directly on the Mac's built-in
controller through Apple's private **Skywalk** interface — the same hci/acl/sco channels
bluetoothd uses. No SIP change, no kext, no sudo.

- Builds cleanly on this Mac (BCM4387); the three channels it needs are present.
  HFPilot's Bluetooth helper is in `fold-mac-sync-diag/HFPilot`; review notes in
  `fold-mac-sync-diag/hfpilot-review.md`.
- **Trade-off:** only one stack can hold the controller, so **macOS Bluetooth is off while
  it runs** (keyboard, mouse, AirPods, AirDrop, Continuity). Mitigation: take the
  controller only for the duration of a call and hand it back after.
- **Pairing conflict:** BTstack keeps its own link keys but uses the Mac's own BT address,
  so the Fold would overwrite its existing Mac pairing on each switch. Fixable by importing
  macOS's stored link key for the Fold into BTstack (needs a one-time admin read of the
  protected Bluetooth key store; keys are often byte-reversed) and matching Apple's name /
  class of device.
- BTstack is free for **personal, non-commercial** use only — fine personally, not for a
  shipped product.

**Cleanest hardware variant:** a ~$10 USB Bluetooth dongle (CSR8510 or RTL8761B) running
BTstack. It has its own BT address, so macOS Bluetooth stays fully on and there is no
pairing conflict. The Fold pairs with the dongle as a separate "headset".

### Deferred: patching Apple's bluetoothd (SIP off)

The only route where macOS Bluetooth stays fully shared during calls. bluetoothd declines
the Fold's SCO because none of its own components has registered to handle audio for that
device, and call audio does pass through software (bluetoothd → `BTAudioHALPlugin` in
coreaudiod), so in principle a modified bluetoothd could accept and route it. Estimated
2–4 weeks, high risk, and likely to break on every macOS update; requires disabling SIP.
We are **not pursuing** this route. Partial read-only findings (from strings, not a full
teardown) are in `fold-mac-sync-diag/bluetoothd-hf-feasibility.md`.

## Recommendation

Keep the shipping Wi-Fi stream + all-sound mute. For native mid-call switching, a USB
dongle + BTstack is the best cost/robustness trade (macOS Bluetooth untouched, SIP on);
HFPilot-style call-only takeover is the no-hardware alternative.
