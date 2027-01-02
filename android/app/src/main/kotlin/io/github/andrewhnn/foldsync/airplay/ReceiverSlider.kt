package io.github.andrewhnn.foldsync.airplay

import android.content.Context
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/**
 * The receiver's volume as a slider of its own, without Samsung's per-app volume: a remote-playback media session
 * offers it to Android's volume panel and keys, and Bridge's sheet shows the same level ([CastStatus.slider]).
 */
internal class ReceiverSlider(context: Context, name: String, startStep: Int, stopCast: () -> Unit) : Closeable {
    private val _level = MutableStateFlow(startStep.coerceIn(0, STEPS))
    /** 0..[STEPS]; 0 is muted. */
    val level: StateFlow<Int> = _level

    private val provider = object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, STEPS, _level.value) {
        override fun onSetVolumeTo(volume: Int) = set(volume)
        override fun onAdjustVolume(direction: Int) = set(_level.value + direction)
    }

    private val session = MediaSession(context, "FoldSyncAirPlay").apply {
        // MediaSession drops volume changes from the system while it has no callback, and the panel's slider then
        // jumps back. The handler is explicit because the cast thread that builds this has no Looper.
        setCallback(object : MediaSession.Callback() { override fun onStop() = stopCast() }, Handler(Looper.getMainLooper()))
        setPlaybackToRemote(provider)
        setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "AirPlay · $name").build())
        setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_STOP)
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        isActive = true
    }

    fun set(step: Int) {
        val clamped = step.coerceIn(0, STEPS)
        _level.value = clamped
        provider.currentVolume = clamped
    }

    override fun close() {
        session.isActive = false
        session.release()
    }

    companion object {
        const val STEPS = 16
        private const val MIN_DB = -30.0
        private const val MUTE_DB = -144.0

        /** The step nearest the receiver's own [fraction] (0..1); only a muted receiver shows as 0. */
        fun stepFor(fraction: Double): Int =
            if (fraction <= 0.0) 0 else Math.round(fraction * STEPS).toInt().coerceIn(1, STEPS)

        /** AirPlay volume for [step]: -30..0 dB, and 0 mutes. */
        fun dbFor(step: Int): Double = if (step <= 0) MUTE_DB else MIN_DB * (1.0 - step.toDouble() / STEPS)
    }
}
