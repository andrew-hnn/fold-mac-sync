package io.github.andrewhnn.agent.task

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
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
    private var wrapper: Any? = null

    private val automation: UiAutomation by lazy {
        val type = PathClassLoader("/system/framework/uiautomator.jar", javaClass.classLoader)
            .loadClass("com.android.uiautomator.core.UiAutomationShellWrapper")
        val w = type.getConstructor().newInstance()
        // With the flag, the user's own accessibility services keep running.
        type.getMethod("connect", Int::class.javaPrimitiveType).invoke(w, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        wrapper = w
        (type.getMethod("getUiAutomation").invoke(w) as UiAutomation).apply {
            serviceInfo = serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            }
        }
    }

    // Only a few exception types cross to the app's process, IllegalStateException is one.
    override fun screen(): String = try { read(root()).json().toString() } catch (e: Exception) { error("The screen can't be read: $e") }

    private fun root(): AccessibilityNodeInfo = automation.rootInActiveWindow ?: error("no window")

    private fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)

    private fun read(n: AccessibilityNodeInfo): Node {
        val b = bounds(n)
        return Node(
            app = n.packageName?.toString().orEmpty(),
            text = (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription ?: "").toString(),
            name = n.viewIdResourceName?.substringAfter('/').orEmpty(),
            left = b.left, top = b.top, right = b.right, bottom = b.bottom,
            tappable = n.isClickable, field = n.isEditable, on = n.isChecked || n.isSelected, secret = n.isPassword,
            // In the order they are drawn, so the last one is on top.
            children = children(n).filter { it.isVisibleToUser }.sortedBy { it.drawingOrder }.map(::read),
        )
    }

    private fun children(n: AccessibilityNodeInfo) = (0 until n.childCount).mapNotNull { n.getChild(it) }

    override fun type(x: Int, y: Int, text: String): Boolean = try {
        fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            children(n).firstNotNullOfOrNull(::find) ?: n.takeIf { it.isEditable && !it.isPassword && bounds(it).contains(x, y) }
        val field = find(root())
        field != null && field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }).also {
            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    } catch (e: Exception) { error("Typing failed: $e") }

    override fun tap(x: Int, y: Int) = input("tap", x, y)
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = input("swipe", x1, y1, x2, y2, ms)
    override fun key(code: Int) = input("keyevent", code)

    override fun destroy() {
        runCatching { wrapper?.let { it.javaClass.getMethod("disconnect").invoke(it) } }
        exitProcess(0)
    }

    private fun input(action: String, vararg values: Int) {
        val process = ProcessBuilder(listOf("input", action) + values.map { "$it" }).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}
