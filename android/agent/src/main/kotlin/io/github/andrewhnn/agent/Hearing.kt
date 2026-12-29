package io.github.andrewhnn.agent

import android.content.Context
import io.github.andrewhnn.agent.task.Work
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Turns a recorded or typed request into a [Command], or into the text of a task. */
object Hearing {
    /** The language that matched last, tried first next time. */
    private var last = Speech.VIETNAMESE

    /**
     * Speech to text, then simple matching, one language at a time until one matches. A setting is only switched after every language was
     * tried, see [Ears]. Without a match it is the text that names an installed app, because a recogniser of the wrong language garbles
     * the rest too. [all] tries every language, for tests. [texts] gets what each one heard.
     */
    suspend fun understand(ctx: Context, wav: ByteArray, apps: List<String>, hints: List<String>, voices: List<Speech.Voice>, say: (String) -> Unit = {}, all: Boolean = false, texts: MutableList<List<String>> = mutableListOf()): Heard? {
        var found: Heard? = null
        for (voice in voices.filter { it.language.substringBefore('-') in Speaking.languages(ctx) }.ifEmpty { voices }.sortedByDescending { it.language == last }) {
            val t0 = System.currentTimeMillis()
            val heard = Speech.recognize(ctx, wav, voice, hints)
            val match = heard.firstNotNullOfOrNull { text -> Commands.match(text, apps)?.let { Heard(text, it) } }
            say("${voice.language} in ${System.currentTimeMillis() - t0} ms: ${heard.firstOrNull() ?: "nothing"} -> ${match?.command ?: "no match"}")
            if (heard.isNotEmpty()) texts += heard
            if (found == null && match != null && match.command !is Command.Set) { found = match; last = voice.language }
            // Each recogniser writes a name in its own language, so all of them have to hear it.
            if (texts.any { t -> t.any { music(it, apps) } }) continue
            // Once a setting is in it, the other languages have a say too.
            if (found != null && !all && texts.none { t -> t.any { Commands.setting(it) != null } }) break
        }
        Ears.together(texts)?.let { return it }
        val best = texts.mapNotNull { it.firstOrNull() }
        if (found?.command.let { it is Command.Play || it is Command.Control || it is Command.Volume }) return Ears.music(found!!, texts, apps)
        return found ?: (best.firstOrNull { Actions.appIn(ctx, it) != null } ?: best.firstOrNull())?.let { Heard(it, null) }
    }

    private fun music(text: String, apps: List<String>) = Commands.match(text, apps).let { it is Command.Play || it is Command.Control || it is Command.Volume }

    /**
     * Gemma hears the recording itself, on the phone, with what the recognisers [heard] beside it. Its text half runs on the NPU and the part
     * that listens on the CPU. Null when it isn't on this phone, is busy with a task, or heard nothing.
     */
    suspend fun byGemma(ctx: Context, wav: ByteArray, apps: List<String>, heard: List<List<String>>, say: (String) -> Unit = {}): Heard? = withContext(Dispatchers.IO) {
        // Two of them don't fit in memory.
        if (!Gemma.npuReady(ctx) || Work.now.value.let { it.goal.isNotEmpty() && it.outcome == null }) return@withContext null
        val loaded = Gemma.openNpu(ctx, small = true)
        try {
            ensureActive()
            val t0 = System.currentTimeMillis()
            val answer = Gemma.hear(loaded.engine, Ears.RULES, Ears.situation(heard.mapNotNull { it.firstOrNull() }), wav)
            say("Gemma loaded in ${loaded.loadMs} ms and heard in ${System.currentTimeMillis() - t0} ms: $answer")
            Ears.read(answer, apps, heard)
        } finally { loaded.engine.close() }
    }

    /** What the recogniser should listen for: app and contact names, alone and in the usual phrases. They stay on the phone. */
    fun hints(ctx: Context, apps: List<String>): List<String> {
        val people = Actions.people(ctx)
        return Words.now.hints + Music.HINTS + apps + people + apps.flatMap { listOf("mở $it", "open $it") } + people.flatMap { listOf("gọi cho $it", "call $it") }
    }
}
