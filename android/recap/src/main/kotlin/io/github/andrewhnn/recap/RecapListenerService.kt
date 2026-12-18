package io.github.andrewhnn.recap

import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.io.File

/**
 * Receives recap audio from the Galaxy Watch app (android/wear). Each 60-second chunk arrives on its own
 * channel at /recap/audio/<session>/<index>; /recap/end/<session> says the session is over and how many
 * chunks it had. Both callbacks run on the listener's background thread, so blocking here is fine.
 */
class RecapListenerService : WearableListenerService() {

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path.startsWith(SNIPPET_PREFIX)) {
            receiveSnippet(channel)
            return
        }
        val parts = channel.path.removePrefix("$AUDIO/").split("/")
        if (!channel.path.startsWith("$AUDIO/") || parts.size != 2) return
        val (session, index) = parts
        val client = Wearable.getChannelClient(this)
        val dest = File(RecapStore.audioDir(this, session).apply { mkdirs() }, "$index.ogg")
        val tmp = File(dest.path + ".part")
        try {
            Tasks.await(client.getInputStream(channel)).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(dest)
        } catch (e: Exception) {
            Log.w(TAG, "chunk $session/$index failed", e)
            tmp.delete()
        } finally {
            client.close(channel)
        }
    }

    private fun receiveSnippet(channel: ChannelClient.Channel) {
        val client = Wearable.getChannelClient(this)
        val name = channel.path.removePrefix(SNIPPET_PREFIX)
        try {
            if (!SnippetStore.isSnippetName(name)) return
            Tasks.await(client.getInputStream(channel)).use { input ->
                SnippetStore.receive(this, name, input)
            }
        } catch (e: Exception) {
            Log.w(TAG, "snippet receive failed", e)
        } finally {
            client.close(channel)
        }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path.startsWith("$AUDIO_REQUEST/")) {
            val id = event.path.removePrefix("$AUDIO_REQUEST/")
            RecapStore.get(applicationContext, id)?.let { WatchSync.push(applicationContext, it, includeAudio = true) }
            return
        }
        if (!event.path.startsWith("$END/")) return
        val session = event.path.removePrefix("$END/")
        val count = String(event.data).toIntOrNull() ?: 0
        RecapProcessor.process(applicationContext, session, count)
    }

    companion object {
        // Keep Data Layer paths in step with the watch's RecapPaths.
        const val AUDIO = "/recap/audio"
        const val END = "/recap/end"
        const val AUDIO_REQUEST = "/recap/request-audio"
        const val SNIPPET_PREFIX = "/recap/snippet/"
        private const val TAG = "RecapListener"
    }
}
