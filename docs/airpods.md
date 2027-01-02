# AirPods Max on the phone

Bridge controls AirPods Max that are connected to the phone itself. It needs neither root nor the Mac.
Code: `android/app/src/main/kotlin/io/github/andrewhnn/foldsync/pods/`.

| Part | What it does |
|---|---|
| `Aap.kt` | The AirPods' control protocol: which bytes mean what. |
| `PodsLink.kt` | Opens and keeps the control channel (L2CAP, PSM 0x1001). |
| `EarPause.kt` | Decides when to pause and when to play again. |
| `SoundPlan.kt` | Decides when to move the phone's sound to the phone itself and back. |
| `PodsService.kt` | Runs while AirPods Max are connected. Its notification has the noise control buttons; it is hidden unless switched on under Config. |
| `SettingsPageService.kt`, `PagePlan.kt` | The controls on the AirPods' page in Android's Bluetooth settings. |
| `BatteryPlan.kt` | Decides which battery value to write or remove next. |
| `PodsBattery.kt`, `PodsUserService.kt` | Write the battery into the phone's Bluetooth record, as shell. |

## What works where

- **Control channel:** Android 17 opens it. On most Android 16 phones it stays closed. Android has no public API for
  it, so Bridge calls the hidden `createL2capSocket` through HiddenApiBypass.
- **Only one app can hold the channel.** LibrePods or CAPod on the same phone would take it.
- **Battery in Pixel's battery widget:** needs Shizuku, because `setMetadata` needs BLUETOOTH_PRIVILEGED. Bridge
  writes one main battery (keys 18 and 19), so the widget shows one entry. The Device details page in Settings shows
  a battery only with the keys for earbuds, and then as left and right.
- **AirPods Pro and others:** Bridge reads the model number once, remembers it and leaves them alone for now.
- **Letting go:** an open control channel keeps the Bluetooth link up after the audio ends, so "Disconnect" in Settings
  would not disconnect. Bridge closes the channel when the audio connection ends.
- **Old battery values:** the phone keeps a value until someone removes it. Bridge remembers which AirPods still have
  one, and removes it after a disconnect, also when its process died in between.

## The watch's battery

"Watch battery in Google's battery widget" on the Watch tab (off at first, needs Shizuku) writes the same two keys for
the Galaxy Watch. The widget already lists a connected watch and hides it while it has no level. The phone has no
source for the level, so Bridge on the watch sends it.

- **Watch** (`BatterySend.kt`): one Data Layer item with level, charging and time, not urgent, so Play services may
  hold it for up to 30 minutes. Sent on a change, which includes plugging in and out, while the unlock service runs and
  is awake, and by a job every 30 minutes (a dozing watch can run it later). The job starts once the watch app has been
  opened, updated or restarted. Android doesn't start an app for the power-connected broadcasts, so without the
  service plugging in shows at the next job.
- **Phone** (`watch/WatchBattery.kt`): writes it to the one connected Bluetooth device of class wrist watch. While the
  Data Layer lists a watch as nearby, the value has to come from that one, and with more than one watch it has to.
- **Removed** when the watch disconnects, when the value is 2 hours old, and when the switch is turned off. A removal
  needs Shizuku; without it Bridge tries again every 15 minutes.
- The AirPods and the watch each have their own `BatteryPlan`, so neither one's removals or failed writes touch the
  other.

## Sound while they are off the head

AirPods Max stay connected off the head, and Android keeps sending the sound there. One second after they come off,
Bridge calls the hidden `BluetoothAdapter.removeActiveDevice` as shell, for the media. Putting them on calls
`setActiveDevice`. Calls and the microphone stay on them: taking the calls away too makes Android send both back within
a second (Pixel 9 Pro Fold, Android 17). The audio connection and the control channel stay open, so ear detection goes on.

## The page in Bluetooth settings

- The Bluetooth record of a device (metadata key 25) names the app that lays out its page in Settings. Settings on the
  Pixel binds to an ordinary app there. Writing the record needs Shizuku.
- The calls follow AOSP's SettingsLib, package `com.android.settingslib.bluetooth.devicesettings`. Android has no public
  API for them, so an Android update can change them.
- The app lists every row of the page. A row of Android's own that is not listed disappears.
- Google Play services writes its own entry back when the AirPods connect. Bridge saves that entry, puts its own in
  again, and returns Google's when the owner switches the feature off. After an uninstall, the next connection does it.

## Measured on a Pixel 9 Pro Fold with AirPods Max (A2096), 2 January 2027

- The channel opened in 0.2 to 0.5 seconds.
- The AirPods confirmed noise cancellation and transparency within about 0.3 seconds, once after 1.3 seconds.
- Off the head they never confirmed Off, and they report Off after every new connection whatever was set before.
- They send a battery value only if the subscription mask is `FF FF FF FF`.

The protocol layout comes from the LibrePods documentation. No code was taken from LibrePods, CAPod or GreenPods.
