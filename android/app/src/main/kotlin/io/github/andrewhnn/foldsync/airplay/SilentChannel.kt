package io.github.andrewhnn.foldsync.airplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.Closeable

/**
 * A media track of silence, looping without a thread, so FoldSync counts as an app playing audio: Sound Assistant
 * only shows individual app volume sliders for those, and a one-app cast uses FoldSync's slider as the receiver's
 * volume. It asks for no audio focus, so the app being cast keeps playing.
 */
internal class SilentChannel private constructor(private val track: AudioTrack) : Closeable {
    override fun close() {
        runCatching { track.stop() }
        runCatching { track.release() }
    }

    companion object {
        private const val TAG = "FoldSyncAirPlay"
        private const val SAMPLE_RATE = 44_100
        private const val FRAMES = SAMPLE_RATE / 2 // 0.5 s, looped

        /** Starts the silence; null (logged) if the track can't be made. */
        fun start(): SilentChannel? = try {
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
            Log.i(TAG, "Silent channel playing (FoldSync's Sound Assistant slider drives the receiver)")
            SilentChannel(track)
        } catch (e: Exception) {
            Log.w(TAG, "Silent channel unavailable", e)
            null
        }
    }
}
