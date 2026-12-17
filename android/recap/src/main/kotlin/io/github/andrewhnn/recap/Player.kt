package io.github.andrewhnn.recap

import android.media.MediaPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Plays a recording's chunks back to back. One recording at a time; [playing] holds its id. */
object Player {
    val playing = MutableStateFlow<String?>(null)
    private var player: MediaPlayer? = null

    fun toggle(id: String, chunks: List<File>) {
        val same = playing.value == id
        stop()
        if (!same && chunks.isNotEmpty()) play(id, chunks, 0)
    }

    private fun play(id: String, chunks: List<File>, i: Int) {
        if (i >= chunks.size) return stop()
        playing.value = id
        player = MediaPlayer().apply {
            setDataSource(chunks[i].path)
            setOnCompletionListener { release(); play(id, chunks, i + 1) }
            prepare()
            start()
        }
    }

    fun stop() {
        player?.runCatching { stop(); release() }
        player = null
        playing.value = null
    }
}
