package io.github.andrewhnn.foldsync.handoff

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The messages of Android 17's own Handoff (task continuity), as far as Bridge needs them: a companion device says which
 * task it has open, the phone asks for it after a tap on the taskbar, and the device answers with a web address
 * or with the app component to start.
 * A frame is type, sequence and length (big-endian ints) and then a protobuf message with one field set.
 */
internal object ContinuityWire {
    private const val TASKS = 1
    private const val REQUEST = 2
    private const val RESULT = 3
    private const val FRAME_MAX = 4 * 1024 * 1024

    /** The Mac's one open page or app, shown as [pkg]. */
    fun offer(task: Int, pkg: String, now: Long): ByteArray =
        bytes(TASKS, bytes(2, number(1, task.toLong()) + bytes(2, pkg.toByteArray()) + number(3, 1) + number(4, now) + bytes(5, number(1, 1))))

    /** Nothing is open on the Mac. */
    fun nothing(): ByteArray = bytes(TASKS, ByteArray(0))

    fun page(task: Int, url: String): ByteArray =
        bytes(RESULT, number(1, 0) + number(2, task.toLong()) + bytes(3, bytes(2, url.toByteArray())))

    /**
     * [component] is "package/full.ClassName" of an exported activity, [extras] a PersistableBundle as its writeToStream
     * writes it. Never leave the extras out: Android's system process dies of it, which restarts the whole phone.
     */
    fun app(task: Int, component: String, extras: ByteArray): ByteArray {
        require(extras.isNotEmpty())
        return bytes(RESULT, number(1, 0) + number(2, task.toLong()) + bytes(3, bytes(1, component.toByteArray()) + bytes(3, extras)))
    }

    fun failed(task: Int, status: Int): ByteArray = bytes(RESULT, number(1, status.toLong()) + number(2, task.toLong()))

    fun frame(type: Int, sequence: Int, message: ByteArray): ByteArray =
        ByteBuffer.allocate(12 + message.size).putInt(type).putInt(sequence).putInt(message.size).put(message).array()

    /** The next frame's type and message. Throws at the end of the stream or when it makes no sense. */
    fun read(input: DataInputStream): Pair<Int, ByteArray> {
        val type = input.readInt()
        input.readInt()
        val size = input.readInt()
        if (size !in 0..FRAME_MAX) throw IOException("frame of $size bytes")
        return type to ByteArray(size).also(input::readFully)
    }

    /** The task a request asks for, or null when [message] is something else. */
    fun requested(message: ByteArray): Int? = try {
        fields(message).firstOrNull { it.first == REQUEST }?.second?.let { body ->
            (fields(body as ByteArray).firstOrNull { it.first == 1 }?.second as? Long ?: 0L).toInt()
        }
    } catch (_: RuntimeException) {
        null
    }

    /** Field number and value: a Long for numbers, a ByteArray for the rest. */
    private fun fields(message: ByteArray): List<Pair<Int, Any>> {
        val buffer = ByteBuffer.wrap(message)
        val found = mutableListOf<Pair<Int, Any>>()
        while (buffer.hasRemaining()) {
            val tag = varint(buffer)
            val value: Any = when ((tag and 7).toInt()) {
                0 -> varint(buffer)
                1 -> ByteArray(8).also { buffer.get(it) }
                2 -> {
                    val size = varint(buffer)
                    require(size in 0..buffer.remaining())
                    ByteArray(size.toInt()).also { buffer.get(it) }
                }
                5 -> ByteArray(4).also { buffer.get(it) }
                else -> throw IllegalArgumentException("wire type")
            }
            found += (tag ushr 3).toInt() to value
        }
        return found
    }

    private fun varint(buffer: ByteBuffer): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            val b = buffer.get().toInt()
            value = value or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return value
        }
        throw IllegalArgumentException("varint")
    }

    private fun number(field: Int, value: Long): ByteArray = write((field shl 3).toLong()) + write(value)

    private fun bytes(field: Int, value: ByteArray): ByteArray = write((field shl 3 or 2).toLong()) + write(value.size.toLong()) + value

    private fun write(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest and 0x7fL.inv() != 0L) {
            out.write((rest and 0x7f or 0x80).toInt())
            rest = rest ushr 7
        }
        out.write(rest.toInt())
        return out.toByteArray()
    }
}
