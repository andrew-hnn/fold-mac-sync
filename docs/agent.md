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
Material 3 Expressive in the phone's own colours: Android makes them from the wallpaper, in light and in dark (`PhoneTheme`, `Look`).
The font is Lexend, in small sizes with much space around them. A light card means Agent has something to show. The solid card in the third
colour (tertiary) means that the user has to act, and only it and the step that runs now use that colour.
- `Glow.kt` holds the soft gradients behind each page. They are made of the phone's colours, and only move while Agent listens or thinks, so that a
  page that rests costs nothing. `Squiggle` is Android's wavy line: it follows the voice, and flows while Gemini thinks.
- Over another app there is no card. `Melting` is a surface that is solid at the bottom of the screen and fades to nothing further up. Text only
  stands on the solid part. Android also blurs the app behind it (`Behind`); in battery saver it doesn't, and the app is dimmed instead.
- `Motion.kt` holds how things move, with the theme's springs. `Swap` changes one thing for another, `Turning` turns pages, `Rising` brings
  up a card over an app. What is on its way out takes no more taps. What moves without an end is only shown while something is being done.
- `MainActivity` holds the pages: the first page to ask on, with what is running, the list of chats, one chat, the steps of a task, Memory, About you, Setup,
  the Gemini sign-in and the tests. Setup names the first thing that is missing, and each of its groups opens a page.
  From 600 dp wide, the list and the open chat are side by side. An intent with a `probe` extra opens the tests page and runs that test.
- Back follows the finger (`backGesture`, `Pull`): the page before it already shows behind, and the card shrinks before it sinks. The overlay isn't an
  activity, so `Overlay` hands Android's back gestures on to Compose itself.
- `AskSheet` is the card for a request. Over `MainActivity` it goes away once the chat behind it shows the rest. In the assistant's overlay (next section)
  it stays open as the chat itself.
- A request goes through `Mic` (stops when the user does), `Hearing` (speech to text, then `Commands`) and, when it is no simple command,
  a card that names what Google gets. Start is the yes for that one task. The words can be corrected there.
- `ui/` only draws: it gets plain data and has no Android types except in `Font.kt`, so it can also be drawn on a computer.
- The chats are the whole history, in `chat.json` on the phone. They are never logged, and the user can remove one or clear them all. `history.json`, the list of single
  requests from before, is read once: each request that no chat has becomes one of its own.

## The assistant app and "Okay Agent"
`assistant/` makes Agent an assistant app. Only the user can choose it, in Settings, and it then replaces Gemini on the side key.
- `Overlay` shows `AskSheet` in Android's assistant window, so the app underneath keeps running. It asks for a see-through navigation
  bar itself, because Android otherwise paints it black there. That window can't ask for permissions; what needs one goes on in
  `MainActivity`. It doesn't open over the lock screen.
- Only Android's link to `AssistantService` gives the card the microphone. An update of Agent ended that link on the Fold (One UI 9, Dec 30):
  Android bound the service, stopped it once more for the same update, and never tried again. The card still opened but heard silence
  ("silencing record" in the log, `mService=null` in `dumpsys voiceinteraction`). `Link` finds that out after each update and before the card
  listens, and has the shell user make Android link again. Without Shizuku the card says so and offers Agent's own page.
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

## What is on the screen

Call Agent up and ask “What does this page say?” or “Tóm tắt trang này”. Or tap the chip and ask a question.
The chip works while Agent listens. Tap the cross to leave the page out. A follow-up keeps the page while it is chosen.
After an answer, “translate this” means the answer unless the page is still chosen. Name the page to ask about it again.

Android gives the assistant text when the side key or the wake words bring it up. The card opens straight away.
A question can wait up to a second and a half for the text. Agent reads the focused app's visible text and descriptions on a worker.
It ignores the picture. The home screen, lock screen, system windows, Agent itself and windows that give no text have no chip.
Banks and other private apps aren't read at all. Private tabs, logins and security checks leave only the app name. Agent takes out card numbers and codes.

