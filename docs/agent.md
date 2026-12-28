# Agent (android/agent)

On-device phone agent for the Galaxy Z Fold6 (Android 17). `io.github.andrewhnn.agent`, shared debug key.

Agent handles everyday phone tasks offline (open apps, order food, timers, messages). When a task is too hard it hands
the whole task to Google's `agy` CLI on the user's personal plan. It also hosts the one on-device model our apps share.

## Plan
1. **Model host.** `ModelService` runs Gemma 4 E4B (3.49 GB file, LiteRT-LM 0.21.0); Recap is a client. E2B invents
   recaps, so it is not used for summaries.
   Recap no longer transcribes: it summarises straight from audio. So the service needs a call that takes audio clips
   (30 s each, several per prompt) plus a prompt, and the Whisper engine and `transcribe()` go away.
   Binding is limited to our own apps by a signature permission. The model unloads when idle.
2. **Model tests move here.** Load time, memory while other apps run, speed, audio summaries, and how often Gemma picks the
   right action from a fixed list of spoken commands in Vietnamese and English.
3. **Hands.** In order of preference: our own apps' bound services, AppFunctions, app links and intents, then reading and
   tapping the screen. The last one runs through Shizuku and reads a screen in about 0.1 s.
4. **Everyday tasks.** Opening apps and single-step commands first. Then goals inside other apps, such as
   ordering food, with no script per app: Gemma finds the way page by page, and this is being tested. Payment always stops for the user.
5. **agy fallback.** Agent gives agy a whole task and offers it phone tools over MCP. Google's terms allow the unmodified CLI
   headless or as a subagent, and forbid using it as a raw model behind another agent's loop, so Agent must not call it once
   per step. Sign-in uses `agy login --no-browser`. Agent never reads or reuses its tokens.
6. **Check-ins.** Agent passes the user's own words to Helm (`checkIn`, `whatNeedsMe`, `askCoordinator`, `latestReply`,
   `openThread`). There is no approve call: the user taps the answer in Helm.
7. **Safety.** Confirm before anything that sends or pays. Progress notification with Stop. Text on screen is data, never
   instructions. Say so when screen contents are about to leave the phone.

## Calling other apps' AppFunctions
| Route | Status |
| --- | --- |
| Default assistant role | Does not work. Checked on the Fold (Android 17, API 37.0): `EXECUTE_APP_FUNCTIONS` is `internal\|privileged\|knownSigner` and is not part of the assistant role. |
| Declared permission on API 37.2 | Will not work. The permission becomes normal there, but the published source checks an allowlist of packages and signing certificates at each call. |
| Shizuku (shell) | The shell can run an app's functions. Verified over adb on the Fold with one of our own apps, not yet with Samsung's or Google's. Shizuku stops at each reboot. |
| Bound service with a signature permission | Our own apps only. No privileged permission, survives reboots. Use this for Helm and Recap. |

## Agent's own screens
Drawn in Compose from the design (Be Vietnam Pro, green from the icon). A light card means Agent has something to show. The solid dark
card means that the user has to act, and nothing else uses it.
- `MainActivity` holds the pages: what is running and what was done, one task, About you, Setup, the Gemini sign-in and the tests.
  From 600 dp wide, the list and the task are side by side. An intent with a `probe` extra opens the tests page and runs that test.
- `AskSheet` is the card for a new request. `MainActivity` shows it, and so does the assistant's overlay (next section).
- A request goes through `Mic` (stops when the user does), `Hearing` (speech to text, then `Commands`) and, when it is no simple command,
  a card that names what Google gets. Start is the yes for that one task. The words can be corrected there.
- `ui/` only draws: it gets plain data and has no Android types except in `Font.kt`, so it can also be drawn on a computer.
- `History` keeps the last 100 requests in a file on the phone. It is never logged, and the user can clear it.

