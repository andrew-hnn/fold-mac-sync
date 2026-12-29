package io.github.andrewhnn.agent.voice

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** One sentence as sound: mono, from -1 to 1. */
class Sound(val samples: FloatArray, val rate: Int)

/** Who speaks. Both are synthetic voices of DongLao-TTS, and come with Agent in [file]. The first one is the default. */
enum class Reader(val title: String, val file: String) {
    AN_HOANG("An Hoàng", "an-hoang.f32"),
    BICH_TINH("Bích Tình", "bich-tinh.f32"),
}

/** The model that turns a sentence into sound, on the phone's processor. */
object Speaker {
    private var model = 0L
    private var reader: Reader? = null
    /** The model does one sentence at a time, and isn't taken away during one. */
    private val one = Mutex()

    suspend fun load(ctx: Context) = one.withLock { open(ctx); Unit }

    /** [line] has its numbers in words, see [Numbers]. Null when there is nothing to say in it. */
    suspend fun say(ctx: Context, line: String): Sound? = one.withLock {
        currentCoroutineContext().ensureActive()
        val model = open(ctx)
        Native.say(model, line)?.takeIf { it.isNotEmpty() }?.let { Sound(it, Native.rate(model)) }
    }

    suspend fun release() = one.withLock { if (model != 0L) Native.close(model); model = 0 }

    private fun open(ctx: Context): Long {
        val wanted = Voice.reader(ctx)
        if (model != 0L && reader != wanted) { Native.close(model); model = 0 }
        if (model == 0L) {
            // The voice comes with Agent, but the library reads files.
            val voice = File(ctx.filesDir, wanted.file)
            ctx.assets.open("voice/${wanted.file}").use { from -> voice.outputStream().use { from.copyTo(it) } }
            model = Native.open(VoiceModel.file(ctx, VoiceModel.MODEL).path, VoiceModel.file(ctx, VoiceModel.DICTIONARY).path, voice.path, THREADS)
            check(model != 0L) { "The voice didn't open" }
            reader = wanted
        }
        return model
    }

    /** It starts this many twice over, for its two halves. */
    private const val THREADS = 2
}