- Mail, messages, calendars and other personal pages stay on the phone. That includes webmail and a browser with no known address.
  Gemma uses the NPU (the GPU on a phone without its NPU build) and up to three earlier exchanges about this page. It has 4,096 tokens for everything.
  Agent allows about 6,000 characters for the prompt, fewer for Vietnamese. When Gemma is busy or missing the answer says so.
- For other pages Google gets the question and page text after a tap on the chip or “Ask Gemini”.
  Agent sends up to 30,000 characters and 90,000 UTF-8 bytes. It stops at a line and says when it read only part.
  A web search gets only the words unless this page is chosen and the user agreed to give it to Gemini.

The page lasts for one opening. Only questions and answers stay in the chat. This feature adds nothing to Memory.
Gemini gets the text once per agy conversation. Leaving the page out starts a fresh conversation for the next Gemini question.
Google keeps what it received by its own rules. agy also saves a copy on the phone. Agent records its id in chat.json.
After the card closes and the answer ends, Agent forgets the id for follow-ups and runs `agy conversations clean --yes <id>`.
That command leaves the transcript in `brain/<id>`, so Agent deletes that folder itself.
The id stays on the cleanup list until that succeeds. Agent tries again when it loads the chats.

“Use what’s on the screen” in Setup is on at first. Turning it off asks Android for neither text nor a screenshot.
Android has its own switches for both in the assistant settings. Setup shows when text was off the last time the card opened.
Still to test on the phone: whether the side key gives text on One UI 9, what Chrome gives and how well Gemma answers.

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
- `Recollect` answers questions such as "what was the address I saw yesterday?", in the chat and from the card. It needs a sign that the user saw it,
  because "I read that coffee is bad" is for Gemini. Code works out the days (`Past`), finds the pages and takes the lines around the words. Gemma
  picks those that answer, and the answer names the app and time. A question about a whole day gets a list, without a model. The answer
  stays in the chat and the history when the page is forgotten.
- Untested on the phone: these questions, and a real protected window.
- `RecallStart` starts it again after a restart of the phone. Shizuku still has to be started by hand, and the notification says so.
- Private tabs were skipped on the phone (One UI prints the flags as a bare number, `0x2000` is the mark). Untested: battery use, and how often suggestions are useful.
  A `uiautomator` test over adb can't run at the same time.

## Suggestions inside other apps
Setup > In other apps (`suggest/`). Both parts work without an accessibility service, which banking apps refuse, and without being the
autofill service, which stays with the user's password app.

**A suggestion in an empty text field.** Off until the user turns it on. It needs the memory of the screen, Shizuku and Android's permission
to show over other apps.
- `PhoneUserService.field` waits in Shizuku's shell process for the field with the cursor (`Spot`): where it is, its name and hint, its type,
  and how many letters are in it. What the user typed doesn't leave that process.
- When the field is empty and stands still, `Chips` reads the page in the same way as the memory does, with the same private apps, pages and
  protected windows. `Cues` then looks for an earlier page that belongs to it. No model runs, and nothing leaves the phone.
- `Fit` decides what a field takes. Passwords, log-in codes, vouchers, cards, accounts, identity papers, user names and address bars take nothing, a booking code field
  takes only codes, a phone field only phone numbers. On a page that asks for such things, only a field that
  says what it is for gets one, or one for a message.
- The chip lies inside the field, on the right. A tap types it through `PhoneUserService.fill`, which checks once more that it is the same
  field and still empty, looks whether the app kept the text, and never presses Enter. Undo stays for 5 seconds, and leaves alone what the
  user has changed since. A tap in the first 0.4 s doesn't count. Holding the chip shows where it is from, and can forget
  that page or turn suggestions off in this app.
- It goes away when the user types, when the field loses the cursor or the keyboard closes, and while Agent works on a task. When the page around
  it changes, such as to another chat, it goes too with the next reading, which can take some seconds. What was
  taken or refused isn't suggested again for a day. While a chip is there, the memory's own notification stays away.
