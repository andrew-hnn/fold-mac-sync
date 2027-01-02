package io.github.andrewhnn.foldsync.shizuku

import android.content.ComponentName
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.andrewhnn.foldsync.handoff.ContinuityWire
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Shell side of the Mac in Android's own Handoff. Android takes tasks only from companion devices, over a link that a system
 * app attaches. The shell user may do that too, so this registers a companion device for the Mac and attaches one end of a
 * local socket pair as its link. The link never leaves the phone: what it carries comes over Bridge's encrypted connection.
 *
 * All state belongs to [worker]. Logs outcomes only, never addresses, and drops what the phone offers.
 */
class ContinuityShell {
    private companion object {
        const val TAG = "FoldSyncContinuity"
        const val SHELL = "com.android.shell"
        /** Locally administered, so no real device has it. Tells our companion device from others. */
        const val ADDRESS = "02:00:00:00:00:77"
        /** What Handoff was before Bridge, "on" or "off", with [DONE] once Bridge turned it on. Exists while Bridge's set-up does. */
        val MARKER = File("/data/local/tmp/foldsync-handoff-before")
        const val DONE = " done"
        /** Android's side of a new link isn't ready at once. */
        const val SETTLE_MS = 1_500L
        /** A page that was just opened stays away this long. */
        const val REST_MS = 25_000L
        /** FAILURE_OTHER_INTERNAL_ERROR of Android's result codes. */
        const val NO_PAGE = 6
        const val TRANSPORT_DEFAULT = 0
        /** No encryption of its own. Fine for a link that stays inside the phone. */
        const val TRANSPORT_RAW = 1
    }

    private class Link(val device: Int, val user: Int, val end: ParcelFileDescriptor, val type: Int) {
        private val out = FileOutputStream(end.fileDescriptor)
        private var sequence = 1

