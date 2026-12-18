package io.github.andrewhnn.foldsync.wear

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.tasks.await

/** Asks the phone to summarise a recap again: the same /recap/end/<id> message a finished recording sends, with its chunk count. */
object RecapRegen {
    suspend fun request(ctx: Context, id: String, chunks: Int): Boolean = send(ctx, "${RecapPaths.END}/$id", chunks.toString())

    suspend fun requestAudio(ctx: Context, id: String): Boolean =
        send(ctx, "${RecapPaths.AUDIO_REQUEST}/$id", "")

    private suspend fun send(ctx: Context, path: String, payload: String): Boolean = runCatching {
        val node = Wearable.getCapabilityClient(ctx)
            .getCapability(RecapPaths.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            .nodes.firstOrNull { it.isNearby }?.id ?: return false
        Wearable.getMessageClient(ctx).sendMessage(node, path, payload.toByteArray()).await()
        true
    }.getOrDefault(false)
}
