# Recap: conversation summaries from the Galaxy Watch

An Android take on Apple's Siri Recap (Audio Intelligence, watchOS 27.3): the watch listens during a
conversation, and you get a short summary with no speaker names. Apple sends encrypted audio to the iPhone
and writes the summary in Private Cloud Compute. Here the audio stays on the Fold: there is no transcript.
Gemma 4 E4B listens to the audio itself and writes the recap, and nothing leaves the phone.

## Pipeline

```
Galaxy Watch8 (Wear OS 7)          Galaxy Z Fold (Recap app)                             Agent app (same phone)
RecordService (mic FGS)  --chunks->  RecapListenerService -> pending recap + audio
60 s Ogg/Opus, 16 kHz,     Data       (filesDir/recap-audio)
16 kbit/s (~120 KB/min)    Layer      SummaryJob: charging + idle + battery not low
deleted after send         channel      -> ProcessingService -> Clips (30 s WAV) --AIDL-->  ModelService (Gemma 4 E4B)
                                      RecapStore (filesDir/recaps/*.json)  <------ summary text
```

- **Where the code lives:** in this repo, as its own app pair, separate from FoldSync (Dec 17, user's
  preference). `android/wear` is the watch app and `android/recap` the phone app "Recap" (recordings,
  summaries, settings). The Wearable Data Layer only pairs apps with the **same applicationId
  and signing key**, so both are `io.github.andrewhnn.recap`, signed with the shared debug key.
- **Paths:** `/recap/audio/<session>/<index>` is one channel per chunk. `/recap/end/<session>` is a message
  whose payload is the chunk count. The phone declares the `foldsync_recap` capability in `res/values/wear.xml`.
- **Retention:** watch audio is deleted as soon as it is sent. On the phone the recording (Ogg/Opus
  chunks) and summary stay in the Recap app's private storage, playable in the app, until you
  delete the recap there.

## Wear OS 7 constraints

Wear OS 7 is Android 17 (API 37). See the
[Wear OS 7 behaviour changes](https://developer.android.com/training/wearables/versions/7/changes).

1. **The mic can't start from the background.** Since Android 14, a `microphone` foreground service gets
   mic access only if it starts while the app is visible or from an explicit user action, such as a
   notification tap or a tile. Wear OS 7's *background audio hardening* tightens this for playback and focus
   too. So recording starts from the watch app's button. A scheduled recap ("weekdays at 10:00",
   "at the office") has to post a notification with a **Start** action at that time, not record by itself.
2. **The FGS can't be `shortService`.** It's a `microphone` service with an ongoing notification and a Stop action.
3. **Battery:** the FGS keeps the mic and CPU awake, and each chunk briefly wakes Bluetooth. Plan on
   sessions (a meeting, a dinner) rather than all day. Opus at 16 kbit/s keeps radio time small.
4. **Local network permission** (`ACCESS_LOCAL_NETWORK`, target 37) doesn't apply: the Data Layer goes
   through Play services. Both modules stay at `targetSdk 35` like the rest of FoldSync.

## Scheduled recaps (tested Dec 17 on the Watch8, Android 17)

What the watch allowed, tested over adb:

- With the battery allowlist only, the service **starts**, but `startForeground` throws "Foreground service
  started from background can not have … microphone access". `appops set RECORD_AUDIO allow` changes nothing,
  because the uid mode stays pinned to `foreground`.
- A **shell** start works: `am start-foreground-service -n …/.wear.RecordService` from adb gets
  `allowWiu` with code `SYSTEM_UID`, recording is "not silenced", and chunks run ~180 KB/min with the watch
  on its home screen. `RecordService` is exported only to `DUMP` holders, which apps can't hold.

So a schedule window (set on the Fold's Recaps screen, synced as the `/recap/schedule` data item, e.g.
`Mon-Fri 09:00-10:00; Sat 20:00-21:30`) fires an exact alarm. At the start, `ShizukuStarter` runs
that `am` command as shell through **Shizuku on the watch**. At the end, the app stops its own service. The
mic is open only inside a window or a manual session, and inside a window it is mostly off: every 3 minutes
(setting) it listens for 10 s, and only if that sounds like speech (MediaRecorder peak above a threshold in
≥15% of 100 ms polls) does it keep recording, in 60 s chunks, until a minute without speech. With nobody
talking that's ~6% mic time. The CPU sleeps between checks; an exact allow-while-idle alarm wakes it (Doze can
stretch the gap to ~9 min). Manual sessions record continuously. Without Shizuku, the alarm posts a "Start recap"
notification instead, and tapping it is a user start, which also gets the mic.

Shizuku setup on the watch: install it, then start it over adb with
`adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh`, and allow
Recap in its prompt. It has to be started again after each watch reboot. **Turn wireless debugging off
afterwards:** left on, it keeps Wi-Fi and adbd awake and drained the watch overnight.

## Summaries (audio in, no transcript)

When the watch ends a session, Recap saves a **pending** recap with its audio. The summary is written later:

- **Automatically** by `SummaryJob` (JobScheduler: charging, device idle, battery not low, persisted over reboots).
  It starts `ProcessingService`, which summarises pending recaps oldest first and stops if the phone is unplugged.
- **On demand** with "Summarise now" (the list banner or the recap's page). That ignores the charge state.
- The model is **Gemma 4 E4B in the Agent app**, reached through the bound `ModelService`
  (`io.github.andrewhnn.agent.MODEL`, signature permission `...agent.permission.USE_MODELS`, AIDL in `:model-api`). Recap holds no
  model, so the phone stores it once. Without Agent and its model the recap stays pending with a message saying what to do.
- `Clips` decodes the Ogg chunks to 30 s, 16 kHz mono WAV clips. `Summary` sends up to 6 clips (3 minutes, ~26 audio
  tokens per second) per request. A longer recording is summarised in parts and the parts' notes merged with a text request.
- The prompt asks for a one-line title, 3–6 bullets and to-dos, in the language mostly spoken, and to write only what
  can be heard. In tests E4B was usable on code-switched Vietnamese/English and E2B invented recaps, so E2B isn't used.
- Why deferred: E4B needs about 4.5 GB and closed dozens of background apps on the Fold, so it runs while charging.

## Not in the prototype (next steps)

- Place-based start (geofence events may start the FGS, but the mic still needs the Shizuku shell start), and a Wear tile for one-tap start.
- Live Rewind (the last 15 s): a rolling in-memory ring buffer in the same FGS, sent on demand. It needs
  the FGS running, so it costs the same battery as a recap session.
- Mirroring recaps to the Mac over FoldSync (a new `recap` message) and a 7-day auto-delete with "keep".
- A "reject if it isn't a conversation with the wearer" gate: E4B applied it too strictly to a two-person skit.

## On-device models

- Gemini Nano through ML Kit isn't offered on the Fold6 (AICore says feature 636 not found), and ML Kit speech and the Claude API
  summary were removed with the transcript. Whisper on CPU and NPU was tried and failed on code-switched speech.
- Gemma 4 E4B (`gemma-4-E4B-it.litertlm`, 3.5 GB) through LiteRT-LM in the Agent app. Its default context is 4096 tokens, so Agent
  must raise it; 16k tokens ran the Fold out of memory.

## Background processing

- Summaries run in `ProcessingService` (foreground service, type mediaProcessing), started by `SummaryJob` or "Summarise now".
  Android allows that in the background because Recap asks to be exempt from battery optimisation.
- Test hook: `adb shell am broadcast -n io.github.andrewhnn.recap/.DebugReceiver -a io.github.andrewhnn.recap.PROCESS --es session <id>`
  summarises that saved recording now.
