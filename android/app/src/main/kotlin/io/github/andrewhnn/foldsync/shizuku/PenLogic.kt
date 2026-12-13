package io.github.andrewhnn.foldsync.shizuku

/**
 * Pure parts of S Pen hover tracking ([PenHoverShell]): finding the pen digitizer in `getevent -p`
 * output, turning its raw evdev stream into hover states, and mapping raw axes to display 0 pixels.
 * No Android types, for unit tests.
 */
object PenLogic {
    const val EV_SYN = 0x00
    const val EV_KEY = 0x01
    const val EV_ABS = 0x03
    const val SYN_REPORT = 0x00
    const val ABS_X = 0x00
    const val ABS_Y = 0x01
    const val ABS_MT_POSITION_X = 0x35
    const val ABS_MT_POSITION_Y = 0x36
    const val BTN_TOOL_PEN = 0x140
    const val BTN_TOOL_RUBBER = 0x141
    const val BTN_TOUCH = 0x14a

    data class Range(val min: Int, val max: Int) {
        val span: Int get() = max - min
    }

    data class Device(
        val path: String,
        val name: String,
        val keys: Set<Int>,
        val abs: Map<Int, Range>,
        val direct: Boolean,
    ) {
        /** The position axes it reports: ABS_X/ABS_Y, else the multitouch pair. */
        val axes: Pair<Int, Int>?
            get() = when {
                abs.hasAxis(ABS_X) && abs.hasAxis(ABS_Y) -> ABS_X to ABS_Y
                abs.hasAxis(ABS_MT_POSITION_X) && abs.hasAxis(ABS_MT_POSITION_Y) -> ABS_MT_POSITION_X to ABS_MT_POSITION_Y
                else -> null
            }

        private fun Map<Int, Range>.hasAxis(code: Int) = (this[code]?.span ?: 0) > 0
    }

    private val addDevice = Regex("""^add device \d+:\s*(\S+)""")
    private val nameLine = Regex("""^\s*name:\s*"(.*)"""")
    private val absLine = Regex("""([0-9a-fA-F]{4})\s*:\s*value\s+-?\d+,\s*min\s+(-?\d+),\s*max\s+(-?\d+)""")
    private val sectionLine = Regex("""^\s*([A-Z]+)\s+\(([0-9a-fA-F]{4})\):(.*)$""")
    private val hexCode = Regex("""\b[0-9a-fA-F]{4}\b""")

    /** Devices in `getevent -p` output (hex codes, as printed without -l). */
    fun parseDevices(text: String): List<Device> {
        val out = ArrayList<Device>()
        var path: String? = null
        var name = ""
        var keys = HashSet<Int>()
        var abs = HashMap<Int, Range>()
        var direct = false
        var section = ""

        fun flush() {
            path?.let { out += Device(it, name, keys, abs, direct) }
            path = null; name = ""; keys = HashSet(); abs = HashMap(); direct = false; section = ""
        }

        for (line in text.lineSequence()) {
            val added = addDevice.find(line)
            if (added != null) {
                flush()
                path = added.groupValues[1]
                continue
            }
            if (path == null) continue
            val named = nameLine.find(line)
            if (named != null) {
                name = named.groupValues[1]
                section = ""
                continue
            }
            if (line.contains("INPUT_PROP_DIRECT")) {
                direct = true
                continue
            }
            val trimmed = line.trim()
            if (trimmed == "input props:" || trimmed == "events:") {
                section = ""
                continue
            }
            val head = sectionLine.find(line)
            val rest = if (head != null) {
                section = head.groupValues[1]
                head.groupValues[3]
            } else {
                line
            }
            when (section) {
                "KEY" -> hexCode.findAll(rest).forEach { keys += it.value.toInt(16) }
                "ABS" -> absLine.find(rest)?.let {
                    abs[it.groupValues[1].toInt(16)] = Range(it.groupValues[2].toInt(), it.groupValues[3].toInt())
                }
            }
        }
        flush()
        return out
    }

    /** The on-screen pen digitizer: direct, reports BTN_TOOL_PEN and a position. Null if none. */
    fun pickPen(devices: List<Device>): Device? =
        devices.filter { BTN_TOOL_PEN in it.keys && it.axes != null }
            .sortedByDescending { (if (it.direct) 2 else 0) + (if (it.name.contains("pen", ignoreCase = true)) 1 else 0) }
            .firstOrNull()

    /** One pen frame, emitted on SYN_REPORT. [hovering] = in range and not touching. */
    data class Frame(val rawX: Int, val rawY: Int, val hovering: Boolean)

    /** Folds evdev events into [Frame]s. Not thread-safe; one reader. */
    class Tracker(private val xCode: Int, private val yCode: Int) {
        private var x = 0
        private var y = 0
        private var inRange = false
        private var touching = false
        private var dirty = false

        /** Returns a frame on SYN_REPORT if anything changed since the last one. */
        fun feed(type: Int, code: Int, value: Int): Frame? {
            when (type) {
                EV_ABS -> when (code) {
                    xCode -> { x = value; dirty = true }
                    yCode -> { y = value; dirty = true }
                }
                EV_KEY -> when (code) {
                    BTN_TOOL_PEN, BTN_TOOL_RUBBER -> { inRange = value != 0; dirty = true }
                    BTN_TOUCH -> { touching = value != 0; dirty = true }
                }
                EV_SYN -> if (code == SYN_REPORT && dirty) {
                    dirty = false
                    return Frame(x, y, inRange && !touching)
                }
            }
            return null
        }
    }

    /**
     * Raw ([rawX], [rawY]) to display 0 pixels at [rotation] (Surface.ROTATION_*), whose logical size
     * (rotation applied) is [w] x [h]. The digitizer is assumed to follow the panel's natural orientation;
     * if its axis ranges match the natural size better with X and Y swapped, they are swapped.
     */
    fun toDisplay(rawX: Int, rawY: Int, xr: Range, yr: Range, rotation: Int, w: Int, h: Int): Pair<Float, Float> {
        val odd = rotation == 1 || rotation == 3
        val natW = if (odd) h else w
        val natH = if (odd) w else h
        var nx = norm(rawX, xr)
        var ny = norm(rawY, yr)
        if (xr.span > 0 && yr.span > 0 && natW > 0 && natH > 0) {
            val raw = xr.span.toDouble() / yr.span
            val nat = natW.toDouble() / natH
            if (kotlin.math.abs(raw - 1 / nat) < kotlin.math.abs(raw - nat)) { val t = nx; nx = ny; ny = t }
        }
        val px = nx * natW
        val py = ny * natH
        return when (rotation) {
            1 -> py to (natW - px)
            2 -> (natW - px) to (natH - py)
            3 -> (natH - py) to px
            else -> px to py
        }
    }

    private fun norm(v: Int, r: Range): Float =
        if (r.span <= 0) 0f else ((v - r.min).toFloat() / r.span).coerceIn(0f, 1f)
}
