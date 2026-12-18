package io.github.andrewhnn.recap

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Plays one recording's 60 s chunks as a single timeline (play/pause, seek anywhere).
 * Call [load] for the recording on screen, then [toggle] / [seekTo]. Main thread only.
 */
object Player {
    data class State(val id: String? = null, val playing: Boolean = false, val posMs: Long = 0, val durMs: Long = 0,
        val partStartsMs: List<Long> = emptyList())

    val state = MutableStateFlow(State())
    private var mp: MediaPlayer? = null
    private var chunks = emptyList<File>()
    private var durs = emptyList<Long>()
    private var idx = 0
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { publish(); if (state.value.playing) handler.postDelayed(this, 250) }
    }

    fun load(id: String, parts: List<List<File>>) {
        val files = parts.flatten()
        if (state.value.id == id && chunks == files) return
        stop()
        chunks = files
        durs = files.map { duration(it) }
        idx = 0
        var offset = 0L
        val markers = parts.map { part ->
            val start = offset
            offset += part.sumOf { file -> durs[files.indexOf(file)] }
            start
        }
        state.value = State(id, false, 0, durs.sum(), markers)
    }

    fun toggle() {
        val s = state.value
        if (s.id == null || chunks.isEmpty()) return
        if (s.playing) { mp?.pause(); publish(playing = false); return }
        if (mp == null) open(idx, 0, true) else { mp?.start(); publish(playing = true); handler.post(tick) }
    }

    fun seekTo(ms: Long) {
        if (chunks.isEmpty()) return
        val target = ms.coerceIn(0, state.value.durMs)
        var acc = 0L
        var i = 0
        while (i < chunks.size - 1 && acc + durs[i] <= target) { acc += durs[i]; i++ }
        val wasPlaying = state.value.playing
        open(i, (target - acc).toInt(), wasPlaying)
        publish()
    }

    private fun open(i: Int, offset: Int, autoplay: Boolean) {
        mp?.runCatching { release() }
        idx = i
        mp = MediaPlayer().apply {
            setDataSource(chunks[i].path)
            prepare()
            if (offset > 0) seekTo(offset)
            setOnCompletionListener {
                if (idx + 1 < chunks.size) open(idx + 1, 0, true)
                else { mp?.release(); mp = null; idx = 0; state.value = state.value.copy(playing = false, posMs = 0) }
            }
            if (autoplay) { start(); publish(playing = true); handler.post(tick) }
        }
    }

    fun stop() {
        handler.removeCallbacks(tick)
        mp?.runCatching { release() }
        mp = null
        idx = 0
        state.value = State()
    }

    private fun publish(playing: Boolean = state.value.playing) {
        val pos = durs.take(idx).sum() + (mp?.runCatching { currentPosition.toLong() }?.getOrNull() ?: 0L)
        state.value = state.value.copy(playing = playing, posMs = pos.coerceAtMost(state.value.durMs))
    }

    private fun duration(f: File): Long = runCatching {
        MediaMetadataRetriever().use { it.setDataSource(f.path); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 60_000L }
    }.getOrDefault(60_000L)
}
