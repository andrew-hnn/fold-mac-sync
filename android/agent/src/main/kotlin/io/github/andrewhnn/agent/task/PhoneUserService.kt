package io.github.andrewhnn.agent.task

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityOptions
import android.app.UiAutomation
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dalvik.system.PathClassLoader
import io.github.andrewhnn.agent.IPhoneService
import io.github.andrewhnn.agent.recall.Nearby
import io.github.andrewhnn.agent.Switch
import io.github.andrewhnn.agent.recall.Protected
import io.github.andrewhnn.agent.suggest.Picks
import io.github.andrewhnn.agent.suggest.Spot
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs in Shizuku's shell process (uid 2000). Shizuku calls the constructor with a Context, or the one without arguments
 * before version 13, and then there is no hidden screen.
 * It reads through the connection behind the `uiautomator` command. The command itself waits for a still screen,
 * and fails on apps with moving banners.
 */
class PhoneUserService(private val context: Context?) : IPhoneService.Stub() {
    constructor() : this(null)

    /** A hidden display and what is on it. */
    private class Hidden(val display: VirtualDisplay, val images: ImageReader, val thread: HandlerThread, val width: Int, val height: Int) {
        var app = ""
        var component = ""
        /** Tasks that the user had in the background. They go back there when the display ends, and are not destroyed with it. */
        val borrowed = mutableSetOf<Int>()
    }

    private val hidden = ConcurrentHashMap<Int, Hidden>()
    private val changes = Changes(SystemClock::uptimeMillis)
    private var listening = false
    private var suppressesServices = false
    private var disconnect: () -> Unit = {}
    /** What apps call the grey shapes that stand in for content, in place of a progress bar. */
    private val PENDING = Regex("shimmer|skeleton", RegexOption.IGNORE_CASE)
    private val ON = Regex("(?:selected|checked|on|đã chọn|đã bật)", RegexOption.IGNORE_CASE)

    private val automation: UiAutomation by lazy {
        (runCatching { direct() }.getOrElse { Log.w("AgentProbe", "Reading the direct way failed", it); suppressesServices = true; wrapped() }).apply {
            serviceInfo = serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
        }
    }

    /** Hidden from apps but open to the shell. With the flag, the user's own accessibility services keep running. */
    private fun direct(): UiAutomation {
        val looper = HandlerThread("screen").apply { start() }.looper
        val connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance()
        val made = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, Class.forName("android.app.IUiAutomationConnection"))
            .apply { isAccessible = true }.newInstance(looper, connection)
        UiAutomation::class.java.getDeclaredMethod("connect", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(made, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        disconnect = { UiAutomation::class.java.getDeclaredMethod("disconnect").apply { isAccessible = true }.invoke(made) }
        return made
    }

    /** The way the `uiautomator` command does it. It pauses the user's accessibility services until it disconnects. */
    private fun wrapped(): UiAutomation {
        val type = PathClassLoader("/system/framework/uiautomator.jar", javaClass.classLoader)
            .loadClass("com.android.uiautomator.core.UiAutomationShellWrapper")
        val wrapper = type.getConstructor().newInstance()
        type.getMethod("connect").invoke(wrapper)
        disconnect = { type.getMethod("disconnect").invoke(wrapper) }
        return type.getMethod("getUiAutomation").invoke(wrapper) as UiAutomation
    }

    // Only a few exception types cross to the app's process, IllegalStateException is one.
    override fun screen(display: Int): ByteArray = try {
        Packed.pack(if (display == HiddenScreen.REAL) root().also { listen() }.let { read(it).also { n -> aimed(display, listOf(it.window to n)) } }.json().toString() else readHidden(display).json().toString())
    } catch (e: Exception) { error("The screen can't be read: $e") }

    /**
     * The window in use on the real screen. With a hidden display, the system's active window can be over there,
     * so it is picked from the real screen's own list.
     */
    private fun root(): AccessibilityNodeInfo {
        if (hidden.isNotEmpty()) {
            val windows = runCatching { windows(HiddenScreen.REAL) }.getOrDefault(emptyList())
            val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val front = windows.firstOrNull { it.isActive } ?: apps.firstOrNull { it.isFocused } ?: apps.maxByOrNull { it.layer }
            front?.root?.let { return it }
        }
        return automation.rootInActiveWindow ?: error("no window")
    }

    private fun windows(display: Int): List<AccessibilityWindowInfo> = automation.windowsOnAllDisplays.get(display).orEmpty()

    private fun readHidden(display: Int): Node {
        val h = hidden[display] ?: error("the hidden screen has ended")
        changes.read(display)
        val windows = windows(display).mapNotNull { w -> w.root?.let { w to Window(w.type, w.layer, read(it), w.isFocused) } }
        aimed(display, windows.filter { it.second.type == HiddenScreen.APPLICATION }.map { it.first to it.second.root })
        return HiddenScreen.compose(windows.map { it.second }, h.width, h.height) ?: error("no window")
    }

    /** Displays where the lines aren't where they say, see [HiddenScreen.shifted]. */
    private val shifted = ConcurrentHashMap.newKeySet<Int>()
    private fun aimed(display: Int, windows: List<Pair<AccessibilityWindowInfo?, Node>>) {
        val off = windows.any { (w, n) -> w != null && Rect().also(w::getBoundsInScreen).let { HiddenScreen.shifted(n, it.left, it.top) } }
        if (off) shifted += display else shifted -= display
    }

    private fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)

