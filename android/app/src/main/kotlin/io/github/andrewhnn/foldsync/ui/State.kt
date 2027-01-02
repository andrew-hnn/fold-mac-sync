package io.github.andrewhnn.foldsync.ui

import androidx.compose.runtime.Immutable
import io.github.andrewhnn.foldsync.pods.NoiseMode

/*
 * What the pages show and what they can ask for. Nothing in here, nor in the pages, is Android's own, so the pages can also be
 * drawn without a phone. MainActivity fills it in, every few seconds anew. @Immutable makes Compose compare the values, so only
 * what changed is drawn again.
 */

enum class Tab(val label: String) { WATCH("Watch"), HEADPHONES("Headphones"), DEVICE("Device"), CONFIG("Config") }

/** How a thing is doing, which decides its colour. */
enum class Tone { GOOD, WAITING, OFF }

@Immutable data class Bridge(
    val watch: Watch = Watch(),
    val headphones: Headphones = Headphones(),
    val device: Device = Device(),
    val config: Config = Config(),
    /** The watch's battery is to be shown in Google's widget. Apart from [watch], which only the watch fills. */
    val watchWidget: Boolean = false,
    /** Why it can't be. */
    val watchProblem: String? = null,
)

@Immutable data class Watch(
    val link: Link = Link.LOOKING,
    val name: String? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
    /** Bridge on the watch runs, and knows a Mac. */
    val running: Boolean = false,
    val paired: Boolean = false,
    /** The Mac is asking the watch to unlock it. */
    val asking: Boolean = false,
    /** The watch has an open line to the unlocked Mac. */
    val canLock: Boolean = false,
) {
    /** NO_BRIDGE: a watch is there, and Bridge on it doesn't answer. */
    enum class Link { LOOKING, NO_WATCH, NO_BRIDGE, READY }
}

@Immutable data class Headphones(
    /** AirPods are paired with this phone. */
    val hasPods: Boolean = false,
    val enabled: Boolean = true,
    val pods: Pods? = null,
    /** Other headphones that are connected now. */
    val others: List<Other> = emptyList(),
    val earPause: Boolean = true,
    val soundToPhone: Boolean = true,
    val widget: Boolean = true,
    val page: Boolean = true,
    /** Why the phone's own screens don't get the battery. */
    val problem: String? = null,
) {
    @Immutable data class Pods(
        val name: String,
        val status: String,
        /** Noise control can be set. */
        val ready: Boolean = false,
        val battery: Int? = null,
        val charging: Boolean = false,
        val worn: Boolean? = null,
        /** The mode that is on, or the one just asked for. */
        val mode: NoiseMode? = null,
    )
    @Immutable data class Other(val name: String, val battery: Int? = null)
}

/** The Mac on the other side. */
@Immutable data class Device(
    val paired: Boolean = false,
    val name: String = "Mac",
    val status: String = "",
    val tone: Tone = Tone.OFF,
    val last: String? = null,
    /** What the Mac has open that can go on here. */
    val handoff: String? = null,
    val screen: Boolean = false,
    val casting: String? = null,
    val connecting: String? = null,
    val clipboard: Line = Line(),
    val notifications: Line = Line(),
    val calls: Line = Line(),
) {
    val connected get() = tone == Tone.GOOD
}

@Immutable data class Line(val text: String = "", val tone: Tone = Tone.OFF)

@Immutable data class Config(
    val bluetooth: Boolean = true,
    val paired: Boolean = false,
    val syncing: Boolean = false,
    val shizuku: Shizuku = Shizuku(),
    val listener: Boolean = false,
    val battery: Boolean = false,
    /** Names of the call permissions that are missing. */
    val callsMissing: List<String> = emptyList(),
    val notices: List<Notice> = emptyList(),
    val mirror: Boolean = true,
    val apps: List<App> = emptyList(),
    val pointers: List<String> = emptyList(),
    val pointer: Int = 0,
    val canPin: Boolean = false,
    /** The Mac's page in the taskbar. Null when this Android has no Handoff of its own. */
    val taskbar: Boolean? = null,
    /** Why it can't show there. */
    val taskbarProblem: String? = null,
    val tiles: Boolean = true,
) {
    @Immutable data class Shizuku(val text: String = "", val tone: Tone = Tone.OFF, val on: Boolean = false, val canSwitch: Boolean = false, val ask: Boolean = false)
    /** One kind of Bridge's own notifications. [waiting]: to be hidden, and still there because Shizuku doesn't run. */
    @Immutable data class Notice(val id: String, val label: String, val about: String, val shown: Boolean, val waiting: Boolean = false)
    @Immutable data class App(val id: String, val label: String, val on: Boolean, /** Tells two with the same name apart. */ val about: String? = null)
}

interface BridgeActions {
    fun noise(mode: NoiseMode)
    fun pods(on: Boolean)
    fun earPause(on: Boolean)
    fun soundToPhone(on: Boolean)
    fun widget(on: Boolean)
    fun page(on: Boolean)
    fun bluetoothSettings()

    fun lockMac()
    fun lookForWatch()
    fun watchWidget(on: Boolean)

    fun pair()
    fun sendClipboard()
    fun useAsDisplay()
    fun mirrorScreen()
    fun stopScreen()
    fun airPlay()
    fun stopAirPlay()
    fun continueFromMac()

    fun allowBluetooth()
    fun sync(on: Boolean)
    fun clipboard(on: Boolean)
    fun allowShizuku()
    fun listenerSettings()
    fun batterySettings()
    fun allowCalls()
    fun notice(id: String, show: Boolean)
    fun mirror(on: Boolean)
    fun mirrorApp(id: String, on: Boolean)
    fun pointer(index: Int)
    fun airPlayTile()
    fun displayTile()
    fun pinHandoff()
    fun taskbar(on: Boolean)
    fun copyKey()
}