- Android draws such windows below the keyboard, so a chip can't lie over it.

**"Ask Agent" on selected text.** `AskTextActivity` is in Android's text menu (`ACTION_PROCESS_TEXT`). Some apps don't show that menu.
Any app can open it with any text, so nothing happens before a tap.
- Code finds a day and time or a street address (`Picks`). The calendar opens with a filled-in event that the user saves. A ride becomes a
  request in Agent, which the user starts.
- A question, or another wording of the user's own text (politer, shorter, English), goes to Gemini with the selected text and nothing else
  of the page. No chat or history keeps it (`Aside`).
- What replaces the user's text goes back to the app the way Android means it. A web page puts it only in the place of the last word, so there
  `PhoneUserService.replace` writes it into the field. When the text stands there twice, or the field isn't surely plain text (an editor as in web
  mail can hold bold words and links that Chrome doesn't mention), Agent copies the new wording and says so. It does the same when a browser keeps its pages from Agent. Android doesn't list windows that another one covers,
  so over a browser the card closes first, and over other apps it lets go of touches and the focus.
- A selected password, code or card number, or text from a private app, gets a warning before anything goes to Google.

Tested on the Fold (Dec 28, made-up pages in Chrome): the first chip came 1.0 to 2.0 s after the tap, inside the field, and typing, Undo, the
card with the source and going away all worked. Password and OTP fields got none. A page with a password field anywhere on it gets no
suggestions at all, because the memory doesn't read such pages. With the page still, Agent and its shell process used 1.6 % of a core each.
"Ask Agent" stands last in the text menu. The calendar form was right, and a question took 7 s. On Dec 29, with Canary's switch below, the chip
came 0.9 to 1.8 s after moving from one field to another, and Undo and the memory's notification worked. In the last round
the first field tapped on a page showed its chip after 1.0 to 2.1 s (`Floating.stir` makes Android draw it), "Name on card" and a field for a 6-digit
code got none, and Replace left repeated words and bold text alone. In a plain field it only copied, because Android gives a list of windows only
to those who ask for it (`follow`). With that,
Replace took 0.4 to 1.3 s, but removed bold and a link in an editor. Agent now copies there (`Picks.plainField`), not tested again. Untested: fields of native apps and folding while a chip is there. When there is no chip, the log says why (tag AgentSuggest), without any text of the page.

Chrome (seen in Canary 162, the same in the code of 159) shares the pages in its own tabs only while an accessibility service is on.
The connection from Shizuku's shell process doesn't count (`WebContentsAccessibilityImpl.getAccessibilityNodeProviderCompat`). Without one there
are no suggestions in its pages, and the memory and tasks don't see them either. Web views in other apps are read as before. Canary's own
switch opens them (worked on the Fold, Dec 29): `_ --force-renderer-accessibility` in `/data/local/tmp/chrome-command-line`, and "Enable command
line on non-rooted devices" in `chrome://flags`. With that flag on, anything with adb or Shizuku access can change how Canary starts. Without a
service Chrome doesn't always say where the cursor went, and it puts the name of a field into `supplementalDescription` instead of the hint.

Known limits: a chip can lie over an app's own icon in its field, and others see it when the user shares the screen. In two windows of one
browser the page can be read from the other window.

## Card during phone calls
Setup > In other apps > During phone calls (`call/`). Off until the user turns it on. While a call rings or goes on, a small card over the Phone app
shows what this phone has about the other side. It can't hear the call, no model runs, and nothing leaves the phone.
- `CallReceiver` gets Android's `PHONE_STATE`, which starts Agent when needed, so no service waits for calls. Android only adds the number with
  `READ_PHONE_STATE` and `READ_CALL_LOG`. Agent isn't the call screening app, that stays with Google's.
- `Caller` reads, and `Brief` picks at most four facts: the note in Contacts, events of the next 14 days whose title names the contact or that
  they are invited to, pages from the memory of the screen with them or their number (a chat, a driver, a parcel), and the last or missed call.
