package io.github.andrewhnn.recap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class MergeDecisionTest {
    private val choices = listOf(MergeDecision.Candidate("session-1", 1_700_000_000_000L,
        "Budget review\nTopic: Work\n- Agreed on costs\nTo do: send figures"))

    @Test fun promptContainsOnlySummaryFields() {
        val prompt = MergeDecision.prompt("Follow-up\nTopic: Work\n- Revised costs", choices, ZoneId.of("Asia/Ho_Chi_Minh"))
        assertTrue(prompt.contains("Candidate id: session-1"))
        assertTrue(prompt.contains("Time: "))
        assertTrue(prompt.contains("Revised costs"))
        assertFalse(prompt.contains("Topic: Work"))
        assertFalse(prompt.contains("transcript", ignoreCase = true))
    }

    @Test fun onlyExactCandidateIdCanMerge() {
        assertEquals("session-1", MergeDecision.parse("session-1\n", choices))
        assertNull(MergeDecision.parse("NEW", choices))
        assertNull(MergeDecision.parse("I choose session-1", choices))
        assertNull(MergeDecision.parse("unknown", choices))
    }
}