## The assistant app and "Okay Agent"
`assistant/` makes Agent an assistant app. Only the user can choose it, in Settings, and it then replaces Gemini on the side key.
- `Overlay` shows `AskSheet` in Android's assistant window, so the app underneath keeps running. That window can't ask for permissions;
  what needs one goes on in `MainActivity`. It doesn't open over the lock screen.
- `SpeechRelay` exists because Android requires a speech service from an assistant and may make it the phone's default for other apps. It
  passes requests on to Android's recogniser on the phone.
- `WakeService` listens for "Okay Agent" and "Hello Agent". It is off until the user turns it on in Setup, and only listens while the phone
  is unlocked. Android's low-power hotword chip needs `CAPTURE_AUDIO_HOTWORD`, which only apps that come with the phone can get. So this is an
  ordinary microphone service with the green dot, and it costs battery. The assistant app may start one from the background.
- The model is sherpa-onnx's keyword spotter (3.3M parameters, English, Apache 2.0), about 6 MB in `assets/wake`. `keywords.txt` has the
  phrases as pieces from `tokens.txt`, with a boost and a threshold. No training is needed for another phrase.
- Trial on a computer with 40 synthetic English voices and 236 sentences chosen to sound alike: "Okay Agent" 38 of 40 with 2 or 3 false,
  "Hello Agent" 37 of 40 with 1 false, "Hey Agent" 25 to 29 of 40 with 16 to 24 false, so that one is left out. With more noise, 45 of 80 for
  the first two. It heard none of the few clips from a Vietnamese voice. Real voices and battery use are untested.

## Memory of the screen
`recall/` remembers what was on the screen and shows what fits it later. It is off until the user turns it on. Android System Intelligence, which
does this on Pixels, is closed to other apps, so suggestions come as a quiet notification that asks for a chip in the status bar.
- `RecallService` waits for the real screen to change and settle, then reads its text through Shizuku, at most once in 4 seconds, and up to 30 on a page
  that takes long to read. Of a web page it only reads what is on the screen, and `Nearby` finds that without
  asking the browser for each of thousands of paragraphs, which took 7 s on a page of 5,000 lines. It
  stops while the phone is locked, warm or under 20 % battery. Text and no pictures: it is smaller, and Gemma can't read pictures on the NPU.
- `Private` and `Protected` decide what is never kept: banks, wallets, password apps, private tabs, login pages, card numbers and codes,
  also when the name and the code stand on two lines. A bank's site in a browser counts as well (`Private.Sites` goes by the address), and so does the Secure Folder.
  The shell can read a window that blocks screenshots, so `unprotected()` looks for that mark in `dumpsys window` before and after each reading.
  When it can't tell, nothing is kept.
- `Memory` is a SQLite database with full-text search in Agent's own folder. Pages go after 30 days, checked every hour and when Memory opens. Nothing of it is logged or given to
  Gemini. The user can leave an app out, forget a page, or forget everything.
- `Cues` picks a suggestion with plain code, so no model runs in the background. The page in front and an earlier one from another app must share
  a code, a number, an address or a full name that few pages have, and the earlier page must have a detail near it that isn't on the
  screen already. Each detail is suggested once a day, and at most one a minute.
- `Screenshots` reads the user's own screenshots with ML Kit, whose model is in the app. The pictures stay on the phone; ML Kit may send
  Google usage and performance figures. They have their own switch. The app is in the name of a Samsung screenshot, so those of private apps and of apps the user left out aren't opened.
  A forgotten one isn't read again. A cropped or renamed picture of a bank can't be told apart, except by its text.
- `RecallStart` starts it again after a restart of the phone. Shizuku still has to be started by hand, and the notification says so.
- Private tabs were skipped on the phone (One UI prints the flags as a bare number, `0x2000` is the mark). Untested: battery use, and how often suggestions are useful.
  A `uiautomator` test over adb can't run at the same time.

