package io.github.andrewhnn.foldsync.shizuku

/**
 * Pure save / silence / restore logic for the Fold's voice-call volume while call audio streams to the Mac
 * ([CallVolumeGuard] supplies the Android side through [CallVolumeOps]). No Android types, so it is JVM-tested.
 *
 * Silence order: voice-call index 0 (each path until the read-back is 0), else mute (ADJUST_MUTE), else the
 * stream's minimum index. The original state is persisted before anything changes, and a state that is already
 * persisted (a second session for the same call, or a crash) is kept, so the restore always goes back to the
 * value from before the first change.
 */
internal data class SavedCallVolume(
    /** Voice-call index before we changed it. */
    val index: Int,
    /** Voice-call stream was muted before we changed it. */
    val muted: Boolean,
    /** Output device the call was routed to (AudioDeviceInfo.TYPE_*), or -1 unknown. */
    val deviceType: Int = -1,
    val deviceAddress: String = "",
    /** What silenced it: "pending", "zero:<path>", "mute:<path>", "min:<path>", "none". */
    val applied: String = "pending",
) {
    fun encode(): String = listOf(
        "v=1",
        "index=$index",
        "muted=$muted",
        "deviceType=$deviceType",
        "deviceAddress=${deviceAddress.replace('\n', ' ')}",
        "applied=${applied.replace('\n', ' ')}",
    ).joinToString("\n", postfix = "\n")

    companion object {
        fun decode(s: String?): SavedCallVolume? {
            if (s.isNullOrBlank()) return null
            val m = s.lineSequence().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1)
            }.toMap()
            if (m["v"] != "1") return null
            val index = m["index"]?.trim()?.toIntOrNull() ?: return null
            if (index < 0) return null
            val muted = when (m["muted"]?.trim()) { "true" -> true; "false" -> false; else -> return null }
            return SavedCallVolume(
                index = index,
                muted = muted,
                deviceType = m["deviceType"]?.trim()?.toIntOrNull() ?: -1,
                deviceAddress = m["deviceAddress"].orEmpty(),
                applied = m["applied"]?.takeIf { it.isNotBlank() } ?: "pending",
            )
        }
    }
}

/** One way of doing something (setting an index, muting ...), named for the log. */
internal class VolumeAttempt(val name: String, val run: () -> Unit)

/** The Android side. Every method may throw; the logic catches. */
internal interface CallVolumeOps {
    /** Current voice-call index (0 when muted), null if unknown. */
    fun index(): Int?
    fun minIndex(): Int
    fun isMuted(): Boolean
    fun inCall(): Boolean
    /** Output device of the call now: type to address, or null. */
    fun routedDevice(): Pair<Int, String>?
    /** Ways to set the voice-call index of the current route to [index], tried in order. */
    fun setIndexAttempts(index: Int): List<VolumeAttempt>
    fun muteAttempts(): List<VolumeAttempt>
    fun unmuteAttempts(): List<VolumeAttempt>
    /** Sets the voice-call index of one device (for restoring once the call has moved off it). False if unsupported. */
    fun setDeviceIndex(type: Int, address: String, index: Int): Boolean
    /** Voice-call index of one device, null if unknown. */
    fun deviceIndex(type: Int, address: String): Int?
}

internal object CallVolumeLogic {

    class Result(val ok: Boolean, val method: String, val log: List<String>)