    /**
     * [near] leaves out the parts of a web page that aren't on the screen. A long article has thousands of them, and each is a question to the browser.
     * Only inside a web page ([web]), because of the Compose holders below.
     */
    private fun read(n: AccessibilityNodeInfo, near: Near? = null, web: Boolean = false): Node {
        val page = web || near != null && n.className?.toString() == "android.webkit.WebView"
        val b = bounds(n)
        // Some Compose holders call themselves invisible while the button inside is visible, such as Grab's "Add to Basket".
        val seen = n.isVisibleToUser
        if (near != null && page && !web) near.view = b
        // The web page itself is named by its title, which needn't be on the screen.
        if (near != null && page) near.letters = (near.letters ?: 0) + if (web && seen) n.text?.length ?: 0 else 0
        return Node(
            app = n.packageName?.toString().orEmpty(),
            text = if (seen) (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription?.takeIf { it.isNotBlank() } ?: if (writes(n)) called(n) else "").toString() else "",
            name = n.viewIdResourceName?.substringAfter('/').orEmpty(),
            left = b.left, top = b.top, right = b.right, bottom = b.bottom,
            tappable = seen && n.isClickable, field = seen && writes(n), on = n.isChecked || n.isSelected || n.stateDescription?.let(ON::matches) == true, secret = seen && n.isPassword,
            switch = n.isCheckable && n.className?.let { "Switch" in it || "CheckBox" in it || "Toggle" in it } == true,
            spoken = n.text.isNullOrBlank(), heading = n.isHeading, entry = n.collectionItemInfo != null, spins = seen && (spins(n) || n.viewIdResourceName?.let(PENDING::containsMatchIn) == true),
            filled = writes(n) && !n.isShowingHintText && !n.text.isNullOrBlank(),
            does = if (seen) n.actionList.firstOrNull { it.id == AccessibilityNodeInfo.ACTION_CLICK }?.label?.toString().orEmpty() else "", guarded = n.isAccessibilityDataSensitive,
            button = n.className?.let { it.endsWith("Button") && !it.endsWith("RadioButton") && !it.endsWith("ToggleButton") } == true,
            choice = n.className?.let { it.endsWith("RadioButton") || it.endsWith("CheckedTextView") } == true,
            web = n.className?.toString() == "android.webkit.WebView",
            // In the order they are drawn, so the last one is on top.
            children = (if (near != null && page) nearby(n, near) else children(n)).sortedBy { it.drawingOrder }.map { read(it, near, page) },
        )
    }

