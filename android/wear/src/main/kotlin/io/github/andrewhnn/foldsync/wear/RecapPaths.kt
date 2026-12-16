package io.github.andrewhnn.foldsync.wear

/** Data Layer paths shared with the phone's recap.RecapListenerService. Keep both copies in step. */
object RecapPaths {
    /** Channel per audio chunk: /recap/audio/<sessionId>/<index>. Body = Ogg/Opus file. */
    const val AUDIO = "/recap/audio"
    /** Message when a session ends: /recap/end/<sessionId>, payload = chunk count as UTF-8 decimal. */
    const val END = "/recap/end"
    /** Capability the phone app declares in res/values/wear.xml. */
    const val PHONE_CAPABILITY = "foldsync_recap"
}
