package io.github.andrewhnn.agent.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Plays what the voice says, one sentence after the other. */
object Player {
    @Volatile private var track: AudioTrack? = null

    /** Silence at once, from any thread. */
    fun cut() { track?.let { runCatching { it.pause(); it.flush() } } }

    /**
     * Plays [sounds] to their end. Other sound gets quieter meanwhile. A call, another app that starts to play, and headphones that are pulled
     * out end it, because the answer can be private. [onStart] is called when the first one is heard, and [onNext] when another one begins.
     */
    suspend fun play(ctx: Context, sounds: ReceiveChannel<Sound>, onStart: () -> Unit, onNext: () -> Unit) {
        val first = sounds.receiveCatching().getOrNull() ?: return
        currentCoroutineContext().ensureActive()
        val audio = ctx.getSystemService(AudioManager::class.java)
        val kind = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(kind)
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) Voice.hush() }.build()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        val unplugged = object : BroadcastReceiver() { override fun onReceive(ctx: Context, intent: Intent) = Voice.hush() }
        ContextCompat.registerReceiver(ctx, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        val rate = first.rate
        val room = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 2
        val out = AudioTrack.Builder().setAudioAttributes(kind).setBufferSizeInBytes(room).setTransferMode(AudioTrack.MODE_STREAM)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build()).build()
        try {
            track = out
            currentCoroutineContext().ensureActive()
            out.play()
            onStart()
            var sent = 0
            suspend fun put(samples: FloatArray) {
                var at = 0
                while (at < samples.size) {
                    // In short pieces, so that it ends soon when the user has enough.
                    currentCoroutineContext().ensureActive()
                    val n = out.write(samples, at, minOf(samples.size - at, rate / 10), AudioTrack.WRITE_BLOCKING)
                    check(n >= 0) { "Playing failed ($n)" }
                    if (n == 0) delay(10)
                    at += n
                }
                sent += samples.size
            }
            put(first.samples)
            for (sound in sounds) {
                put(FloatArray(rate * PAUSE_MS / 1_000))
                onNext()
                put(sound.samples)
            }
            // Android only plays a full buffer, so silence pushes the last words out.
            val end = sent
            put(FloatArray(room / Float.SIZE_BYTES))
            var tries = 0
            while (out.playbackHeadPosition < end && tries++ < MOST_TRIES) delay(20)
        } finally {
            track = null
            out.release()
            ctx.unregisterReceiver(unplugged)
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private const val PAUSE_MS = 150
    private const val MOST_TRIES = 100
}