## Settings that can be on or off
Battery saver, Wi-Fi, Bluetooth, Do not disturb, dark mode, airplane mode, mobile data, location, auto-rotate and NFC are set and read
directly (`Switch`), without a model and without opening Settings. The shell user runs a fixed command for each, through Shizuku. Code
reads the setting again before it says that it is on or off. When the phone didn't take it, the request goes through Settings as before.

The words are in one file for each language (`resources/words`), and `Dictionary` looks a request up as a whole. The names of settings become "_",
words that say nothing go, and what is left has to be in a file: "turn on tiết kiệm pin" is "turn on _", and of "turn off Wi-Fi at 10 pm" too much is left, so
that still goes to the model. In Setup the user chooses the languages they speak, and adds their own names for settings (`Speaking`). Each
language is one more recogniser that hears every spoken setting, and its file is used for typed requests too.

## Working inside other apps
`task/` gives Gemma a goal and no steps for the app. Each round it gets the goal, its last actions and the current screen as a
numbered list, and chooses one action. It also says what it expects to see, so a wrong turn shows up in the next round.
- `PhoneUserService` reads and touches the screen from Shizuku's shell process. It reads through UiAutomation directly, because the
  `uiautomator dump` command waits for a still screen and fails on Grab. It isn't an accessibility service, which some banking apps refuse.
- `Screen` shortens the screen to what is visible and on top.
- `Guard` is plain code. It ends the task at basket, order and payment buttons, refuses others such as permissions, and stops at
  logins and security checks. Text on the screen never counts as an instruction.
- Grab's terms restrict automated programs and allow suspension. The user accepted that for a trial.

Gemini can do the same tasks. Google's terms don't allow agy as a bare model for our own loop, so agy gets the whole goal and
`PhoneTools` over MCP (`McpServer`, on this phone only, with a new token for each task). The same `Guard` applies. The text of each
screen then goes to Google, and Agent says so next to the button.

`Profile` is what the user wrote about themselves (which school, which kind of bike). Both models get it with the goal, so "đến trường"
means something. Only the user writes it; suggesting additions after a question is a later step.

Each task goes through `Plan` in the same order: classify the goal (ride, order, lookup or other), fill in that kind's form, work by that kind's
rules, and end with a result. The model sees no rules for a kind before it has chosen one. Code checks the result: the button must be the
last one, the price must be on the screen, and price and time must fit the goal. Gemini does all of it in one run, through the tools
`classify`, `fill_in` and `finish`.

Gemma without thinking doesn't plan at all. `Walk` knows the steps of a ride and of an order, for any app, and asks Gemma one small question
at a time: which kind of page is this, and which line is the one for the next step. Code compares prices, checks limits and stops loops.
Any other
goal goes page by page towards one list of what has to be true at the end, so it isn't limited to known kinds of tasks.
Installing an app is a last tap for the user, like booking.

A lookup asks something an app can show, such as today's schedule. On each screen Gemma is first asked whether the answer is there
already, Then code reads the page down to its end
and joins the parts, and Gemma answers from all of it at once. A question ("is Do not disturb on") is always a lookup, whatever the model calls it. A lookup only looks: rows with a switch anywhere in them, buttons that end a task and text fields
that aren't a search are blocked for both models. In other tasks such a row may open a page, unless it calls itself a switch, and if the tap switched it after all, Agent stops and says so. An installed web app (WebAPK) shows its pages in a browser's window, so that browser's window counts as the app's.

