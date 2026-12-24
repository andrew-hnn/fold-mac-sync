# Agent: working out of sight

Agent does a task where the user doesn't have to watch it, and gives back only the result.
Built, but not yet run on the phone. The hidden screen is the least certain part, so everything must still work on the real one.

## Features
1. **Routes.** For each task: an app function when an allowed one fits, else the app on a hidden screen, else the real screen.
2. **Limits.** Every app function is in one of four levels, in code. A function that isn't listed is blocked.
   Models only see functions they may use.

   | Level | What Agent does | Examples |
   | --- | --- | --- |
   | Read | runs it | find alarms, now playing |
   | Undoable | runs it and says what it did | create an alarm, timer or note; pause music |
   | Confirm | the user confirms the exact arguments first | calls, sharing, changing data or settings |
   | Blocked | never runs it, and can open the app instead | anything that deletes or clears |

   Results from contacts, calls, notes, messages, files and places stay on the phone unless the user agrees to send them to Gemini.
   On screens, `Guard` stays the limit, on the hidden screen too.
3. **All options.** Agent reads the whole list, opens what hides more choices, and gives the model one clean list.
4. **Live notification.** The steps the model works by, one segment of the progress bar each, then the options, with Stop.
   For a ride or an order they are the numbered rules in `Plan`. For other goals they are the steps the model wrote. When the task ends: the result, and Open when the app is part of it.
5. **Handoff.** Giving the result back. The app moves from the hidden screen to the real one. When it loses its place, Agent repeats
   the saved steps there. It checks the price again and says so when it changed. The last tap stays the user's.
6. **Watching.** The user says what matters ("tell me when a Saver bike drops under 45k"). Agent looks every 5 seconds, or as soon as the
   screen changes. Code compares the text with the last reading. Only a change that could matter goes to a model, as old and new text
   with one question. If it is what the user asked for, a notification opens the app.
   A watch only looks. It ends after a set time, at a login or security check, or when the phone is hot or low on battery.

## How it fits together
- `TaskService` runs a task: `byFunction`, else `inApp` on a hidden display, else `inApp` on the real one. `Work` holds what
  the notification (`LiveNotice`) and Agent's own screen show.
- `Functions` is the only way to another app's function, and holds the levels. `FunctionRoute` lets Gemma on the NPU choose one and fill
  it in. Gemini never sees the results. A function that needs a yes shows its exact arguments in Agent.
- `PhoneUserService` makes the hidden display and works on it. `Hands` hides from the models which display they work on.
- `giveBack` waits for Open, moves the app, and repeats the steps with `Replay` when the app started again.
- A goal like "tell me when ..." first runs as a task, which opens the right page. `WatchService` then keeps that display.
- A task and a watch share one shell service (`Phone.use`), because its end also ends the hidden displays.

## The hidden screen
Checked in scrcpy's source, not yet on the phone:
- A plain `VirtualDisplay` the way scrcpy makes one (hidden `DisplayManager(Context)` constructor, a context that reports `com.android.shell`).
  Android 17's computer control is for preloaded assistants and reads screenshots, so it isn't used.

Expected, to be tested:
- Flags: PUBLIC (accessibility skips private displays), OWN_CONTENT_ONLY, TRUSTED, OWN_FOCUS, SUPPORTS_TOUCH,
  TOUCH_FEEDBACK_DISABLED, DESTROY_CONTENT_ON_REMOVAL. Not ALWAYS_UNLOCKED: with the phone locked or the screen off,
  watching pauses. Not OWN_DISPLAY_GROUP: such a display gets its own sleep timeout and may lock the phone when it ends.
- An `ImageReader` that throws its pictures away keeps the app drawing.
- The same size and density as the real screen, so that the app doesn't restart when it moves. Folding the phone still restarts it.
- Moving: `startActivityFromRecents` with display 0, then `am display move-stack`, then a new launch.
- Reading: `getWindowsOnAllDisplays` with FLAG_RETRIEVE_INTERACTIVE_WINDOWS, every window in order, because popups are windows too.
- `input -d <display>`, and the keyboard policy HIDE, so that no keyboard appears on the real screen.
- An app the user has in front is never taken away. When the user opens the app during a task, that is a takeover, not a failure.
