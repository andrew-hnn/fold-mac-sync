package io.github.andrewhnn.recap

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Text-only continuation decision. No transcript is ever included in this prompt. */
internal object MergeDecision {
    data class Candidate(val id: String, val endedAt: Long, val summary: String)
    private val time = DateTimeFormatter.ofPattern("HH:mm")

    fun title(summary: String) = summary.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
    fun points(summary: String) = summary.lineSequence().drop(1)
        .filterNot { it.trim().startsWith("Topic:", ignoreCase = true) }
        .joinToString("\n").trim()

    fun prompt(newSummary: String, candidates: List<Candidate>, zone: ZoneId): String = buildString {
        appendLine("Decide whether the NEW conversation continues exactly one earlier recap from the same local day.")
        appendLine("Use meaning and context, not the Topic category. If uncertain, reply NEW.")
        appendLine("Output exactly one candidate id or NEW. No explanation.")
        appendLine("NEW recap title: ${title(newSummary)}")
        appendLine("NEW recap points and to-dos: ${points(newSummary)}")
        candidates.take(20).forEach { c ->
            appendLine("Candidate id: ${c.id}")
            appendLine("Time: ${Instant.ofEpochMilli(c.endedAt).atZone(zone).format(time)}")
            appendLine("Title: ${title(c.summary)}")
            appendLine("Key points and to-dos: ${points(c.summary)}")
        }
    }

    fun parse(answer: String, candidates: List<Candidate>): String? {
        val value = answer.trim()
        if (value == "NEW") return null
        return candidates.firstOrNull { it.id == value }?.id
    }
}
