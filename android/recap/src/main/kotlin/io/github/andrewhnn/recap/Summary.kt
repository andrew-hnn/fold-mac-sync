package io.github.andrewhnn.recap

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Writes a recap from a recording's audio with Agent's model. [PART_CHUNKS] watch chunks (3 minutes, six 30 s
 * clips) share one request, which keeps each prompt inside the model's 8,192-token context. A longer recording is
 * decoded and summarised part by part, and the parts' notes are merged into one recap.
 */
object Summary {
    private const val TAG = "RecapSummary"
    /** The watch sends 60 s chunks: 3 of them make six clips, about 4,700 audio tokens. */
    const val PART_CHUNKS = 3
    /** Notes merged per text request, so the merge prompt stays far inside the context. */
    private const val MERGE_NOTES = 12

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

    private val NOTES_SYSTEM = "You combine notes on consecutive parts of one recording into shorter notes of at most 120 words, " +
        "in the language mostly used. Keep names, numbers, decisions and to-dos. Don't add anything that isn't in the notes."

    suspend fun summarise(ctx: Context, chunks: List<File>): String {
        if (chunks.isEmpty()) return NO_AUDIO
        val parts = chunks.chunked(PART_CHUNKS)
        val client = ModelClient.connect(ctx)
        try {
            Log.i(TAG, "${chunks.size} chunks in ${parts.size} part(s); ${client.status()}")
            if (parts.size == 1) {
                val clips = Clips.wavs(parts[0])
                return if (clips.isEmpty()) NO_AUDIO else client.audio(clips, AUDIO_PROMPT).trim()
            }
            var notes = parts.mapIndexedNotNull { i, part ->
                val clips = Clips.wavs(part)
                if (clips.isEmpty()) null else "Part ${i + 1}:\n" + client.audio(clips, NOTES_PROMPT).trim()
            }
            if (notes.isEmpty()) return NO_AUDIO
            // Very long recordings: fold the notes together a dozen at a time until one request can hold them.
            while (notes.size > MERGE_NOTES) {
                notes = notes.chunked(MERGE_NOTES).mapIndexed { i, group ->
                    "Part ${i + 1}:\n" + client.text(NOTES_SYSTEM, "Notes on consecutive parts:\n\n" + group.joinToString("\n\n")).trim()
                }
            }
            return client.text(SYSTEM, "Notes on consecutive parts of one recording:\n\n" + notes.joinToString("\n\n")).trim()
        } finally {
            client.close()
        }
    }

    const val NO_AUDIO = "No audio to summarise."
}