- The last call alone brings no card, because then one would come on each call. Calls missed in the last day do.
- A number that several contacts share names nobody. A hidden number gets no card, and short ones such as 113 neither.
- `Calls` follows the state. After a second call rang during the first, Android doesn't say which one goes on, so the card closes. When the user adds a second call themselves, Android says nothing, and
  the card still has the first one's name.
- After 20 seconds of talking only its top row stays, so that the buttons of the call are free. A tap opens it again. It can stand over other apps too,
  but it isn't in screenshots, recordings or shared screens.
- On a locked phone the card only says that there is something, and shows the rest once the phone is unlocked. A switch shows all at once.
- SMS aren't read: that permission is what scam apps ask for, and bank apps and Play Protect look for it.
- Calls in apps such as Zalo or Messenger don't send this broadcast, so they get no card.
- Test without a call: `am start -n io.github.andrewhnn.agent/.Probe --es probe call`, with `--ei wait 5` to lock the phone first. The names in it are made up.

## Settings that can be on or off
Battery saver, Wi-Fi, Bluetooth, Do not disturb, dark mode, airplane mode, mobile data, location, auto-rotate and NFC are set and read
directly (`Switch`), without a model and without opening Settings. The shell user runs a fixed command for each, through Shizuku. Code
reads the setting again before it says that it is on or off. When the phone didn't take it, the request goes through Settings as before.

The words are in one file for each language (`resources/words`), and `Dictionary` looks a request up as a whole. The names of settings become "_",
words that say nothing go, and what is left has to be in a file: "turn on tiết kiệm pin" is "turn on _", and of "turn off Wi-Fi at 10 pm" too much is left, so
that still goes to the model. In Setup the user chooses the languages they speak, and adds their own names for settings (`Speaking`). Each
language is one more recogniser that hears every spoken setting, and its file is used for typed requests too.

## Music
Simple commands play something new or steer the player that runs, in Vietnamese, English or both (`Music`), without a model:
- "Play X" goes to the usual player, which the user can change in Setup, or to the app that the request names. Cider is the default when it's installed, because it starts out of sight:
  Agent calls its app function `playMusic` through Shizuku, and Cider answers with a sentence about what it plays. It looks for a playlist among the user's own first. Any other player, and Cider without
  Shizuku, gets Android's request to search and play (`MEDIA_PLAY_FROM_SEARCH`) and comes to the front. Agent then only says what it asked for, because the app doesn't answer.
  Behind the lock screen, or once the user has left Agent (`Front`), Android would block that without a word, so Agent says so instead.
- "Play music" goes on in the usual player, or starts it. "Resume" goes on with what was heard last, also when that was a video.
- Pause, resume, next and previous are the keys of a headset, which Android gives to the player that was heard last. Agent looks whether it worked before it says so.
- "What's playing" reads Android's list of players through Shizuku (`Session`), never the work profile's, and never into the log. The volume is that of music and videos. Android 17 can ignore a change from an app without
  a visible page, so Agent reads it again and then lets the shell set it.

A request with a time, a condition or a second wish ("play lofi for 30 minutes", "and turn off the lights") isn't half done: it goes on as before. "Mở" and "bật" open many things, so with them the
request has to name a kind of music or a music app. Every recogniser hears a spoken name. When two of them would play different things, Gemma listens too, or the card asks.
What was started, paused or made louder isn't read aloud. Not on a phone yet.

## Working inside other apps
`task/` gives Gemma a goal and no steps for the app. Each round it gets the goal, its last actions and the current screen as a
numbered list, and chooses one action. It also says what it expects to see, so a wrong turn shows up in the next round.
- `PhoneUserService` reads and touches the screen from Shizuku's shell process. It reads through UiAutomation directly, because the
  `uiautomator dump` command waits for a still screen and fails on Grab. It isn't an accessibility service, which some banking apps refuse.
