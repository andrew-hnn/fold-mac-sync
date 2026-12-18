package io.github.andrewhnn.foldsync.wear

/** Data Layer paths shared with the phone's recap.RecapListenerService. Keep both copies in step. */
object RecapPaths {
    /** Channel per audio chunk: /recap/audio/<sessionId>/<index>. Body = Ogg/Opus file. */
    const val AUDIO = "/recap/audio"
    const val SNIPPET_PREFIX = "/recap/snippet/"
    /** Message when a session ends: /recap/end/<sessionId>, payload = chunk count as UTF-8 decimal. */
    const val END = "/recap/end"
    const val AUDIO_REQUEST = "/recap/request-audio"
    /** Data item with the recap schedule spec (string "spec"), written by the phone. */
    const val SCHEDULE = "/recap/schedule"
    /** Data item with which modes pause automatic recording: booleans "enabled", "dnd", string array "ignore". */
    const val QUIET = "/recap/quiet"
    /** Capability the phone app declares in res/values/wear.xml. */
    const val PHONE_CAPABILITY = "foldsync_recap"
}
