package io.github.andrewhnn.foldsync.recap

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes one Ogg/Opus chunk from the watch and writes it as 16 kHz mono 16-bit little-endian PCM. */
object OpusDecoder {
    const val RATE = 16_000

    fun decodeTo(file: File, out: OutputStream) {
        val ex = MediaExtractor().apply { setDataSource(file.path) }
        val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var pos = 0.0 // resampler phase, in input frames
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let {
                        rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        pos = resample(buf.slice().order(ByteOrder.LITTLE_ENDIAN), channels, rate, pos, out)
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            codec.stop(); codec.release(); ex.release()
        }
    }

    /** Downmixes to mono and picks samples at RATE (nearest neighbour; fine for speech recognition). */
    private fun resample(pcm: ByteBuffer, channels: Int, rate: Int, start: Double, out: OutputStream): Double {
        val shorts = pcm.asShortBuffer()
        val frames = shorts.remaining() / channels
        val step = rate.toDouble() / RATE
        val bytes = ByteBuffer.allocate(((frames / step) + 2).toInt() * 2).order(ByteOrder.LITTLE_ENDIAN)
        var p = start
        while (p < frames) {
            val f = p.toInt()
            var sum = 0
            for (c in 0 until channels) sum += shorts.get(f * channels + c)
            bytes.putShort((sum / channels).toShort())
            p += step
        }
        out.write(bytes.array(), 0, bytes.position())
        return p - frames
    }
}