- Shizuku can stop in the middle, because a tool that hides debugging from a banking app ends it for a while. `surviving` then waits up to 5
  minutes and begins a look-up again. A task that did anything else is never repeated, and says that it was stopped. A watch waits 10 minutes and
  opens its app again. A result that was there already is kept.
- Chrome and browsers built on it don't give the page of an ordinary tab or an installed web app to anything but an accessibility service that is
  switched on. Without one, Agent only sees the browser's own bars (`Screen.hides`). A look-up says so once that has lasted for 6 s, or 20 s in a
  web app (`Hands.hides`). Other tasks go on with the browser's own buttons and say so if they get stuck. A WebView in an app isn't affected.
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
- Questions about the user's calendar, photos, mails, services and what was on the screen are Agent's own (`TaskService.own`), and none of them gets into Gemini's
  conversation. Only "Let Gemini help" hands a service's question, without its names, to a separate run of agy. Those that lack a permission or Shizuku go to the card, which asks for it.
- A request that several apps can do goes to the card as well, to choose one.
- A ride, a watch, a question about the phone itself (`Actions.appFor` takes Settings) or anything in a named app goes through the card for a new request, which says what Google gets. "What is Spotify?" asks about
  the app itself, so it isn't one of these.
- In the assistant card a question about the current page goes the way described in “What is on the screen”.
- Everything else goes to Gemini, one question at a time. agy keeps the conversation by its id, so follow-ups work. It only ever has
  Gemini's own turns and any page the user shared with it. It gets nothing that was answered on the phone, and not "About you".

**Web search.** The globe beside the text field makes the next message a web search, spoken or typed. "Search the web for ..." and "tìm trên mạng ..." do the same (`Web.asked`),
and so does the button on the card for a new request, beside "Ask Gemini" or the app. Without any of these, `Web.needs` finds the questions whose answer changes from day to day
(news, the weather, prices, opening hours, results), by plain code, and only among those that would go to Gemini anyway. In all of them Gemini is told to search before it answers, and the chat says at once that it is searching.
A short follow-up to a searched answer ("and in Đà Lạt?") is searched too (`Web.goesOn`). For any other question Gemini still decides by itself. The line under the answer says whether agy reported a search (`Stream.searched`). agy's documentation doesn't name its search tool, so any tool with "search" in its name counts, except those for files and code.
- With a search picked, the words are never a command and never a task in an app. When they ask for something private (calendar, mail, photos, a service, the memory of the screen, messages, a private app), the
  card comes up first. "Search the web" is its main button and looking on the phone the other one, and then Google gets the words on the card and any open page the user has chosen to share with Gemini.
- A search that goes back to a private answer ("where is that?" after a look at the calendar) isn't sent, like any other follow-up of that kind.
  That also holds when Gemini answered something since, if the words point at something and name what only the private answer had (`Refer.further`).
- To test over adb: add `--ez web true` to the test below.

