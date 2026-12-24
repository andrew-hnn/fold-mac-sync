# Agent: working out of sight

The feature set for the next build. Agent does a task where the user doesn't have to watch it, and gives back only the result.
Nothing here has run on the phone yet. The hidden screen is the least certain part, so everything must still work on the real one.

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
4. **Live notification.** The steps, then the options, with Stop. When the task ends: the result, and Open when the app is part of it.
5. **Handoff.** Giving the result back. The app moves from the hidden screen to the real one. When it loses its place, Agent repeats
   the saved steps there. It checks the price again and says so when it changed. The last tap stays the user's.
6. **Watching.** The user says what matters ("tell me when a Saver bike drops under 45k"). Agent looks every 5 seconds, or as soon as the
   screen changes. Code compares the text with the last reading. Only a change that could matter goes to a model, as old and new text
   with one question. If it is what the user asked for, a notification opens the app.
   A watch only looks. It ends after a set time, at a login or security check, or when the phone is hot or low on battery.

## Who owns what
| Part | Files (in `task/` unless said) |
| --- | --- |
| Shared types | `Work.kt`, `Hands.kt`, `IPhoneService.aidl`: change them only in the build thread |
| Hidden screen | `PhoneUserService.kt`, `HiddenScreen.kt` |
| App functions and limits | `Functions.kt` (list, levels, confirmation), `ShellFunctions.kt` (runs in the shell process) |
| Notification and handoff | `LiveNotice.kt`, `Replay.kt` |
| Watching | `watch/Watch.kt` (rules, comparison), `watch/WatchService.kt` |
| Bringing it together | build thread: `TaskService.kt`, `Walk.kt`, `Plan.kt`, `PhoneTools.kt`, `MainActivity.kt`, the manifest |

## The hidden screen
Checked in scrcpy's source, not yet on the phone:
- A plain `VirtualDisplay` the way scrcpy makes one (hidden `DisplayManager(Context)` constructor, a context that reports `com.android.shell`).
  Android 17's computer control is for preloaded assistants and reads screenshots, so it isn't used.

Expected, to be tested:
- Flags: PUBLIC (accessibility skips private displays), OWN_CONTENT_ONLY, TRUSTED, OWN_DISPLAY_GROUP, OWN_FOCUS, SUPPORTS_TOUCH,
  TOUCH_FEEDBACK_DISABLED, DESTROY_CONTENT_ON_REMOVAL. Not ALWAYS_UNLOCKED: with the phone locked, Agent pauses.
- An `ImageReader` that throws its pictures away keeps the app drawing.
- The same size and density as the real screen, so that the app doesn't restart when it moves. Folding the phone still restarts it.
- Moving: `startActivityFromRecents` with display 0, then `am display move-stack`, then a new launch.
- Reading: `getWindowsOnAllDisplays` with FLAG_RETRIEVE_INTERACTIVE_WINDOWS, every window in order, because popups are windows too.
- `input -d <display>`, and the keyboard policy HIDE, so that no keyboard appears on the real screen.
- An app the user has in front is never taken away. When the user opens the app during a task, that is a takeover, not a failure.
