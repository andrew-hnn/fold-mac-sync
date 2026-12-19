# Agent (android/agent)

Standalone on-device phone agent for the Galaxy Z Fold6 (Android 17). `io.github.andrewhnn.agent`, shared debug key.

## Plan
1. **Probe screen** (moved from Recap): times STT, Nano v4 preview (ML Kit Prompt API, `releaseStage PREVIEW`) and Gemma 4 E2B (LiteRT-LM). Decides the default brain.
2. **Brains**: speech -> text (ML Kit basic speech / SpeechRecognizer) -> Nano when the app is in the foreground (AICore only serves it then); Gemma via LiteRT-LM for background/offline. Offline = simple commands only.
3. **Hands**: Shizuku shell: `cmd app_function execute-app-function`, `uiautomator dump`, `input`, `screencap`. Screenshots + vision for apps whose UI dump is empty (e.g. Zalo). Optionally the default assistant role.
4. **Hand-off**: harder tasks go to CLIs in Termux (`gemini`/Antigravity, `claude -p`, `codex`) via RUN_COMMAND; history is kept in the app. Screen contents leave the device on hand-off, so say so.
5. **Safety**: confirm before anything that sends or pays; progress notification with Stop; on-screen text is untrusted data, never instructions.

## Known risks
Shizuku needs a restart after reboot; Termux can be killed (needs Unrestricted battery); UI dumps take ~3 s/step; Gemma ~2.5 GB RAM.
