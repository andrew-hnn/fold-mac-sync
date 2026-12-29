package io.github.andrewhnn.agent.voice

/** DongLao-TTS with sea-g2p, which turns words into sounds of speech. Built by `voice-native/build.sh`. One call at a time. */
object Native {
    init { System.loadLibrary("agentvoice") }

    /** Paths of the [model], of sea-g2p's [dictionary] and of the [voice]. 0 when it fails. */
    external fun open(model: String, dictionary: String, voice: String, threads: Int): Long
    /** One sentence as mono sound, or null when there is nothing to say in it. */
    external fun say(handle: Long, text: String): FloatArray?
    external fun rate(handle: Long): Int
    external fun close(handle: Long)
}
