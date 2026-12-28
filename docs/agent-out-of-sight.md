# Agent: working out of sight

Agent does a task where the user doesn't have to watch it, and gives back only the result.
Built, and run on the Fold6: the hidden screen, the handoff and the live notification work there. Everything must still work on the real
screen, because another phone or a system update can refuse a hidden one.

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
   For a ride or an order they are the numbered rules in `Plan`. For other goals it is the list of what has to be true at the end (`Wish`). When the task ends: the result, and Open when the app is part of it.
5. **Handoff.** Giving the result back. The app moves from the hidden screen to the real one. When it loses its place, Agent repeats
   the saved steps there. It checks the price again and says so when it changed. The last tap stays the user's.
6. **Watching.** The user says what matters ("tell me when a Saver bike drops under 45k"). Agent looks every 5 seconds, or as soon as the
   screen changes. Code compares the text with the last reading. Only a change that could matter goes to a model, as old and new text
   with one question. If it is what the user asked for, a notification opens the app.
   A watch only looks. It ends after a set time, at a login or security check, or when the phone is hot or low on battery.

## How it fits together
- `TaskService` runs a task: `byFunction`, else `inApp` on a hidden display, else `inApp` on the real one. `Work` holds what
  the notification (`LiveNotice`) and Agent's own screen show.
- `Functions` is the only way to another app's function, and holds the levels. `FunctionMatch` scores each one (fit with the request times
  how reliable it has been on this phone). A clear winner runs at once. When the score is unsure, `FunctionRoute` lets Gemma on the NPU
  choose between the functions and the screen. Gemini never sees the results.
  Samsung's functions don't list what they take, so Agent learns that from the error of a call and remembers it. A look-up that
  fails, needs an id or brings nothing is followed by the next function that fits, three at most, and then by the screen.
  A function that needs a yes shows its exact arguments in Agent.
- `Walk` asks Gemma one small question at a time (`Ask`). Code checks each answer against a JSON schema (`Shape`), and only an
  answer that doesn't fit is asked for again with the schema forced, because forcing takes over a second longer on the NPU. Code keeps the state, and a tap that missed is decided again.
- Every tap and every typing reads the page again first (`Hands.find`) and asks `Guard` about the page as it is then.
- `Wish` is one list for every request but a ride or an order: the right thing by its name, how it is wanted, every detail, and the last tap
  left to the user. Gemma takes the words from the request. Code drops words that aren't in the request, and adds a number that was left out.
- Such a goal has no fixed path. On each page, from the first one on, Gemma says which lines answer it or show that it is reached. A switch
  with the right name is read by code. When nothing shows it, Gemma says which line leads there, or none, and then the app's search is tried.
  Before the last tap, details that the page doesn't show are set, or named as something to check. After two pages without a way, or five opened
  pages, Gemma has lost its way.
- Gemma first names the line that comes closest and what that line is about, and then says whether that is what was asked. This found the answer on more saved pages than the two other wordings, and faster. Lines that name another day than the request are no answer (`Plan.otherDay`).
- The hidden screen is an ordinary upright phone screen, 1080 x 1920 at 420 dpi, so apps show one page at a time. On the real screen an app can then start its page again. When that loses the place, `Replay` does the steps again. An app that fills only the middle of a wide screen says wrongly where some of its lines are, so `tap` refuses when lines lie outside their window (`HiddenScreen.shifted`).
- A destination counts only when half the words of its name, and all its numbers, are in the line.
- Code does what a small model can't: it writes the date behind a weekday, turns milliseconds into times, and quotes the app's own lines
  when Gemma's answer has a number that they lack. Gemma doesn't check its own answers: that turned down right ones and passed wrong ones.
- In a ride, and on any page with a price, `Guard` never taps a button that shows no words, only a name from the app's code. A ride only goes forward: once the destination is asked for,
  only places can be chosen, and after the pickup point `Walk` waits for the list of rides. The result names the place that was tapped, and
  without one it is a question.
- A place is chosen by the words of its name and address together (`Walk.closest`). Code takes the only one with the most words. Branches more than 1 km
  apart are the user's choice, up to three with distance and address. Gemma only decides between places that are close to each other.
  Only results of the search count, not what the app suggested before. When a word of the name is missing in all of them, other than the kind of place, the user is asked.
