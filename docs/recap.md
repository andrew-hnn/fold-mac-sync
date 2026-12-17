# Recap: conversation summaries from the Galaxy Watch

An Android take on Apple's Siri Recap (Audio Intelligence, watchOS 27.3): the watch listens during a
conversation, and you get a short summary with no speaker names. Apple sends encrypted audio to the iPhone
to transcribe and writes the summary in Private Cloud Compute. Here the Fold transcribes on the phone and
only the text goes to Claude.

## Pipeline

```
Galaxy Watch8 (Wear OS 7)          Galaxy Z Fold (FoldSync app)                  Claude API
RecordService (mic FGS)  --chunks->  RecapListenerService  -> OpusDecoder
60 s Ogg/Opus, 16 kHz,     Data       (filesDir/recap-audio)    -> Transcriber          --text-->  claude-opus-5-5
16 kbit/s (~120 KB/min)    Layer      deletes audio after        (on-device SpeechRecognizer,     (effort low,
deleted after send         channel    transcription              EXTRA_AUDIO_SOURCE)              server fallback)
                                      Recap app       <-  RecapStore (filesDir/recaps/*.json)  <-  summary
```

- **Where the code lives:** in this repo, as its own app pair, separate from FoldSync (Dec 17, user's
  preference). `android/wear` is the watch app and `android/recap` the phone app "Recap" (recordings,
  transcripts, summaries, settings). The Wearable Data Layer only pairs apps with the **same applicationId
  and signing key**, so both are `io.github.andrewhnn.recap`, signed with the shared debug key.
- **Paths:** `/recap/audio/<session>/<index>` is one channel per chunk. `/recap/end/<session>` is a message
  whose payload is the chunk count. The phone declares the `foldsync_recap` capability in `res/values/wear.xml`.
- **Retention:** watch audio is deleted as soon as it is sent. On the phone the recording (Ogg/Opus
  chunks), transcript and summary stay in the Recap app's private storage, playable in the app, until you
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

## Transcription on the Fold

The prototype uses Android's on-device `SpeechRecognizer` (`createOnDeviceSpeechRecognizer`) and feeds it
the decoded audio through `EXTRA_AUDIO_SOURCE` as one segmented session. Nothing is bundled, but:

- FoldSync needs `RECORD_AUDIO` granted, because the recogniser checks the caller. The Recaps screen asks
  for it, or run `adb shell pm grant io.github.andrewhnn.foldsync android.permission.RECORD_AUDIO`.
- The language pack must be downloaded on the phone. The language comes from the Recaps screen and
  defaults to the phone's locale. Set `vi-VN` for Vietnamese conversations.
- If the Fold's recogniser rejects file input or does poorly in noise, swap in whisper.cpp (JNI, `small`
  or `base` model, ~150–500 MB) behind the same `Transcriber.transcribe(chunks, language)` signature.

## Summary

`Summariser` sends the transcript only, with a system prompt asking for a title, 3–6 bullet points, and
to-dos with no speaker attribution, in the transcript's language. The model is `claude-opus-5-5` at effort
`low`, with server-side refusal fallback. The API key is typed into the Recaps screen and stored in app-private prefs.

## Not in the prototype (next steps)

- Place-based start (geofence events may start the FGS, but the mic still needs the Shizuku shell start), and a Wear tile for one-tap start.
- Live Rewind (the last 15 s): a rolling in-memory ring buffer in the same FGS, sent on demand. It needs
  the FGS running, so it costs the same battery as a recap session.
- Mirroring recaps to the Mac over FoldSync (a new `recap` message) and a 7-day auto-delete with "keep".
- Resuming a recap the Fold didn't finish if the FoldSync process was killed mid-transcription.

## On-device models (Dec 17)

- Gemini Nano through ML Kit isn't offered on the Fold6 (AICore says feature 636 not found). ML Kit speech basic mode works.
- Gemma 4 E2B (`gemma-4-E2B-it.litertlm`, 2.58 GB, Apache-2.0, from litert-community on Hugging Face) runs through LiteRT-LM on the CPU.
  It listens to the audio itself (30 s WAV segments decoded from the watch's Ogg chunks), writes the transcript, then the recap.
  It is downloaded from the Recaps screen with the system download manager. Order: Gemma if downloaded, else ML Kit speech
  (or the platform recogniser) plus Nano or Claude.

## Background processing (Dec 17)

- The watch usually ends a session while the Fold is in a pocket, so processing runs in `ProcessingService`
  (foreground service, type mediaProcessing). Android only lets the Data Layer listener start it in the background
  because Recap asks to be exempt from battery optimisation.
- AICore refuses Gemini Nano inference for apps that aren't in the foreground (`BACKGROUND_USE_BLOCKED`, error 30).
  So the summary order is Nano, then Gemma 4 (LiteRT-LM has no such rule), then Claude. Transcripts: Gemma, then ML Kit speech.
- Test hook: `adb shell am broadcast -n io.github.andrewhnn.recap/.DebugReceiver -a io.github.andrewhnn.recap.PROCESS --es session <id>`.