        fun send(message: ByteArray) {
            out.write(ContinuityWire.frame(type, sequence++, message))
            out.flush()
        }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "continuity").apply { isDaemon = true } }
    private var link: Link? = null
    private var shown: Int? = null
    /** The message that showed [shown]. */
    private var offered: ByteArray? = null
    private var callback: IContinuityCallback? = null
    private var opened: Int? = null
    private var openedAt = 0L

    fun offer(user: Int, task: Int, pkg: String, callback: IContinuityCallback) = later("offer") {
        this.callback = callback
        if (opened == task && SystemClock.elapsedRealtime() - openedAt < REST_MS) return@later
        val l = link ?: attach(user).also { link = it }
        val message = ContinuityWire.offer(task, pkg, System.currentTimeMillis())
        l.send(message)
        offered = message
        if (shown != task) Log.i(TAG, "offered")
        shown = task
    }

    /** An app's [component] or a page's [url], never both: Android would open both when the app was already running. */
    fun answer(task: Int, url: String?, component: String?) = later("answer") {
        val l = link ?: return@later
        // Never a page or an app for a task that Android doesn't list (any more): its system process dies of that too, when
        // its list is gone. So only for the one shown, which is offered again right before, in case Android dropped it.
        val listed = offered.takeIf { shown == task }
        val app = component?.takeIf { ComponentName.unflattenFromString(it) != null }
        val found = listed != null && (app != null || url != null)
        if (found) l.send(listed!!)
        l.send(
            when {
                !found -> ContinuityWire.failed(task, NO_PAGE)
                app != null -> ContinuityWire.app(task, app, noExtras())
                else -> ContinuityWire.page(task, url!!)
            },
        )
        // Android takes a task off its list once it was handed over.
        if (found) {
            shown = null
            opened = task
            openedAt = SystemClock.elapsedRealtime()
        }
        Log.i(TAG, if (found) "handed over" else "nothing to hand over")
    }

    private fun noExtras() = ByteArrayOutputStream().also { PersistableBundle().writeToStream(it) }.toByteArray()

    fun clear() = later("clear") {
        if (shown == null) return@later
        shown = null
        link?.send(ContinuityWire.nothing())
    }

    fun undo(user: Int): String = worker.submit<String> {
        try {
            drop()
            opened = null
            if (sdk() && MARKER.exists()) {
                device(user)?.let { sh("cmd", "companiondevice", "disassociate", "$user", SHELL, ADDRESS) }
                val before = MARKER.readText().removeSuffix(DONE)
                // Without DONE, a set-up after a half finished undo turns Handoff on again.
                MARKER.writeText(before)
                if (before == "off") setHandoff(user, false)
                MARKER.delete()
            }
            "ok"
        } catch (t: Throwable) {
            "error ${cause(t).javaClass.simpleName}"
        }.also { Log.i(TAG, "undo: $it") }
    }.get()

    private fun later(what: String, block: () -> Unit) {
        worker.execute {
            try {
                block()
            } catch (t: Throwable) {
                Log.w(TAG, "$what failed: ${cause(t)}")
                runCatching { drop() }
            }
        }
    }

    /** Handoff came with Android 17. */
    private fun sdk() = android.os.Build.VERSION.SDK_INT >= 37

    private fun attach(user: Int): Link {
        if (!sdk()) throw UnsupportedOperationException("needs Android 17")
        // Only once, so that turning Handoff off in Android's settings later stays the user's choice.
        if (!MARKER.exists()) MARKER.writeText(if (handoffOn(user)) "on" else "off")
        val before = MARKER.readText()
        if (!before.endsWith(DONE)) {
            setHandoff(user, true)
            MARKER.writeText(before + DONE)
        }
        val device = device(user) ?: run {
            sh("cmd", "companiondevice", "associate", "$user", SHELL, ADDRESS)
            device(user) ?: throw IOException("no companion device")
        }
        val constants = Class.forName("android.companion.CompanionDeviceManager")
        val type = constants.getField("MESSAGE_ONEWAY_TASK_CONTINUITY").getInt(null)
        call("enableSystemDataSync", device, constants.getField("FLAG_TASK_CONTINUITY").getInt(null))
        val (ours, theirs) = ParcelFileDescriptor.createSocketPair()
        val link = Link(device, user, ours, type)
        try {
            try {
                call("overrideTransportType", TRANSPORT_RAW)
                call("attachSystemDataTransport", SHELL, user, device, theirs)
            } finally {
                // It counts for every companion device, so it goes back at once.
                call("overrideTransportType", TRANSPORT_DEFAULT)
                theirs.close()
            }
        } catch (t: Throwable) {
            ours.close()
            throw t
        }
        Thread({ listen(link) }, "continuity-reader").apply { isDaemon = true }.start()
        Thread.sleep(SETTLE_MS)
        return link
    }

    private fun listen(link: Link) {
        try {
            val input = DataInputStream(FileInputStream(link.end.fileDescriptor).buffered())
            while (true) {
                val (type, message) = ContinuityWire.read(input)
                val task = (if (type == link.type) ContinuityWire.requested(message) else null) ?: continue
                later("request") { if (this.link === link && task == shown) callback?.onRequested(task) }
            }
        } catch (_: IOException) {
        }
        later("end") { if (this.link === link) { Log.i(TAG, "link ended"); drop() } }
    }

    private fun drop() {
        val l = link ?: return
        link = null
        shown = null
        runCatching { call("detachSystemDataTransport", SHELL, l.user, l.device) }
        // Closing alone doesn't wake the reader.
        runCatching { Os.shutdown(l.end.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { l.end.close() }
    }

    private val manager: Any by lazy {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "companiondevice") as IBinder
        Class.forName("android.companion.ICompanionDeviceManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    private fun call(name: String, vararg args: Any): Any? {
        val method = manager.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: throw NoSuchMethodException(name)
        return method.invoke(manager, *args)
    }

    /** The id of the Mac's companion device, if it is there. */
    private fun device(user: Int): Int? = (call("getAssociations", SHELL, user) as List<*>).firstOrNull { a ->
        a!!.javaClass.getMethod("getDeviceMacAddress").invoke(a)?.toString().equals(ADDRESS, ignoreCase = true)
    }?.let { it.javaClass.getMethod("getId").invoke(it) as Int }

    private fun handoffOn(user: Int): Boolean {
        val states = sh("cmd", "task_continuity", "handoff", "list-controller-states")
        val state = Regex("""^\s*User $user: (\w+)""", RegexOption.MULTILINE).find(states)?.groupValues?.get(1)
        return when (state) { "enabled" -> true; "disabled" -> false; else -> throw IOException("unknown Handoff state") }
    }

    private fun setHandoff(user: Int, on: Boolean) {
        sh("cmd", "task_continuity", "handoff", if (on) "enable-handoff" else "disable-handoff", "$user")
    }

    private fun cause(t: Throwable): Throwable = when (t) {
        is InvocationTargetException -> t.targetException
        else -> t
    }

    private fun sh(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        // These say little, so they can end before anything is read.
        if (!p.waitFor(5, TimeUnit.SECONDS)) { p.destroyForcibly(); throw IOException("${cmd[1]} ${cmd[2]} timed out") }
        if (p.exitValue() != 0) throw IOException("${cmd[1]} ${cmd[2]} exited ${p.exitValue()}")
        return p.inputStream.bufferedReader().readText()
    }
}