- What a task does is only logged after `adb shell setprop log.tag.AgentProbe DEBUG`, because the lines can hold an address.
- `TaskService.begin` gives every task to Gemma first, which needs no internet. When it loses its way, the app closes and Gemini starts over
  (`onward`), if the user is signed in and the app is one of `Actions.open`, known to show nothing private. Never in `Actions.personal` apps: calendar, mail, messages, contacts, pictures, files, social apps and
  installed web apps by their kind, and notes, health, money and password apps by their names. The card says so before the start.
- In a look-up and any goal without rules of its own, `Guard.navigates` only lets Agent tap what opens a page: rows and tabs, and buttons that say
  where they lead. Android tells a button from a row by its class, but marks nothing as destructive. Everything else is the user's last tap.
- On the hidden display an app starts as a task of its own (NEW_TASK and MULTIPLE_TASK), on its first page. The
  app's cards are cleared from recents before that, unless the user has the app in front. `leave`
  removes the task again. An app that allows only one task still moves the user's card over and back.
- A line with the name of what is wanted is opened without the model (`Walk.direct`). When no line leads there, the app's own search is used. A field that only opens the page with the real one is tapped, and the text is typed again there (`Walk.again`).
- `Said` reads a ride or an order by its words, without a model, when every word has a place in it. Otherwise, and for an order when "About you" says how
  the user likes their food, Gemma fills in the form.
- `Meaning` matches buttons and dish names by what they mean. Known wordings come first. A short Vietnamese line that none of them fits is translated by ML Kit on
  the phone (`Translate`, about 30 MB, loaded once over any network) and looked up in small groups of words with one meaning. Gemma is asked after that. A translation can stop a tap,
  but never allows one that `Guard` stops. Test: `--es words "mì xào|Chọn điểm đón"` with `--ez quiet true` and any `--es goal`.
- `Wish` is the list a task is checked against. `Wish.read` fills it in for simple requests in English and Vietnamese, without a model. Gemma
  reads the others. Its words come from the request, and code adds the numbers, limits, days and "don't" parts that the
  model left out. "Done" needs a line or a switch with the thing's own name in the wanted state. Otherwise the user gets the last tap, with what
  to check.
- A button that doesn't say what it is for, such as "Install" or "Follow", only counts when the wanted name stands on it, in its list entry or above it (`Walk.whose`). An advert has the same button.
- An order with several fitting results ends with up to three of them, each with its price and shop (`Walk.best`). The pick is added to the request (`Pick`), and the same search finds that dish again.
- Typing presses Enter only in a search field (`Guard.enters`), and in the fields of a ride or an order. Enter anywhere else can send a message.
  Other goals only type into a search, because many fields save at once. What the user wrote stays.
- `About` sorts each line of "About you" once into place, ride, food or other. Code fills in a ride from it, and a model only gets the
  lines that fit the kind of task.
- `Agenda` answers questions about the user's calendar, read by `Calendar`, before anything else is tried. Code finds the days and writes the
  answer from the events. Gemma only chooses when a request names one event. A ride to "my next meeting" gets that event's place. Only
  Gemma sees events, never Gemini.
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
  watching pauses, and a task waits up to 5 minutes for the screen to come back. Not OWN_DISPLAY_GROUP: such a display gets its own sleep timeout and may lock the phone when it ends.
- An `ImageReader` that throws its pictures away keeps the app drawing.
- The hidden screen has a size of its own, so an app can start its page again when it moves to the real screen. Folding the phone restarts it too.
- Moving: `startActivityFromRecents` with display 0, then `am display move-stack`, then a new launch.
- Reading: `getWindowsOnAllDisplays` with FLAG_RETRIEVE_INTERACTIVE_WINDOWS, every window in order, because popups are windows too.
- Touching: a notification that pops up over the place could be opened by a tap. Before each tap and swipe, on either display, the
  service looks for a small window of another app there, waits up to 8 s for it to go, and touches nothing when it stays (`HiddenScreen.covered`).
- `input -d <display>`, and the keyboard policy HIDE, so that no keyboard appears on the real screen.
- An app the user has in front is never taken away. When the user opens the app during a task, that is a takeover, not a failure.

## Testing that a change is general
- A rule for one app, one function or one wrong answer isn't a fix. Say what was missing for the model, and give it that.
- The `pages` test takes `without: <words>` lines, which remove the answer from the page. The right answer is then none.
- Some apps and requests are never used while changing anything, and only show whether a change holds elsewhere.
