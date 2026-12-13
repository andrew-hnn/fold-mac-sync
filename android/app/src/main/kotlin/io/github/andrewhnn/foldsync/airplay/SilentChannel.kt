package io.github.andrewhnn.foldsync.airplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.content.Context
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.util.Log
import java.io.Closeable

/**
 * Makes FoldSync look like a media app that is playing, so Samsung's volume panel shows its Sound Assistant
 * individual app volume slider (a one-app cast uses that slider as the receiver's volume). A silent player alone
 * was not enough on the Fold; apps with a media session (Apple Music, even after it stopped) are listed, so this is
 * an active media session in the playing state plus a looping silent track. It asks for no audio focus and
 * handles no media buttons, so the app being cast keeps playing and keeps its controls.
 */
internal class SilentChannel private constructor(
    private val track: AudioTrack,
    private val session: MediaSession?,
) : Closeable {
    override fun close() {
        session?.let {
            runCatching { it.isActive = false }
            runCatching { it.release() }
        }
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    companion object {
        private const val TAG = "FoldSyncAirPlay"
        private const val SAMPLE_RATE = 44_100
        private const val FRAMES = SAMPLE_RATE / 2 // 0.5 s, looped

        /** Starts the silence and the session titled [title]; null (logged) if the track can't be made. */
        fun start(context: Context, title: String): SilentChannel? = try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(FRAMES * 4)
                .build()
            track.write(ShortArray(FRAMES * 2), 0, FRAMES * 2)
            track.setLoopPoints(0, FRAMES, -1)
            track.play()
            val session = runCatching {
                MediaSession(context, "FoldSyncAirPlayVolume").apply {
                    setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
                    setPlaybackState(
                        PlaybackState.Builder()
                            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                            .build(),
                    )
                    isActive = true
                }
            }.onFailure { Log.w(TAG, "Silent channel: no media session", it) }.getOrNull()
            Log.i(TAG, "Silent channel playing, session ${if (session != null) "active" else "missing"}")
            SilentChannel(track, session)
        } catch (e: Exception) {
            Log.w(TAG, "Silent channel unavailable", e)
            null
        }
    }
}
