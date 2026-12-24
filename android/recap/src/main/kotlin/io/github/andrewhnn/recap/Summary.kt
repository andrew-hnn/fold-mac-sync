package io.github.andrewhnn.recap

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Writes a recap from a recording's audio with Agent's model. Up to [PART_CLIPS] clips (3 minutes) share one
 * request, which keeps each prompt inside the model's context. A longer recording is summarised in parts and
 * the parts' notes are merged into one recap.
 */
object Summary {
    private const val TAG = "RecapSummary"
    const val PART_CLIPS = 6

    private const val HEARD = "Only write what you can actually hear. If you can't make out what was said, say so instead of guessing."

    val SYSTEM = """
        You write recaps of conversations from audio recorded on a watch.
        Speakers have no names; don't guess who said what.
        $HEARD
        Reply in the language mostly spoken with:
        - a one-line title,
        - 3 to 6 short bullet points on what was discussed or decided,
        - "To do:" bullets for any commitments or follow-ups, only if there are some.
        Plain text, no Markdown headings. Keep it under 150 words.
    """.trimIndent()

    private val AUDIO_PROMPT = "${SYSTEM}\n\nThe audio is given as consecutive 30 second clips, in order."

    private val NOTES_PROMPT = """
        This is one part of a longer recording made on a watch, as consecutive 30 second clips.
        $HEARD
        Write short plain notes (at most 80 words) on what is said, in the language mostly spoken.
    """.trimIndent()

    suspend fun summarise(ctx: Context, chunks: List<File>): String {
        val clips = Clips.wavs(chunks)
        if (clips.isEmpty()) return NO_AUDIO
        val parts = clips.chunked(PART_CLIPS)
        val client = ModelClient.connect(ctx)
        try {
            Log.i(TAG, "${clips.size} clips in ${parts.size} part(s); ${client.status()}")
            if (parts.size == 1) return client.audio(parts[0], AUDIO_PROMPT).trim()
            val notes = parts.mapIndexed { i, part ->
                "Part ${i + 1}:\n" + client.audio(part, NOTES_PROMPT).trim()
            }
            return client.text(SYSTEM, "Notes on consecutive parts of one recording:\n\n" + notes.joinToString("\n\n")).trim()
        } finally {
            client.close()
        }
    }

    const val NO_AUDIO = "No audio to summarise."
}
