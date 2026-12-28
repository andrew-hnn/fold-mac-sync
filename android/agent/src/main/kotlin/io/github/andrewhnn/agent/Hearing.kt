package io.github.andrewhnn.agent

import android.content.Context

/** What was said, and the simple command in it if there is one. */
class Heard(val text: String, val command: Command?)

/** Turns a recorded or typed request into a [Command], or into the text of a task. */
object Hearing {
    /** The language that matched last, tried first next time. */
    private var last = Speech.VIETNAMESE

    /**
     * Speech to text, then simple matching, one language at a time until one matches. Without a match it is the text that names an
     * installed app, because a recogniser of the wrong language garbles the rest too. [all] tries every language, for tests.
     */
    suspend fun understand(ctx: Context, wav: ByteArray, apps: List<String>, hints: List<String>, voices: List<Speech.Voice>, say: (String) -> Unit = {}, all: Boolean = false): Heard? {
        var found: Heard? = null
        val texts = mutableListOf<String>()
        for (voice in voices.sortedByDescending { it.language == last }) {
            val t0 = System.currentTimeMillis()
            val heard = Speech.recognize(ctx, wav, voice, hints)
            val match = heard.firstNotNullOfOrNull { text -> Commands.match(text, apps)?.let { Heard(text, it) } }
            say("${voice.language} in ${System.currentTimeMillis() - t0} ms: ${heard.firstOrNull() ?: "nothing"} -> ${match?.command ?: "no match"}")
            if (found == null && match != null) { found = match; last = voice.language }
            if (found != null && !all) break
            texts += heard.take(1)
        }
        return found ?: (texts.firstOrNull { Actions.appIn(ctx, it) != null } ?: texts.firstOrNull())?.let { Heard(it, null) }
    }

    /** What the recogniser should listen for: app and contact names, alone and in the usual phrases. They stay on the phone. */
    fun hints(ctx: Context, apps: List<String>): List<String> {
        val people = Actions.people(ctx)
        return Switch.HINTS + apps + people + apps.flatMap { listOf("mở $it", "open $it") } + people.flatMap { listOf("gọi cho $it", "call $it") }
    }
}
