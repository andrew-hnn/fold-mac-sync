package io.github.andrewhnn.agent.task

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import dalvik.system.PathClassLoader
import io.github.andrewhnn.agent.IPhoneService
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs in Shizuku's shell process (uid 2000). Needs a public constructor without arguments.
 * It reads through the connection behind the `uiautomator` command. The command itself waits for a still screen,
 * and fails on apps with moving banners.
 */
class PhoneUserService : IPhoneService.Stub() {
    private var disconnect: () -> Unit = {}
    private val ON = Regex("(?:selected|checked|on|đã chọn|đã bật)", RegexOption.IGNORE_CASE)

    private val automation: UiAutomation by lazy {
        (runCatching { direct() }.getOrElse { Log.w("AgentProbe", "Reading the direct way failed", it); wrapped() }).apply {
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
    override fun screen(display: Int): String = try { read(root()).json().toString() } catch (e: Exception) { error("The screen can't be read: $e") }

    private fun root(): AccessibilityNodeInfo = automation.rootInActiveWindow ?: error("no window")

    private fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)

    private fun read(n: AccessibilityNodeInfo): Node {
        val b = bounds(n)
        // Some Compose holders call themselves invisible while the button inside is visible, such as Grab's "Add to Basket".
        val seen = n.isVisibleToUser
        return Node(
            app = n.packageName?.toString().orEmpty(),
            text = if (seen) (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription ?: "").toString() else "",
            name = n.viewIdResourceName?.substringAfter('/').orEmpty(),
            left = b.left, top = b.top, right = b.right, bottom = b.bottom,
            tappable = seen && n.isClickable, field = seen && n.isEditable, on = n.isChecked || n.isSelected || n.stateDescription?.let(ON::matches) == true, secret = seen && n.isPassword,
            // In the order they are drawn, so the last one is on top.
            children = children(n).sortedBy { it.drawingOrder }.map(::read),
        )
    }

    private fun children(n: AccessibilityNodeInfo) = (0 until n.childCount).mapNotNull { n.getChild(it) }

    override fun type(display: Int, x: Int, y: Int, text: String): Boolean = try {
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            children(n).firstNotNullOfOrNull(::find) ?: n.takeIf { it.isEditable && !it.isPassword && bounds(it).contains(x, y) }
        val field = find(root())
        field != null && field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }).also {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    } catch (e: Exception) { error("Typing failed: $e") }

    override fun tap(display: Int, x: Int, y: Int) = input("tap", x, y)
    override fun swipe(display: Int, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = input("swipe", x1, y1, x2, y2, ms)
    override fun key(display: Int, code: Int) = input("keyevent", code)

    override fun hide() = -1
    override fun launch(display: Int, component: String) = IPhoneService.REFUSED
    override fun show(display: Int) = IPhoneService.NOT_MOVED
    override fun leave(display: Int) {}
    override fun changed(display: Int, ms: Int): Int { Thread.sleep(ms.toLong()); return IPhoneService.CHANGED }
    override fun functions() = "[]"
    override fun call(app: String, id: String, arguments: String): String = error("App functions aren't built yet.")

    override fun destroy() {
        runCatching { disconnect() }
        exitProcess(0)
    }

    private fun input(action: String, vararg values: Int) {
        val process = ProcessBuilder(listOf("input", action) + values.map { "$it" }).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}
