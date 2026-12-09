package io.github.andrewhnn.foldsync.notif

import io.github.andrewhnn.foldsync.protocol.Message

/** Link from [NotifListener] to the running SyncService (same process). Null while the service is stopped. */
object NotifBridge {
    interface Sink {
        /** Our deviceId, for the message `from`. */
        val deviceId: String

        /** True while the Mac is subscribed to tx. Nothing is queued when false. */
        val macSubscribed: Boolean

        /** Incremented on every new subscription; icons are re-sent once per pkg per generation. */
        val subscriptionGeneration: Int

        /** Encrypts and sends now; false if it could not be handed to BLE. */
        fun sendToMac(msg: Message): Boolean
    }

    @Volatile var sink: Sink? = null
}