    /** A text field. Some apps don't mark theirs as one, but say that text can be put into it. */
    private fun writes(n: AccessibilityNodeInfo) = n.isEditable || n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT } || n.className?.toString() == "android.widget.EditText"

    /** A progress bar without an amount: something is loading. */
    private fun spins(n: AccessibilityNodeInfo): Boolean {
        val range = n.rangeInfo ?: return n.className?.toString() == "android.widget.ProgressBar"
        // RANGE_TYPE_INDETERMINATE, new in Android 16.
        return range.type == 3
    }

    private fun children(n: AccessibilityNodeInfo) = (0 until n.childCount).mapNotNull { n.getChild(it) }

    override fun type(display: Int, x: Int, y: Int, text: String, enter: Boolean): Boolean = try {
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            children(n).firstNotNullOfOrNull(::find) ?: n.takeIf { writes(it) && !it.isPassword && bounds(it).contains(x, y) }
        val roots = if (display == HiddenScreen.REAL) listOf(root()) else {
            check(hidden.containsKey(display)) { "the hidden screen has ended" }
            windows(display).filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }.sortedByDescending { it.layer }.mapNotNull { it.root }
        }
        val field = roots.firstNotNullOfOrNull(::find)
        field != null && field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }).also {
            // Enter would send what stood there before.
            if (it && enter) field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    } catch (e: Exception) { error("Typing failed: $e") }

    override fun tap(display: Int, x: Int, y: Int) {
        check(display !in shifted) { "The app fills only a part of the screen, so a tap could hit the wrong thing. Turn the phone upright and ask again." }
        if (free(display, x, y)) input(display, "tap", x, y)
    }
    override fun swipe(display: Int, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) { if (free(display, x1, y1)) input(display, "swipe", x1, y1, x2, y2, ms) }

    /**
     * Waits until no notification lies over this place, because a touch would open what somebody wrote to the user. False when it stays. Then nothing is
     * touched, and the next look at the screen shows that nothing changed.
     */
    private fun free(display: Int, x: Int, y: Int): Boolean {
        listen()
        if (within(POP_UP_MS) { !covered(display, x, y) }) return true
        Log.w("AgentProbe", "Something lies over the place to touch, so nothing was touched")
        return false
    }

    private fun covered(display: Int, x: Int, y: Int): Boolean {
        val all = windows(display)
        // Only where a window can be touched, which is less than its size for the one with the notifications.
        val touch = all.map { w -> Region().also(w::getRegionInScreen).bounds.let { HiddenScreen.Place(w.type, w.layer, w.root?.packageName?.toString().orEmpty(), it.left, it.top, it.right, it.bottom) } }
        return HiddenScreen.covered(touch, x, y)
    }
    override fun key(display: Int, code: Int) = input(display, "keyevent", code)

    @Synchronized
    override fun hide(): Int = try {
        automation
        // Without the direct connection, the user's accessibility services would stay paused for as long as a watch runs.
        val why = when {
            context == null -> "Shizuku gave no context"
            suppressesServices -> "it would pause the accessibility services"
            locked() -> "the phone is locked"
            else -> null
        }
        if (why != null) Log.w("AgentProbe", "No hidden screen: $why")
        if (why != null) -1 else create(context!!)
    } catch (e: Exception) {
        Log.w("AgentProbe", "No hidden screen", e)
        -1
    }

    /**
     * An ordinary phone screen, upright, whatever the real one is. Apps then show one page at a time and fill it. On a wide screen they put
     * two next to each other, or fill only the middle and say wrongly where their lines are.
     */
    private fun create(context: Context): Int {
        val (width, height) = 1080 to 1920
        val manager = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(Shell(context))
        // An app stops drawing when nobody takes its pictures, so they are taken and thrown away.
        val thread = HandlerThread("pictures").apply { start() }
        val images = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        images.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(thread.looper))
        var display: VirtualDisplay? = null
        try {
            val made = manager.createVirtualDisplay("agent", width, height, DENSITY, images.surface, FLAGS)
                ?: error("refused")
            display = made
            val id = made.display.displayId
            // No keyboard for this display, so that none appears on the real screen.
            windowManager("setDisplayImePolicy", id, IME_HIDE)
            listen()
            hidden[id] = Hidden(made, images, thread, width, height)
            return id
        } catch (e: Exception) {
            display?.release()
            images.close()
            thread.quitSafely()
            throw e
        }
    }

    /** Asks for the lists of windows and for events from every display. */
    private fun listen() {
        if (listening) return
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            eventTypes = eventTypes or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or FIELD_EVENTS
        }
        val displayOf = AccessibilityEvent::class.java.getMethod("getDisplayId")
        automation.setOnAccessibilityEventListener {
            if (it.eventType and FIELD_EVENTS == 0) changes.touched(displayOf.invoke(it) as Int)
            synchronized(events) { events.count++; (events as Object).notifyAll() }
        }
        listening = true
    }

    @Synchronized
    override fun launch(display: Int, component: String): Int = try {
        require(COMPONENT.matches(component)) { "not a component: $component" }
        if (display == HiddenScreen.REAL) {
            // Opening it here would take it off a hidden display, where a watch may need it.
            if (tasks().any { it.app == component.substringBefore('/') && it.display in hidden.keys }) IPhoneService.TAKEN
            else if (start(display, component.also { clear(it.substringBefore('/')) }).also { closeShade() }) IPhoneService.OPENED else IPhoneService.REFUSED
        } else open(display, component)
    } catch (e: Exception) {
        Log.w("AgentProbe", "Opening $component failed", e)
        IPhoneService.REFUSED
    }

    private fun open(display: Int, component: String): Int {
        val h = hidden[display] ?: return IPhoneService.REFUSED
        // Under the lock screen nothing is visible, so the app the user has in front can't be told apart.
        if (locked()) return IPhoneService.REFUSED
        val app = component.substringBefore('/')
        var tasks = tasks()
        when (HiddenScreen.start(tasks, app, display, hidden.keys)) {
            HiddenScreen.Start.IN_USE -> return IPhoneService.IN_USE
            HiddenScreen.Start.TAKEN -> return IPhoneService.TAKEN
            HiddenScreen.Start.OPEN -> {}
        }
        if (clear(app)) tasks = tasks()
        val before = tasks.filter { it.app == app && it.display == HiddenScreen.REAL }
        // Any card of the user's, because a link can bring over another app's too.
        h.borrowed += tasks.filter { it.display == HiddenScreen.REAL }.map { it.id }
        fun there() = tasks().any { HiddenScreen.shows(it, app) && it.display == display }
        val page = before.firstOrNull { HiddenScreen.web(app) && HiddenScreen.shows(it, app) }
        var arrived = false
        if (page != null) {
            // The icon would bring an open web app to the front of the real screen, so its task is moved instead.
            for (way in listOf<() -> Unit>({ fromRecents(page.id, display) }, { activityTasks("moveRootTaskToDisplay", page.root, display) })) {
                if (!arrived) { runCatching(way).onFailure { Log.w("AgentProbe", "A way to move failed", it) }; arrived = within(2_000, ::there) }
            }
        } else {
            // A card of its own, on the app's first page.
            if (!start(display, component, another = !HiddenScreen.web(app))) return IPhoneService.REFUSED
            // A web app starts its browser first.
            arrived = within(if (HiddenScreen.web(app)) 10_000 else 5_000, ::there)
        }
        // A task in the background can stay where it is when its app is started, so it is moved.
        if (!arrived && page == null) before.firstOrNull()?.let {
            runCatching { fromRecents(it.id, display) }
            arrived = within(2_000, ::there)
        }
        if (!arrived) {
            // Some apps only run on the real screen. One that has just come up there goes behind what the user was doing.
            tasks().filter { it.app == app && it.display == HiddenScreen.REAL && it.visible }.forEach { runCatching { toBack(it) } }
            return IPhoneService.REFUSED
        }
        h.app = app
        h.component = component
        return IPhoneService.OPENED
    }

    @Synchronized
    override fun show(display: Int): Int = try {
        val h = hidden[display]
        val before = h?.let { tasks().firstOrNull { t -> t.display == display && HiddenScreen.shows(t, it.app) } }
        when {
            h == null || before == null -> IPhoneService.NOT_MOVED
            locked() -> IPhoneService.LOCKED
            else -> { closeShade(); move(display, h, before) }
        }
    } catch (e: Exception) {
        Log.w("AgentProbe", "Moving to the real screen failed", e)
        IPhoneService.NOT_MOVED
    }

    /**
     * Takes the cards of [app] out of recents, so that it starts fresh and not on a page that the user left open. One that the user has in
     * front stays, and so does an installed web app, whose card belongs to the browser. False when there was none.
     */
    private fun clear(app: String): Boolean {
        if (HiddenScreen.web(app)) return false
        val shown = tasks().filter { it.visible }.map { it.id }.toSet()
        val recent = runCatching {
            // Up to 100 cards of the main user.
            val slice = activityTasks("getRecentTasks", 100, 0, 0)!!
            (slice.javaClass.getMethod("getList").invoke(slice) as List<*>).filterIsInstance<android.app.TaskInfo>()
        }.onFailure { Log.w("AgentProbe", "Recents can't be read", it) }.getOrDefault(emptyList())
        val cards = recent.filter { it.taskId !in shown && (it.baseIntent.component ?: it.baseActivity)?.packageName == app }.map { it.taskId }
        cards.forEach { id -> runCatching { activityTasks("removeTask", id) }.onFailure { Log.w("AgentProbe", "A card couldn't be cleared", it) } }
        return cards.isNotEmpty()
    }

    /** Tries the ways to move a task, the one that keeps the app's place best first. */
    private fun move(display: Int, h: Hidden, before: AppTask): Int {
        val ways = listOf<() -> Unit>(
            { fromRecents(before.id, HiddenScreen.REAL) },
            { activityTasks("moveRootTaskToDisplay", before.root, HiddenScreen.REAL) },
            { start(HiddenScreen.REAL, h.component) },
        )
        for (way in ways) {
            runCatching(way).onFailure { Log.w("AgentProbe", "A way to move failed", it) }
            var answer = IPhoneService.NOT_MOVED
            within(2_500) { answer = HiddenScreen.arrival(before, tasks()); answer != IPhoneService.NOT_MOVED }
            if (answer != IPhoneService.NOT_MOVED) {
                // It is the user's now.
                h.borrowed -= before.id
                leave(display)
                return answer
            }
        }
        return IPhoneService.NOT_MOVED
    }

    @Synchronized
    override fun leave(display: Int) {
        val h = hidden.remove(display) ?: return
        // Releasing the display destroys what is on it. What was the user's goes to the back of the real screen first.
        runCatching { tasks().filter { it.display == display && it.id in h.borrowed }.forEach(::toBack) }
            .onFailure { Log.w("AgentProbe", "A task couldn't be put back", it) }
        // Agent's own cards would stay in recents, empty.
        runCatching { tasks().filter { it.display == display && it.id !in h.borrowed }.forEach { activityTasks("removeTask", it.id) } }
            .onFailure { Log.w("AgentProbe", "A task couldn't be removed", it) }
        runCatching { h.display.release() }
        h.images.close()
        h.thread.quitSafely()
        changes.forget(display)
    }

    override fun changed(display: Int, ms: Int): Int = changes.await(display, ms) {
        display != HiddenScreen.REAL && hidden[display].let { h ->
            // The app has left when the user opened it, for example. Before anything is opened, only the display counts.
            h == null || h.app.isNotEmpty() && runCatching { tasks().none { it.display == display && HiddenScreen.shows(it, h.app) } }.getOrDefault(false)
        }
    }

    @Synchronized
    override fun follow(): Boolean {
        automation
        if (suppressesServices) return false
        listen()
        return true
    }

    override fun unprotected(): ByteArray = try {
        changes.read(HiddenScreen.REAL)
        fun protects() = Protected.on(run(listOf("dumpsys", "window", "windows")))
        // Asked again afterwards, because another window can have come up during the reading.
        if (protects()) ByteArray(0) else (near()?.let { Packed.pack(it.json().toString()) } ?: byteArrayOf(0)).takeUnless { protects() } ?: ByteArray(0)
    } catch (e: Exception) { error("The screen can't be read: $e") }

    /** Everything that happened on any display, for [field] to wait on. */
    private class Events { var count = 0L }
    private val events = Events()

    override fun field(before: String, ms: Int): String {
        try {
            val end = SystemClock.uptimeMillis() + ms
            while (true) {
                val count = synchronized(events) { events.count }
                val now = focused()?.let(::spot)?.json()?.toString().orEmpty()
                val left = end - SystemClock.uptimeMillis()
                if (now != before || left <= 0) return now
                // A video changes the screen all the time. Without a field there is no hurry.
                Thread.sleep(minOf(left, if (now.isEmpty()) 400L else 120L))
                synchronized(events) { if (events.count == count) (events as Object).wait((end - SystemClock.uptimeMillis()).coerceIn(1, if (now.isNotEmpty()) CURSOR_MS else if (keyboard()) SOON_MS else ms.toLong().coerceAtLeast(1))) }
            }
        } catch (e: Exception) { error("The field can't be read: $e") }
    }

    /** The field with the cursor, on the real screen and with the keyboard up. */
    private fun focused(): AccessibilityNodeInfo? {
        if (!keyboard()) return null
        fun find() = automation.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.refresh() && it.isFocused && it.isVisibleToUser && writes(it) }
        // Android remembers what had the focus until the app says that something else has it. A browser can be seconds late with that, or say
        // nothing while no accessibility service is on. Then it is still the web page as a whole, which stays focused around its fields.
        val field = find() ?: (if (Build.VERSION.SDK_INT >= 34) { automation.clearCache(); find() } else null) ?: return null
        val window = field.window ?: return null
        // In an app that fills only the middle of a wide screen, fields can be somewhere else than they say.
        val inside = Rect().also(window::getBoundsInScreen).contains(bounds(field))
        return field.takeIf { inside && window.displayId == HiddenScreen.REAL && window.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    }

    private fun keyboard() = windows(HiddenScreen.REAL).any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    /** What a field is called. Chrome puts that into the two newer places on Android 16 and later, and leaves the hint empty. */
    private fun called(n: AccessibilityNodeInfo): String {
        val newer = if (Build.VERSION.SDK_INT >= 36) n.labeledByList.map { it.text } + n.supplementalDescription else emptyList()
        return (listOf(n.hintText, n.contentDescription, n.labeledBy?.text, n.text.takeIf { n.isShowingHintText }) + newer).filterNot { it.isNullOrBlank() }.map { it.toString() }.distinct().joinToString(" ")
    }

    private fun content(n: AccessibilityNodeInfo) = if (n.isShowingHintText) "" else n.text?.toString().orEmpty().trim()

    private fun spot(n: AccessibilityNodeInfo): Spot {
        val b = bounds(n)
        val keys = windows(HiddenScreen.REAL).firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { w -> Rect().also(w::getBoundsInScreen).top } ?: 0
        // Its hash code is made of the window and the place in the app that it stands for.
        return Spot(n.packageName?.toString().orEmpty(), n.viewIdResourceName?.substringAfter('/').orEmpty(), called(n), b.left, b.top, b.right, b.bottom, if (n.isPassword) 0 else content(n).length, n.isPassword, n.inputType, n.hashCode(), keys)
    }

    /** What the app made of the text that [fill] put in last. */
    private var made = ""

    override fun fill(spot: String, was: String, text: String): Boolean = try {
        val field = focused()
        val now = field?.let(::content).orEmpty()
        val free = if (was.isEmpty()) now.isEmpty() else now.isNotEmpty() && (now == made || Picks.alike(now, was))
        // An app can say yes and keep nothing.
        field != null && !field.isPassword && Spot.of(spot)?.let { spot(field).same(it) } == true && free && set(field, text) &&
            (1..20).any { Thread.sleep(100); field.refresh() && content(field).isEmpty() == text.isEmpty() }.also { made = content(field) }
    } catch (e: Exception) { error("Typing failed: $e") }

    private fun set(field: AccessibilityNodeInfo, text: String) =
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })

    override fun replace(app: String, was: String, text: String): Int = try {
        // Without this Android gives no list of windows, and only the memory of the screen asked for it before.
        if (follow()) replaced(app, was, text) else 5
    } catch (e: Exception) { error("Typing failed: $e") }

    private fun replaced(app: String, was: String, text: String): Int {
        val end = SystemClock.uptimeMillis() + BACK_MS
        var done = swap(app, was, text)
        // Android leaves out windows that another one covers, and Agent's card has only just let go of the screen.
        while (done >= 3 && SystemClock.uptimeMillis() < end) {
            Thread.sleep(150)
            if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
            done = swap(app, was, text)
        }
        // No text of the user's in the log.
        if (done != 1) Log.i("AgentSuggest", "Not replaced: " + when (done) { 0 -> "the text can't be put in safely"; 2 -> "the app does it itself"; 3 -> "no web page to be seen"; else -> "no field with the cursor holds the text" })
        return done
    }

    /** What Chrome says about a node beyond Android's own fields. */
    private fun extra(n: AccessibilityNodeInfo, name: String) = n.extras.getCharSequence("AccessibilityNodeInfo.$name")?.toString().orEmpty()

    private fun swap(app: String, was: String, text: String): Int {
        var pages = false
        /** All fields that hold [was], and whether they are part of a web page. */
        fun fields(n: AccessibilityNodeInfo, web: Boolean): List<Pair<AccessibilityNodeInfo, Boolean>> {
            val page = web || n.className?.toString() == "android.webkit.WebView"
            if (page) pages = true
            val own = writes(n) && !n.isPassword && n.isVisibleToUser && n.refresh() && was in n.text?.toString().orEmpty()
            return (if (own) listOf(n to page) else emptyList()) + (0 until n.childCount).mapNotNull { n.getChild(it) }.flatMap { fields(it, page) }
        }
        val found = windows(HiddenScreen.REAL).mapNotNull { it.root }.filter { it.packageName?.toString() == app }.flatMap { fields(it, false) }
        // The user selected the text in the field with the cursor. The same words can stand in another one, or in the address bar.
        val (field, web) = found.singleOrNull { it.first.isFocused } ?: (null to false)
        val all = field?.let { Picks.swap(it.text.toString(), was, text) }
        fun same(a: String, b: String) = a.replace(SPACES, " ").trim() == b.replace(SPACES, " ").trim()
        return when {
            field == null -> if (pages) UNSEEN else 3
            !web -> 2
            // Chrome doesn't always show the parts of a field that has bold words, links or pictures, and those would be lost.
            all == null || field.childCount > 0 || !Picks.plainField(field.inputType, extra(field, "chromeRole"), extra(field, "cssDisplay")) -> 0
            else -> {
                val old = field.text.toString()
                if (set(field, all) && (1..20).any { Thread.sleep(100); field.refresh() && same(field.text?.toString().orEmpty(), all) }) 1
                // A page can cut or change what is put in. The user is told to paste, so it has to be as before.
                else { set(field, old); 0 }
            }
        }
    }

    /** [letters] is how much visible text the web page has, or null without one. [view] is where it is on the screen. [less]: a part of it was left out. */
    private class Near { var letters: Int? = null; var view = Rect(); var less = false }

    /** The children of [n], without most of those that are off the screen when there are many. */
    private fun nearby(n: AccessibilityNodeInfo, near: Near): List<AccessibilityNodeInfo> {
        val view = near.view
        val got = HashMap<Int, AccessibilityNodeInfo?>()
        // Without what is inside it, which Android would otherwise fetch as well.
        fun child(i: Int) = got.getOrPut(i) { n.getChild(i, 0) }
        val parts = Nearby.parts(n.childCount) { i ->
            val c = child(i)
            val b = c?.let(::bounds)
            // The browser cuts what is above or below at the edge of the page, so a height can be negative.
            if (c == null || b == null) null else if (c.isVisibleToUser) 0 else if (b.left >= b.right) null else if (b.bottom <= view.top) -1 else if (b.top >= view.bottom) 1 else null
        }
        if (parts == null && got.isNotEmpty()) Log.i("AgentProbe", "A long page doesn't say where its parts are, so all ${n.childCount} are read")
        val all = parts?.mapNotNull(::child) ?: children(n)
        return all.filter { it.isVisibleToUser }.also { if (parts != null || it.size < all.size) near.less = true }
    }

    private val looks = Nearby.Looks()

    /** The page without what is off the screen, or null when there is nothing on it yet and it is worth another look. */
    private fun near(): Node? {
        // Android keeps what it once read, and after scrolling a web page that can still say what was visible before.
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val near = Near()
        val page = read(root(), near)
        val letters = near.letters
        if (letters == null || letters >= FEW_LETTERS) { looks.found(); return page }
        if (looks.again(changes.still(HiddenScreen.REAL))) return null
        // A small page that was read as a whole just has little text.
        if (!near.less) return page
        // A part that is called invisible can still hold visible ones. Slower, but better than missing the page.
        Log.i("AgentProbe", "Hardly any text near the screen, so all of the page is read")
        return read(root())
    }

    private val shell = ShellFunctions()
    // Only the commands that Switch has, whatever the caller sends.
    override fun turn(setting: String, on: Boolean) {
        val switch = Switch.valueOf(setting)
        if (switch == Switch.DARK) dark(on) else run(switch.turn(on))
    }

    override fun state(setting: String): Int = Switch.valueOf(setting).let { s ->
        val said = run(s.read)
        if (s.yes.containsMatchIn(said)) 1 else if (s.no.containsMatchIn(said)) 0 else -1
    }

    /** Like the button in the quick settings. `cmd uimode` would also end the user's schedule for it. */
    private fun dark(on: Boolean) {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "uimode")
        val modes = Class.forName("android.app.IUiModeManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        Class.forName("android.app.IUiModeManager").getMethod("setNightModeActivated", Boolean::class.javaPrimitiveType).invoke(modes, on)
    }

    override fun players(): String = run(listOf("dumpsys", "media_session")).take(MOST_PLAYERS)
    override fun loud(level: Int) { run(listOf("cmd", "media_session", "volume", "--stream", "3", "--set", "$level")) }

    // One command, so that the assistant is never left turned off when this process ends in between. The user's choice stays as it is.
    override fun relink() {
        val done = runCatching { run(listOf("sh", "-c", "cmd voiceinteraction disable true; sleep 1; cmd voiceinteraction disable false; echo linked")) }.getOrDefault("")
        if ("linked" !in done) run(listOf("cmd", "voiceinteraction", "disable", "false"))
    }

    override fun functions() = shell.list()
    override fun call(app: String, id: String, arguments: String) = shell.call(app, id, arguments)

    /** Shizuku also calls this when Agent's process dies, because the service isn't a daemon. */
    override fun destroy() {
        hidden.keys.toList().forEach { runCatching { leave(it) } }
        runCatching { disconnect() }
        exitProcess(0)
    }

    private fun input(display: Int, action: String, vararg values: Int) {
        // Never send a touch meant for a display that has ended.
        check(display == HiddenScreen.REAL || hidden.containsKey(display)) { "The hidden screen has ended" }
        val where = if (display == HiddenScreen.REAL) emptyList() else listOf("-d", "$display")
        run(listOf("input") + where + action + values.map { "$it" })
    }

    private fun run(command: List<String>): String {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        // Reading ends only with the process, so the limit has to run beside it.
        val out = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
        if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
        return out.get(2, TimeUnit.SECONDS)
    }

    /** Starts an app the way its icon does, which brings an existing task forward, or as [another] task beside it. False when the system says no. */
    private fun start(display: Int, component: String, another: Boolean = false): Boolean {
        val out = run(listOf("am", "start", "--display", "$display", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", "-f", if (another) "0x18000000" else "0x10200000", "-n", component))
        return !FAILED.containsMatchIn(out)
    }

    /** A tap on a notification leaves the shade open, on top of what the tap brought. */
    private fun closeShade() { runCatching { run(listOf("cmd", "statusbar", "collapse")) }.onFailure { Log.w("AgentProbe", "The shade couldn't be closed", it) } }

    private fun within(ms: Long, done: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (!done()) {
            if (SystemClock.uptimeMillis() >= end) return false
            Thread.sleep(200)
        }
        return true
    }

    // The system's own interfaces. Apps can't see them, the shell may call them.

    private fun system(type: String, service: Any, name: String, vararg values: Any): Any? {
        val types = values.map { when (it) { is Int -> Int::class.javaPrimitiveType!!; is Boolean -> Boolean::class.javaPrimitiveType!!; else -> it.javaClass } }
        return Class.forName(type).getMethod(name, *types.toTypedArray()).invoke(service, *values)
    }

    /** Asked for directly, because WindowManagerGlobal needs memory that only app processes have. */
    private fun windowManager(name: String, vararg values: Any): Any? {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
        val service = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        return system("android.view.IWindowManager", service, name, *values)
    }

    private fun activityTasks(name: String, vararg values: Any): Any? = system("android.app.IActivityTaskManager",
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!, name, *values)

    /** True when it can't be told, so that nothing happens behind the lock screen. */
    private fun locked(): Boolean = runCatching { windowManager("isKeyguardLocked") as Boolean }
        .getOrElse { Log.w("AgentProbe", "Can't tell whether the phone is locked", it); true }

    private fun fromRecents(task: Int, display: Int) {
        activityTasks("startActivityFromRecents", task, ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle())
    }

    /** To the bottom of the real screen, where the user doesn't see it come. */
    private fun toBack(task: AppTask) { activityTasks("moveRootTaskToDisplayOnTopOrBottom", task.root, HiddenScreen.REAL, false) }

    /** All tasks on all displays, the top one of each display first. */
    private fun tasks(): List<AppTask> = (activityTasks("getAllRootTaskInfos") as List<*>).filterNotNull().flatMap { root ->
        fun field(name: String): Any? = root.javaClass.getField(name).get(root)
        val ids = field("childTaskIds") as IntArray
        val names = field("childTaskNames") as Array<*>
        val top = field("topActivity") as ComponentName?
        ids.indices.map { i ->
            AppTask(ids[i], field("taskId") as Int, field("displayId") as Int, names[i].toString().substringBefore('/'),
                top?.flattenToString().orEmpty(), field("numActivities") as Int, field("visible") as Boolean)
        }
    }

    /** The system only lets a display be made under the name of the package that the process belongs to, which is the shell's. */
    private class Shell(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(2000).setPackageName(SHELL).build()
        override fun getApplicationContext(): Context = this
        override fun createPackageContext(packageName: String, flags: Int): Context = this
    }

    private companion object {
        const val SHELL = "com.android.shell"
        /** The answer goes through Binder, which fails near 1 MB. */
        const val MOST_PLAYERS = 200_000
        const val IME_HIDE = 2
        /** An event can come before the page says so itself. So while there is a field, it is looked at this often anyway. */
        const val CURSOR_MS = 250L
        /** With the keyboard up, a field can get the cursor without any word from its app. */
        const val SOON_MS = 800L
        /** How long an app may take to come back from behind Agent's card. */
        const val BACK_MS = 1_500L
        /** There is a web page, but in none of its fields the cursor stands in that text. A browser can take seconds to show them. */
        const val UNSEEN = 4
        val SPACES = Regex("[\\s\u00a0]+")
        /** Only [field] waits for these. They don't mean that the page has changed. */
        const val FIELD_EVENTS = AccessibilityEvent.TYPE_VIEW_FOCUSED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED
        const val FEW_LETTERS = 20
        /** Makes the hidden screen about 411 dp wide, as on most phones. */
        const val DENSITY = 420
        /**
         * Public (accessibility skips private displays), own content only, supports touch, destroy content on removal,
         * trusted, no touch feedback, own focus, and never takes the focus from the user's screen.
         * Not its own display group: that would go to sleep, and may lock the phone when it ends.
         */
        /** A notification goes away by itself after about 5 seconds. */
        const val POP_UP_MS = 8_000L
        const val FLAGS = 1 or (1 shl 3) or (1 shl 6) or (1 shl 8) or (1 shl 10) or (1 shl 13) or (1 shl 14) or (1 shl 16)
        val COMPONENT = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
        val FAILED = Regex("^(?:Error|Exception)|SecurityException", RegexOption.MULTILINE)
    }
}