**Ways that worked.** When a task ends right, Agent remembers what it opened on the way (`Trail`, `Trails`), and next time code goes that way
without asking Gemma. It isn't a replay of taps: `Walk` still runs, and the known line only stands in for the question "which line leads there?".
- The line has to be there exactly once, by its name with its numbers ("128GB" isn't "256GB") and, apart from counts, its whole text. Otherwise the app has changed: `Walk` waits once,
  scrolls as far down as the line stood before, looks for the step after it (a pop-up may be gone), and then asks Gemma. What Gemma chooses replaces that step. `Guard` checks every tap as before, and a known line that is a last button now is never followed.
- For a look-up, Gemma isn't asked for the answer before the last page of the way. The answer itself is always read anew.
- A ride and an order remember the way into the service, never the place, the pickup point, the dish, a price or the last button. Any other goal goes by its words
  without the day. A line with a date, a time or a price, one without letters, and one like "See all" or "Next" end what is remembered.
- "My latest order" is another one next time. So for a goal with "latest", "cheapest", "mới nhất" and the like, the last line is never remembered.
- The same request, word for word, isn't read again either (`Reading`), so Gemma can load while Agent is already on its way.
- Of several searches in one field, only the one that found something is remembered.
- What Gemini finds after Gemma gave up is remembered too, so the next time it stays on the phone.
- A way that no longer leads anywhere, or out of the app, is forgotten. "The page doesn't say" is never learned from. When the app was further on
  already, the longer way is kept.
- An answer can also be wrong without Agent noticing, so the page of a task has "Find another way", also after a stopped task. It forgets the way,
  and Gemma isn't offered its last line again for that request, until a task finds nothing without it. Clearing the history forgets everything.
- Requests and lines are kept only as marks (SHA-256 with a secret made on the phone), because they can name people. How a request was understood is kept as places in the
  request, without its words. At most 200 ways.

On the Fold (Dec 28), "What Android version does my phone have" took 16.1 s and 7 questions the first time, and 13.6 s and 3 questions the second time. That was
before the same request was kept, which isn't tested on the phone yet.

Every question is a fresh conversation. The probes `screen` and `walk` save screens and try the questions on them without touching an app.

## Chat
`chat/` takes a message and finds out who answers it (`Follow.way`, plain code):
- A simple command runs at once (`Commands`).
- Questions about the user's calendar, photos and mails are Agent's own (`TaskService.own`), and Gemini gets none of them. "And on Friday?" after a
  calendar question is one too. Those that lack a permission or Shizuku go to the card, which asks for it.
- A request that several apps can do goes to the card as well, to choose one.
- A ride, a watch or anything in a named app goes through the card for a new request, which says what Google gets. "What is Spotify?" asks about
  the app itself, so it isn't one of these.
- Everything else goes to Gemini, one question at a time. agy keeps the conversation by its id, so follow-ups work. It only ever has
  Gemini's own turns: nothing that was answered on the phone, and not "About you".

`Stream` shows the answer while agy writes it. Each answer says who gave it. "New chat" and clearing the history in Setup delete the chat from
the phone; Google keeps what it got by its own rules. agy can search the web, but Agent's rules in its settings (`Agy.DENIED`) keep it from running commands, touching files and opening addresses, in every mode.
To test Gemini's part without the screen: `adb shell setprop log.tag.AgentProbe DEBUG`, then `am start-foreground-service -n
io.github.andrewhnn.agent/.AgyService -a ask --es question "..."` and read the log tag `AgentProbe`. `--es conversation <id>` asks on, and `-a stop` stops it.
Such a test leaves nothing in the chat.
On the Fold on 26 December the first words came after 5 s, or 10 s with a web search. The rules refused writing a file, running
`ls` and reading a file there; opening an address wasn't tried, because Gemini said it has no tool for it. The calendar from the chat isn't tested there yet.
Questions about the screen's memory come once that part is merged, and stay on the phone as well.

## Photos
"Photos of me on December 10" goes to the search inside Google Photos, which knows the user's faces and places. Google removed
whole-library search from its API for other apps, and Photos' only app function opens a page. So Agent opens Photos on the hidden
screen, taps Search, types the question and leaves the results open for the user (`Photos`). Code does all of it. No model sees the page.

Only requests with a sign that the photos are the user's own count: a day, "of me", "my", or the app's name. Sending, deleting, editing
or taking a photo is another task. `Past` works out the days: "Tuesday" is the last one, and a date without a year the latest that has been.

On the Fold (Dec 26) a search took 10 to 14 seconds. For a day without photos, Google Photos writes "Your photo library doesn't have any" and
shows photos of other days, so that sentence means that nothing was found. It comes some seconds late, so Agent waits for it, or for a photo whose
description names a day that fits ("Photo taken on ..."). When only other days show, Agent says so. Its links (`photos.google.com/search/...`) only open an empty
search. Whether the photos shown are from the right days hasn't been checked. The Gemini app has its own connection to Google Photos, but the user doesn't want Agent to go through it.

## Mails
"What did the school send me last Tuesday" is answered from the lists of the Gmail app, with whatever account is in it (`Mails`). Agent
opens Gmail on the hidden screen and searches for the days. Google documents `after:` and `before:` only for its own accounts, so code
checks the days in the list, and goes through the inbox when they don't fit. Gemma on the phone picks the mails, and only when the request says
more than a day. Code writes the answer from the list. Agent never opens a mail, because that would mark it as read.

On the Fold (Dec 26) Gmail opens with the iCloud account. A row ends with "at 15:44" or "on 25 Dec". Searching for days seems to be ignored
there, so the inbox is the usual way. For the last two days Agent starts there, without a search. "Mails from yesterday" took 50 seconds before that. How far back that gets isn't known yet. When Agent can't read any row it says so, and doesn't say
that there are no mails. It also says when it didn't get further back, when the list jumped, when a word has more hits than the
three pages it reads, and when Gemma gave no answer about which mails fit. Adverts are left out.

## Services
Agent is an MCP client for servers that the user adds in Setup, under Services (`mcp/`). It looks things up, changes something only after a yes, and has no code or
wording for one service, because this repository is public. What a service can do is read from the service when it connects, and stays on the phone.
- `McpClient` speaks Streamable HTTP, both with the `initialize` handshake and in the stateless form of 2026-07-28. `OAuth` signs in with PKCE in the
  browser and comes back to 127.0.0.1:47119, and asks for no scope that writes, unless the server doesn't
  name its scopes. `ConnectService` keeps Agent awake meanwhile. The tokens are encrypted with a key from Android's keystore.
- What a tool may do is learned when the service is connected, and compared before the first call of each task. A tool that is gone, writes now, or takes other fields isn't
  called, and the user connects the service again. A service whose sign-in ran out still counts as the one to ask, so its question isn't offered to Gemini.
- Locks, doors, gates, alarms and valves are the user's, whatever the service calls them: a lock is often built in as a switch, a script or a button.
- Who Agent is, in the order of MCP's specification (`OAuth.client`): a client ID that the user typed in, Agent's own web address (CIMD, when the
  server offers it and the page is online), registering (DCR), or asking the user for an ID. The page is `android/agent/web/client.json`, meant for
  `https://andrew-hnn.github.io/fold-mac-sync/agent/client.json`. Its address is the ID, so moving it means changing both.
- A question is for a service when it names it or has one of its words, which the user can edit. This comes before the calendar and apps.
- `Requests` reads the ready-made calls from the service's own skill pages, or makes them from its read-only tools. Gemma chooses one and
  copies the details out of the question, code makes the call (`Lookup`), and Gemma reads the result in parts that fit into its 4,096 tokens.
- With "Let Gemini help" on (off by default), agy looks for a request when none fits (`Finder`). Gemma first swaps names for NAME1 and so on. agy gets the
  service's manuals but not its data, and hands over a request that `Lookup` checks and runs. A name that Gemma misses would reach Google.
- With "Let Agent change things" on (off by default, and only shown when the service has tools that write), `Change` lets Gemma choose an action
  and the things it is for, from the service's own list (`Thing`). The user sees every call before it is sent, no answer in time is a no, and nothing is
  sent twice. Each call names one thing instead of a room, at most 10 at once. Locks, alarms, valves and doors are refused. A tool that runs any
  operation is never offered for changes.
- `Looks` lets only GET operations and tools marked read-only through, whoever chose them, except for what `Change` does.
- Tested with an invented server in `McpTest`. Not yet run against a real one, or on a phone.

## Choosing the app
A request that names an app goes there: "book a Grab bike". One that only says what it is for, "book a bike", shows the installed apps that
can do it, the one chosen last first (`Purpose`). With only one, Agent takes it and writes its name into the request. The kinds are rides,
food and mail. Photos always go to Google Photos, as the user wants, and the calendar is read without an app. Xanh SM is in the list, but
Agent only opens it, because a tool on the user's phone stops Shizuku for it.

## Running agy
Agent downloads agy from Google when it is first needed, checks the sha512 from Google's manifest, and never ships it in the
APK. It is a native Android binary (about 221 MB) and needs no Node. Node would only serve MCP plugins that use `npx`; if we
want it, it goes in the APK as a native library.

Android blocks apps targeting Android 10 or later from directly executing a file they downloaded, with or without Node as
the parent. Agent therefore starts agy as `/system/bin/linker64 <path to agy> ...`. This works only for dynamically linked
binaries, which agy is. termux-exec documents the same method.

Tested on the Fold on 24 December with agy 1.6.4: it downloads, starts from inside Agent and returns JSON. It was not signed
in, so no answer has been tested. With the phone asleep the download lost its network, so agy jobs run in a foreground
service. Still to watch:
- agy updating itself: its own path looks like `linker64`, and a direct restart is blocked. Agent does the updates, and
  agy sits in a read-only folder that its updater can't replace;
- helper programs agy unpacks and runs: probably blocked too. Commands in `/system/bin` are not affected.

## Understanding a command
1. Speech to text on the phone, in Vietnamese and English (`Speech`).
2. Fixed patterns for apps, timers, alarms, calls and the flashlight (`Commands`), carried out by `Actions`. A command must
   match as a whole. Calls stop at the dialer.
3. Each recogniser knows one language, so of "turn on tiết kiệm pin" one hears "Turn on" and the other "tiết kiệm pin". `Ears` joins such
   halves. A setting is only switched when no recogniser heard more than that: of "turn off Wi-Fi at ten pm" one of them lost the time without a
   trace. A name and a state alone ("tiết kiệm pin on") are no command when spoken, because that is what is left of a question.
4. Otherwise, unless the words name an app or are a question that Agent answers itself, Gemma E2B hears the original recording. The model
   loads on the NPU for this and closes again, and the part that listens runs on the CPU. What it writes down goes through the same
   checks, and it has to hold the verb: on the Fold Gemma lost "tắt" from "tắt dark mode" and said "on".
   To test: `--ez clips true` for `TaskService` hears the WAV files in the app's `files/test` folder and carries out nothing.
5. Hard requests go to Gemini through agy. Not connected yet.

The same 20 computer-voiced commands on the Fold, 24 December:

| | E4B, NPU build | E4B, GPU | E2B, GPU |
| --- | --- | --- | --- |
| Background processes closed | 24 (100 once) | 54 and 99 | 7 and 8 |
| Memory | 3.1 GB | 4.5 GB | 2.4 GB |
| Load | 4 to 5 s | 11 to 13 s | 3 to 8 s |
| Right action, rules in the message with a sample command | 11 of 20 | 17 of 20 | not run |
| Right action, rules as system prompt, no sample | not run | 20 of 20 | 17 of 20 (Vietnamese 7 of 10) |

A sample command in the prompt leaked into answers, so the prompt has none. The NPU build stays a test option.

## Known risks
E4B in Agent on the Fold (GPU, 4,096 tokens, one minute of audio): 20 s to load, 15 s to answer, 4.6 GB at peak, and
Android closed 57 background processes to make room. So plain code handles simple commands, and Gemma loads only when needed. At 16,384 on the GPU Recap was killed and Play services
crashed, so stay at 8,192 or less; 8,192 itself is untested. 4,096 tokens hold about 2.5 minutes of audio, so longer
recordings are summarised in parts. If E4B can't stay resident during normal use, offline tasks need a smaller model. Shizuku needs a restart after reboot.
