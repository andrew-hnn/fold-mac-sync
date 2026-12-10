# Live activities (v6): mirror Fold Live Updates / Now Bar to the Mac — design & handoff

Mirror the Fold's ongoing "Live Update" / Samsung Now Bar cards (timer, stopwatch, navigation,
ride, delivery, recording, calls) to the Mac as **macOS Live Activities** (ActivityKit, menu bar).
Status Dec 10, 2026: **feasible, partially built on branch `live-activities`.** Started in the
call-audio thread by mistake; moved to its own thread.

## Feasibility (confirmed)

- **Mac:** macOS 27.3 (the user's version) adds **native ActivityKit for third-party Mac apps**,
  shown in the menu bar, no iPhone Mirroring. A Mac app drives it with `Activity.request/update/end`.
- **Fold:** FoldSync's notification listener already receives the relevant fields. Android 17 /
  One UI 9.
- **Not mirrorable:** Samsung **"Now Brief"** is not a notification — it runs inside Samsung's own
  SystemUI/AOD surfaces (`brief_now_bar_need_to_unlock` setting, no `spage` notification). Only the
  Now Bar **cards** (which are ongoing notifications) can be mirrored.

## What a live notification looks like on the Fold

Two formats; handle both:

- **Android 16+ standard:** system sets `Notification.FLAG_PROMOTED_ONGOING`; template usually
  `android.app.Notification$ProgressStyle`; carries `android.progress`, `android.progressMax`,
  `android.progressIndeterminate`, `android.shortCriticalText`, and chronometer extras.
- **Samsung Now Bar:** `android.ongoingActivityNoti.*` extras on an ongoing notification. **Samsung
  Clock uses only this — no PROMOTED_ONGOING flag, no template, no progress fields.**

### Captured records (Samsung Clock, SM-F956N, One UI 9)

**Stopwatch** (`com.sec.android.app.clockpackage`, channel `notification_channel_stopwatch`,
flags `ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE`, `when`=start time, counts up):
- `android.title`="Stopwatch", `android.text`="00:00:00" (static — Now Bar computes time from `when`)
- `android.ongoingActivityNoti.primaryInfo`="Stopwatch", `.nowbarPrimaryInfo`="Stopwatch"
- `android.ongoingActivityNoti.secondaryInfo`="No laps completed"
- `.chipBgColor`=-6713714, `bg_startColor`=-10328871, `bg_endColor`=-8026114
- `.chronometerRemoteViewTag`="stopwatch_ongoing_activity_chronometer", `.nowbarChronometerPosition`=1
- actions: [0] "Lap", [1] "Stop" (broadcast PendingIntents)

**Countdown timer** posts TWO notifications on channel `notification_channel_timer`:
- **Group header** (flags include `GROUP_SUMMARY`): title "Timer", everything else empty — **skip it.**
- **The live timer** (id 0, flags `ONGOING_EVENT` only):
  - `when`=timer start (NOT the end), `android.title`="Timer"
  - `.nowbarPrimaryInfo`="Timer", `.secondaryInfo`="15 m / 14:36" (total / finish, display text only)
  - `.chipBgColor`=-6713714, `.chronometerRemoteViewTag`="timer_ongoing_activity_chronometer"
  - actions: [0] "Cancel", [1] "Pause"
  - **Missing:** text, template, chronometerCountDown, showChronometer, progress/progressMax.

**Key gap — countdown end time / progress is not supplied cleanly for Samsung Clock:**
1. Best: read the finish time out of the `chronometerRemoteView` layout (the Chronometer's base +
   countDown flag) via reflection — fragile across One UI updates.
2. Fallback: parse `secondaryInfo` ("15 m / 14:36") → total length + finish time (minute precision);
   progress = (now − `when`) / total. e.g. start 14:21:21 + 15 min = 14:36:21.
3. Pause state (action → "Resume", clock frozen) not yet captured.

Standard ProgressStyle apps (delivery, downloads, third-party) are expected to supply
`android.progress`/`progressMax`/`shortCriticalText` directly — easier than Samsung Clock.

## Protocol (drafted) — `live` message, Fold → Mac

Message type `T_LIVE = "live"` (protocol v6). Body:
- `key`, `pkg`, `app`
- `title` (Samsung `nowbarPrimaryInfo`/`primaryInfo`, else `EXTRA_TITLE`)
- `status` (Samsung `secondaryInfo`, else `shortCriticalText`, else `EXTRA_TEXT`)
- `progress` (0..1 double, omitted if none), `indeterminate` (bool)
- `clock` ("up"|"down") + `clockAt` (epoch ms reference; Mac renders the ticking itself)
- `color` ("#RRGGBB" from chipBgColor)
- `actions` (array of up to 3 titles; index = action id for a future `live_action` Mac→Fold)
- `postedAt`
- End: `{ "key": ..., "ended": true }` (sent on notification removal).

## Built so far on branch `live-activities` (WIP, not merged)

- `protocol/Message.kt`: added `T_LIVE = "live"`.
- `notif/LiveLogic.kt` (new, pure/JVM-testable): `LiveDetect.isLive(...)` (handles promoted flag,
  Samsung Now Bar extras, ProgressStyle; excludes CallStyle since calls use v3), `LiveContent`,
  `LiveMessages` (fraction/clock/rgb/body/live/ended), `LiveThrottle` (drops unchanged re-posts).
- `notif/NotifListener.kt`: added `mirroredLive` + `liveThrottle`; removal path sends `live` end.
  **TODO:** `handlePosted` does not yet detect/extract/send live cards (currently ongoing
  notifications are still dropped as `Result.ONGOING`). Need to: resolve `FLAG_PROMOTED_ONGOING`
  via reflection, read the Samsung/standard extras into `LiveContent`, and send `LiveMessages.live`
  before the ONGOING filter.

## Remaining work

1. Android: finish `handlePosted` extraction (above); decode the countdown end time (steps 1–2);
   JVM tests for `LiveLogic`. Optional: `live_action` to trigger the Now Bar actions on the Fold.
2. **Mac (the hard part):** ActivityKit needs a **WidgetKit extension (.appex)** bundled in the app
   with an `ActivityConfiguration`, plus `NSSupportsLiveActivities=true`. The current SwiftPM +
   `bundle.sh` ad-hoc build does **not** produce an appex, and Live Activities may require real
   code signing (not ad-hoc). Decide: extend the build (xcodebuild/Xcode project) for a true Live
   Activity, or ship a **menu-bar fallback** (NSStatusItem live card) that always works under ad-hoc
   signing. Recommend building the fallback first for an end-to-end path, then attempt ActivityKit.
3. Mac: define a generic `FoldSyncLiveActivity` content state (title, status, progress, clock
   start/end, color, actions) and drive request/update/end from the `live` messages; dedupe by `key`.