`Stream` shows the answer while agy writes it. Each answer says who gave it. Clearing the chats in Setup deletes every one from
the phone, and a chat or a single task can be removed too; Google keeps what it got by its own rules. agy can search the web, but Agent's rules in its settings (`Agy.DENIED`) keep it from running commands, touching files and opening addresses, in every mode.
To test Gemini's part without the screen: `adb shell setprop log.tag.AgentProbe DEBUG`, then `am start-foreground-service -n
io.github.andrewhnn.agent/.AgyService -a ask --es question "..."` and read the log tag `AgentProbe`. `--es conversation <id>` asks on, and `-a stop` stops it.
Such a test leaves nothing in the chat.
On the Fold on 26 December the first words came after 5 s, or 10 s with a web search. The rules refused writing a file, running
`ls` and reading a file there; opening an address wasn't tried, because Gemini said it has no tool for it. The calendar from the chat isn't tested there yet.
Neither are questions about the memory of the screen, see `Recollect` above.

### When a chat begins and ends
Everything the user asks is a turn of a chat (`Talk`, kept by `Talks`), by voice or typed, whether it is a setting, a task or a question.
- Each time the user calls Agent up, with the side key or the wake words, `Overlay` begins a new chat. The card stays open and shows the answers, so the user can ask on, and
  the chat ends when they close it. Calling Agent up again begins the next one. How much time went by doesn't matter.
- The card also closes when it has to: when it opened an app or a call, when a task needs the user's own screen (`Asker.makeWay`, because Agent would tap on the card), and when something
  needs a permission, which only Agent's page can ask for. That page then goes on with the same chat. A task or an answer of Gemini goes on without the card, and is in its chat afterwards.
- A request from the first page begins a new chat too. A chat opened from the list goes on with Gemini’s conversation unless it included a page. The newest 400 turns are kept.
- A spoken question can be misheard, so it goes to Gemini after a tap, unless Gemini gave the last answer less than 30 minutes ago or the user already chose to share this page. Typed ones go at once.
- What was stopped, or cut off because the user left, stays in its chat as "Stopped." and can be asked again. It takes the same way as a new message then, so a private one stays private.
- Agent does one task at a time. A second one stays on the card, which names the running one and can stop it. A task or a watch that was cut off because Android closed Agent
  or the phone restarted says so in its chat the next time Agent opens (`Turn.of`, `WatchService.lost`).

### Follow-ups
A new request is first looked at alone, so simple commands take no longer than before. Only one that isn't a command is read as a follow-up (`Refer`):
1. Code knows the usual ones: "turn it off again" and "is it still on" after a setting or the flashlight, "Bluetooth too", "again", another day, the answer to a question of Agent's (free words only for 30 minutes), "the second one" from its
   list. A spoken one counts only when no recogniser heard more than that or a "don't", as with every setting (`Ears`). "Turn it off" as the first words of a chat gets an answer of Agent's own. "Turn it off" acts at once only when the setting was the very last turn and
   less than 30 minutes ago (`Refer.JUST_MS`), because an old chat can be opened again; otherwise the card asks. "Turn it off at ten" gets an answer of Agent's own, that it can only switch right away, and doesn't go to Gemini.
2. When the words point back ("there", "and Minh?", "the cheaper one") and the last turn was done on the phone, or the request is for the phone, Gemma reads the newest turns that fit in about
   5,000 characters and writes one whole request. After a private answer it also reads short questions and ones with a word of that answer ("who's coming?", `Refer.near`). It has to load for that. What it wrote shows on the card or under the answer.

Only the whole request goes on, never the chat. What repeats an action or comes from Gemma waits for a tap on the card, also when it is a simple command; only questions that Agent answers itself run at once.
Gemini never gets what was only on the phone: code compares the words (`Refer.read`). Those that come from an answer of the phone, or from a private question, make the request `local`, and then Gemma works alone
(`Work.local`, kept in the history too). A name that is a common word too, such as An, Long or Mai, only counts as known where it stands with a capital. A general question that goes back to the phone's own turns isn't sent; Agent says so and asks for a whole question. The same goes
for a follow-up to one of the phone's turns that Gemma can't read, because it is busy, missing or fails. Right after a
private answer code alone decides (`Refer.guarded`): a question with "it" or "that", one that names nothing ("who's coming?") and one with a word of that answer never go to Gemini, whatever Gemma wrote. Turns that were stopped or failed before an answer don't count as the last one. In a chat where the last answer is Gemini's, a general follow-up
goes to Gemini, which doesn't know what the phone answered before. None of this has run on a phone yet.

### Reading answers aloud
`voice/` reads the answers of a chat aloud, on the phone, so it may read the private ones too. Setup has the choice: always, only when the user spoke
(the default), or never (`Aloud`). A request that was typed after a spoken one gets no voice, but an answer to Agent's own question goes on with the spoken request.
- `Voice` follows the chat that is on the screen (`ReadAloud`). Its reading ends when the chat goes out of sight, Agent listens, the user asks something new or taps "Stop reading",
  headphones are pulled out, or a call or another app takes the sound. An answer that is still to come isn't lost by that: answers wait for their turn, and one is still read
  within 30 seconds after its chat went out of sight. From the card to Agent's own page, the reading goes on with the same sentence.
- `Script` cuts the answer into sentences while Gemini still writes, and leaves out Markdown, code, addresses and emoji. `Speaker` makes the next sentence while `Player` plays one.
- `Numbers` writes numbers, times, dates, prices and units as Vietnamese or English words, because the model skips digits in English. `Language` picks one
  by the words around the number, then by the sentence, then by the whole answer.
- The model is DongLao-TTS v1 (28.6M parameters, MIT) with two of its synthetic voices, An Hoàng (male, the default) and Bích Tịnh (female). Setup has the choice (`Reader`), and a tap on one plays a sample. `libagentvoice.so` has its C++ engine (ggml), sea-g2p
  (Apache 2.0), which turns words into sounds of speech, and `voice-native/jni.cpp`. `voice-native/build.sh` builds it again from pinned commits. Each voice is about 10 KB in `assets/voice`.
- Setup downloads the model (81 MB) and sea-g2p's dictionary (63 MB) from fixed revisions, and `VoiceModel` checks their hashes, because a damaged model could end the app. Without them
  Agent only shows its answers.
- The engine stops after 20 seconds of speech and fails on very long text, so it only gets single sentences of up to 200 characters.
- Compared with KorvaTTS, Supertonic 3 and VieNeu-TTS v3 on a computer, with a speech recogniser as the listener: no wrong words in Vietnamese or English and 4.5 % in mixed sentences, with only four
  short sentences each. That was the ONNX build; this one was compared with it by length and spectrum. On two threads of an Intel i3 a second of speech took 0.10 s.
- Test: `am start -n io.github.andrewhnn.agent/.Probe --es probe voice --es text "..."` saves the sound as `test/voice.wav` and says how long it took. It plays nothing.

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

## The lock screen
"Next event" is a widget for the row under the clock on Samsung's lock screen (`glance/`). It needs neither Good Lock nor Shizuku. Samsung doesn't
document how its lock screen picks widgets. Its Weather app has category `0x2000` and a second description, `samsung.appwidget.monotone.info`, so ours
does too. A test app marked this way was in the editor's list on the Fold6 (One UI 9, Android 17). An update of One UI can break it.

It says "Class", "Meeting" or "Event" and when that starts. Names and places are off by default (Setup, Lock screen), because anyone can read a
lock screen, and links to calls never show. Code reads the calendar, and no model sees it. The always-on display can keep an old picture for a
while, so there is no countdown. It looks a week ahead. An event that is still running, or a whole day, shows when nothing else comes first.
A change in the calendar starts a job. Otherwise the phone wakes for a moment 10 to 20 minutes after an event starts, and at midnight. In deep
sleep that can be an hour later.

Not tried on the phone yet: how the three sizes look, whether the colour follows the clock, and the tap that opens the calendar.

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

Agent's own questions use E2B on the NPU where the Fold6's file (SM8650) is there. Any other phone, such as a Pixel, downloads the normal E2B file in Setup
and runs it on the GPU, or on the CPU when the GPU fails (`Gemma.way`). Not measured on a Pixel yet.

A sample command in the prompt leaked into answers, so the prompt has none. The NPU build stays a test option.

## Known risks
E4B in Agent on the Fold (GPU, 4,096 tokens, one minute of audio): 20 s to load, 15 s to answer, 4.6 GB at peak, and
Android closed 57 background processes to make room. So plain code handles simple commands, and Gemma loads only when needed. At 16,384 on the GPU Recap was killed and Play services
crashed, so stay at 8,192 or less; 8,192 itself is untested. 4,096 tokens hold about 2.5 minutes of audio, so longer
recordings are summarised in parts. If E4B can't stay resident during normal use, offline tasks need a smaller model. Shizuku needs a restart after reboot.
