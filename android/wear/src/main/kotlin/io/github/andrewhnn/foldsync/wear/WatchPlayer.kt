package io.github.andrewhnn.foldsync.wear

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Plays a recap's 60 s chunks as one timeline. Main thread only. Same idea as the phone's Player. */
object WatchPlayer {
    data class State(val playing: Boolean = false, val posMs: Long = 0, val durMs: Long = 0,
        val partStartsMs: List<Long> = emptyList())
    val state = MutableStateFlow(State())
    private var mp: MediaPlayer? = null
    private var chunks = emptyList<File>()
    private var durs = emptyList<Long>()
    private var idx = 0
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { publish(); if (state.value.playing) handler.postDelayed(this, 500) } }

    fun load(files: List<File>, partChunks: List<Int> = emptyList()) {
        stop(); chunks = files
        durs = files.map { f -> runCatching { MediaMetadataRetriever().use { it.setDataSource(f.path); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() } }.getOrDefault(60_000L) }
        var count = 0
        val starts = partChunks.map { n ->
            val start = durs.take(count).sum()
            count += n
            start
        }
        state.value = State(false, 0, durs.sum(), starts)
    }

    fun toggle() {
        if (chunks.isEmpty()) return
        if (state.value.playing) { mp?.pause(); publish(false) }
        else if (mp == null) open(idx, 0, true) else { mp?.start(); publish(true); handler.post(tick) }
    }

    fun seekTo(ms: Long) {
        if (chunks.isEmpty()) return
        val t = ms.coerceIn(0, state.value.durMs)
        var acc = 0L; var i = 0
        while (i < chunks.size - 1 && acc + durs[i] <= t) { acc += durs[i]; i++ }
        open(i, (t - acc).toInt(), state.value.playing); publish()
    }

    private fun open(i: Int, offset: Int, autoplay: Boolean) {
        mp?.runCatching { release() }
        idx = i
        mp = MediaPlayer().apply {
            setDataSource(chunks[i].path); prepare()
            if (offset > 0) seekTo(offset)
            setOnCompletionListener {
                if (idx + 1 < chunks.size) open(idx + 1, 0, true)
                else { mp?.release(); mp = null; idx = 0; state.value = state.value.copy(playing = false, posMs = 0) }
            }
            if (autoplay) { start(); publish(true); handler.post(tick) }
        }
    }

    fun stop() {
        handler.removeCallbacks(tick); mp?.runCatching { release() }; mp = null; idx = 0; state.value = State()
    }

    private fun publish(playing: Boolean = state.value.playing) {
        val pos = durs.take(idx).sum() + (mp?.runCatching { currentPosition.toLong() }?.getOrNull() ?: 0L)
        state.value = state.value.copy(playing = playing, posMs = pos.coerceAtMost(state.value.durMs))
    }
}
