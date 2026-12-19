package io.github.andrewhnn.models.speech

import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.*

internal class LogMel {
    companion object {
        const val SAMPLES = 480000
        const val BINS = 128
        const val FRAMES = 3000
        private const val N = 400
        private const val HOP = 160
    }

    private val cosTable = DoubleArray(N) { cos(2 * PI * it / N) }
    private val sinTable = DoubleArray(N) { -sin(2 * PI * it / N) }
    private val hann = DoubleArray(N) { (1 - cosTable[it]) / 2 }
    private val input = DoubleArray(N)
    private val re = DoubleArray(N)
    private val im = DoubleArray(N)
    private val power = DoubleArray(N / 2 + 1)
    private val real = DoubleArray(5)
    private val imag = DoubleArray(5)

    // Slaney scale is linear up to 1 kHz, then logarithmic.
    private val edges = DoubleArray(BINS + 2) {
        val step = ln(6.4) / 27
        val mel = it * (15 + ln(8.0) / step) / (BINS + 1)
        if (mel <= 15) mel * 1000 / 15 else 1000 * exp((mel - 15) * step)
    }
    private val weights = Array(BINS) { b ->
        val left = edges[b]
        val mid = edges[b + 1]
        val right = edges[b + 2]
        DoubleArray(power.size) {
            val hz = it * 16000.0 / N
            max(0.0, min((hz - left) / (mid - left), (right - hz) / (right - mid))) * 2 / (right - left)
        }
    }
    private val first = IntArray(BINS) { weights[it].indexOfFirst { w -> w > 0 } }
    private val last = IntArray(BINS) { weights[it].indexOfLast { w -> w > 0 } }

    // Mixed radix 400 = 2^4 * 5^2. Scratch is shared after child transforms finish.
    private fun fft(src: Int, stride: Int, dst: Int, n: Int) {
        if (n == 1) {
            re[dst] = input[src]
            im[dst] = 0.0
            return
        }
        val radix = if (n % 2 == 0) 2 else 5
        val m = n / radix
        for (j in 0 until radix) fft(src + j * stride, stride * radix, dst + j * m, m)
        for (k in 0 until m) {
            for (j in 0 until radix) {
                real[j] = re[dst + k + j * m]
                imag[j] = im[dst + k + j * m]
            }
            for (f in k until n step m) {
                var x = real[0]
                var y = imag[0]
                for (j in 1 until radix) {
                    val t = j * f * stride % N
                    x += real[j] * cosTable[t] - imag[j] * sinTable[t]
                    y += real[j] * sinTable[t] + imag[j] * cosTable[t]
                }
                re[dst + f] = x
                im[dst + f] = y
            }
        }
    }

    fun compute(pcm: ShortBuffer, offset: Int, length: Int, out: FloatBuffer) {
        var peak = -10f
        for (frame in 0 until FRAMES) {
            for (j in 0 until N) {
                val i = abs(frame * HOP + j - N / 2)
                val p = if (i >= SAMPLES) 2 * SAMPLES - i - 2 else i
                input[j] = if (p < length) pcm[offset + p] * hann[j] / 32768 else 0.0
            }
            fft(0, 1, 0, N)
            for (i in power.indices) power[i] = re[i] * re[i] + im[i] * im[i]
            for (b in 0 until BINS) {
                var sum = 0.0
                for (i in first[b]..last[b]) sum += weights[b][i] * power[i]
                val v = log10(max(sum, 1e-10)).toFloat()
                out.put(b * FRAMES + frame, v)
                peak = max(peak, v)
            }
        }
        for (i in 0 until BINS * FRAMES) out.put(i, (max(out[i], peak - 8) + 4) / 4)
    }
}
