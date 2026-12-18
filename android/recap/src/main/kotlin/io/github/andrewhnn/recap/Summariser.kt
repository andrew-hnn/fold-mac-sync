package io.github.andrewhnn.recap

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Sends only the transcript text to Claude and gets back a short recap. */
object Summariser {
    private const val MODEL = "claude-opus-5-5"

    private const val NOT_A_CONVERSATION = "NOT_A_CONVERSATION"

    internal fun rejected(summary: String): Boolean =
        summary.trimStart().lineSequence().firstOrNull()?.trim() == NOT_A_CONVERSATION

    val SYSTEM = """
        You write recaps of conversations from an automatic speech transcript recorded on a watch.
        The transcript has no speaker names and may contain recognition errors; don't guess who said what.
        Write a recap only if the wearer appears to participate in a real two-way conversation.
        Look for clear reciprocal turns that include the wearer. Multiple voices alone are insufficient.
        Reject single-speaker audio, calls with just one audible side, TV or other media, and overheard
        conversations or passers-by the wearer does not engage with. If participation is unclear or
        no qualifying exchange is present, output only $NOT_A_CONVERSATION on the first line.
        Otherwise, reply in the transcript's language with:
        - a one-line title,
        - a second line "Topic: " plus a 1 to 3 word category for the conversation (e.g. Work, Family, Shopping, Health, Planning, Study),
        - 3 to 6 short bullet points on what was discussed or decided,
        - "To do:" bullets for any commitments or follow-ups, only if there are some.
        Plain text, no Markdown headings. Keep it under 150 words.
    """.trimIndent()

    suspend fun summarise(apiKey: String, transcript: String): String = withContext(Dispatchers.IO) {
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
        try {
            val params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(4000L)
                .system(SYSTEM)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                // Server-side fallback if the model declines; routes by refusal category.
                .fallbacksDefault()
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .addUserMessage("Transcript:\n\n$transcript")
                .build()
            val response = client.beta().messages().create(params)
            if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) error("Claude declined to summarise this transcript")
            response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("\n").trim()
        } finally {
            client.close()
        }
    }

    suspend fun decide(apiKey: String, prompt: String): String = withContext(Dispatchers.IO) {
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).build()
        try {
            val params = MessageCreateParams.builder().model(MODEL).maxTokens(80L)
                .system("Return exactly one candidate id or NEW. When uncertain, return NEW.")
                .addUserMessage(prompt).build()
            val response = client.beta().messages().create(params)
            if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) return@withContext "NEW"
            response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("\n").trim()
        } finally { client.close() }
    }
}
