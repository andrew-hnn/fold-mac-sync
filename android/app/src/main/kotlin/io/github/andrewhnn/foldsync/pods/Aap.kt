package io.github.andrewhnn.foldsync.pods

/** Noise control, by the value the AirPods use for it. */
enum class NoiseMode(val wire: Int, val label: String) {
    OFF(1, "Off"),
    CANCELLATION(2, "Noise cancellation"),
    TRANSPARENCY(3, "Transparency");

    companion object {
        fun of(wire: Int): NoiseMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** What the AirPods told us. */
sealed interface PodsEvent {
    data class Battery(val level: Int, val charging: Boolean) : PodsEvent
    data class Worn(val worn: Boolean) : PodsEvent
    data class Mode(val mode: NoiseMode) : PodsEvent
    data class Model(val number: String) : PodsEvent
}

/**
 * The AirPods' control protocol over L2CAP, as far as the AirPods Max need it. Layout from the LibrePods protocol
 * notes, checked against AirPods Max on 2 Jan 2027. A frame is `04 00 04 00`, a little-endian 16-bit opcode and a body:
 *  - 04 battery: count, then per part: part, 01, percent, status (1 charging, 2 not), 01. The headphones are part 01.
 *  - 06 ear detection: one byte per side, 0 on the head. AirPods Max send 00 00 on and 01 01 off, with 01 00 between.
 *  - 09 setting: id, value, three more bytes. Noise control is id 0D, both ways.
 *  - 1D information: text fields separated by zero bytes, with the model number (A2096) among them.
 */
object Aap {
    const val PSM = 0x1001
    const val SERVICE_UUID = "74ec2172-0bad-4d01-8f77-997b2be0722a"

    /** AirPods Max (Lightning, USB-C, second generation). */
    private val MAX_MODELS = setOf("A2096", "A3184", "A3454")
    fun isMax(model: String): Boolean = model in MAX_MODELS

    /** Opens the conversation; the AirPods ignore everything before it. */
    val HANDSHAKE: ByteArray = bytes(0, 0, 4, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    /** Asks for battery, ear and setting changes. With FE as the third byte the AirPods Max send no battery. */
    val SUBSCRIBE: ByteArray = bytes(4, 0, 4, 0, 0x0F, 0, 0xFF, 0xFF, 0xFF, 0xFF)

    fun setMode(mode: NoiseMode): ByteArray = bytes(4, 0, 4, 0, 9, 0, ID_NOISE, mode.wire, 0, 0, 0)

    private const val ID_NOISE = 0x0D
    private const val PART_SINGLE = 1
    private const val STATUS_CHARGING = 1
    private const val STATUS_ABSENT = 4
    private const val HEAD = 6
    private val MODEL = Regex("A\\d{4}")

    /** Everything understood in [data], which one read returned: usually one frame, sometimes several. */
    fun parse(data: ByteArray): List<PodsEvent> {
        val out = ArrayList<PodsEvent>()
        var at = 0
        while (isHeader(data, at)) {
            fun u(i: Int) = data[at + i].toInt() and 0xFF
            fun has(n: Int) = data.size - at >= n
            val length = when (u(4) or (u(5) shl 8)) {
                0x04 -> {
                    if (!has(HEAD + 1)) return out
                    val n = HEAD + 1 + 5 * u(HEAD)
                    if (!has(n)) return out
                    for (i in HEAD + 1 until n step 5) {
                        val level = u(i + 2)
                        if (u(i) == PART_SINGLE && level <= 100 && u(i + 3) != STATUS_ABSENT) {
                            out += PodsEvent.Battery(level, u(i + 3) == STATUS_CHARGING)
                        }
                    }
                    n
                }
                0x06 -> {
                    if (!has(HEAD + 2)) return out
                    out += PodsEvent.Worn(u(HEAD) == 0 && u(HEAD + 1) == 0)
                    HEAD + 2
                }
                0x09 -> {
                    if (!has(HEAD + 5)) return out
                    if (u(HEAD) == ID_NOISE) NoiseMode.of(u(HEAD + 1))?.let { out += PodsEvent.Mode(it) }
                    HEAD + 5
                }
                0x1D -> {
                    val fields = String(data, at + HEAD, data.size - at - HEAD, Charsets.ISO_8859_1).split('\u0000')
                    fields.firstOrNull { MODEL.matches(it) }?.let { out += PodsEvent.Model(it) }
                    return out
                }
                // Other frames don't say how long they are, so what follows in this read can't be found.
                else -> return out
            }
            at += length
        }
        return out
    }

    private fun isHeader(d: ByteArray, at: Int) =
        d.size - at >= HEAD && d[at] == 4.toByte() && d[at + 1] == 0.toByte() &&
            d[at + 2] == 4.toByte() && d[at + 3] == 0.toByte()

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
}