    /**
     * Saves the state (through [persist], before any change; [existing] wins over the live values) and silences
     * the voice-call stream. Returns the state as persisted at the end, with how it was silenced.
     */
    fun silence(ops: CallVolumeOps, existing: SavedCallVolume?, persist: (SavedCallVolume?) -> Unit): Pair<SavedCallVolume?, Result> {
        val log = ArrayList<String>()
        val base = existing ?: run {
            val idx = safe(log, "read index") { ops.index() }
                ?: return null to Result(false, "none", log + "current index unknown, not touching the volume")
            val muted = safe(log, "read mute") { ops.isMuted() } ?: false
            val dev = safe(log, "routed device") { ops.routedDevice() }
            SavedCallVolume(idx, muted, dev?.first ?: -1, dev?.second.orEmpty())
        }
        if (existing != null) log += "keeping saved state from before (index=${existing.index} muted=${existing.muted})"
        else log += "saved index=${base.index} muted=${base.muted} deviceType=${base.deviceType}"
        persist(base.copy(applied = "pending"))

        var method = "none"
        val zero = firstThatReaches(ops, ops.setIndexAttempts(0), log) { ops.index() == 0 }
        if (zero != null) {
            method = "zero:$zero"
        } else {
            val mute = firstThatReaches(ops, ops.muteAttempts(), log) { ops.isMuted() }
            if (mute != null) {
                method = "mute:$mute"
            } else {
                val min = safe(log, "min index") { ops.minIndex() }
                if (min != null) {
                    val m = firstThatReaches(ops, ops.setIndexAttempts(min), log) { ops.index() == min }
                    if (m != null) method = "min:$m"
                }
            }
        }
        val after = safe(log, "read index") { ops.index() }
        log += "silence -> $method (index now ${after ?: "?"})"
        val saved = base.copy(applied = method)
        persist(saved)
        return saved to Result(method != "none", method, log)
    }

    /** Puts [saved] back. The caller clears the persisted state afterwards. */
    fun restore(ops: CallVolumeOps, saved: SavedCallVolume): Result {
        val log = ArrayList<String>()
        var ok = true
        val steps = ArrayList<String>()

        if (saved.muted) {
            // It was muted before: leave the index alone (setting one unmutes) and make sure it is muted again.
            if (safe(log, "read mute") { ops.isMuted() } != true) {
                val m = firstThatReaches(ops, ops.muteAttempts(), log) { ops.isMuted() }
                steps += "remute:${m ?: "failed"}"
                if (m == null) ok = false
            }
            return Result(ok, steps.joinToString(",").ifEmpty { "nothing to do" }, log + "restore (was muted) -> ${steps.ifEmpty { listOf("ok") }}")
        }

        if (safe(log, "read mute") { ops.isMuted() } == true) {
            val u = firstThatReaches(ops, ops.unmuteAttempts(), log) { !ops.isMuted() }
            steps += "unmute:${u ?: "failed"}"
            if (u == null) ok = false
        }

        val inCall = safe(log, "in call") { ops.inCall() } ?: false
        val target = saved.index
        val viaDevice = !inCall && saved.deviceType >= 0 &&
            (safe(log, "set device index") { ops.setDeviceIndex(saved.deviceType, saved.deviceAddress, target) } == true) &&
            (safe(log, "read device index") { ops.deviceIndex(saved.deviceType, saved.deviceAddress) } == target)
        if (viaDevice) {
            steps += "device"
        } else {
            val s = firstThatReaches(ops, ops.setIndexAttempts(target), log) { ops.index() == target }
            steps += "index:${s ?: "failed"}"
            if (s == null) ok = false
        }
        log += "restore index=$target inCall=$inCall -> ${steps.joinToString(",")}"
        return Result(ok, steps.joinToString(","), log)
    }

    private fun firstThatReaches(ops: CallVolumeOps, attempts: List<VolumeAttempt>, log: MutableList<String>, done: () -> Boolean): String? {
        for (a in attempts) {
            val err = try { a.run(); null } catch (t: Throwable) { describe(t) }
            val reached = try { done() } catch (t: Throwable) { false }
            log += "  ${a.name}: ${err ?: "called"} -> ${if (reached) "reached" else "index=${runCatching { ops.index() }.getOrNull() ?: "?"} muted=${runCatching { ops.isMuted() }.getOrNull() ?: "?"}"}"
            if (reached) return a.name
        }
        return null
    }

    private inline fun <T> safe(log: MutableList<String>, what: String, f: () -> T?): T? = try {
        f()
    } catch (t: Throwable) {
        log += "$what failed: ${describe(t)}"
        null
    }

    fun describe(t: Throwable): String {
        val c = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return "${c.javaClass.simpleName}: ${c.message}"
    }
}
