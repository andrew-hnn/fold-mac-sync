package io.github.andrewhnn.foldsync.pods

import io.github.andrewhnn.foldsync.pods.MarkPlan.Write
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkPlanTest {
    private var ours = emptySet<String>()
    private val befores = mutableMapOf<String, String>()
    private fun plan() = MarkPlan(ours, { ours = it }, { befores[it] }, ::saveBefore)

    private fun saveBefore(address: String, value: String?) {
        if (value == null) befores.remove(address) else befores[address] = value
    }

    private fun MarkPlan.write(write: Write, had: String) {
        starting(write)
        done(write, had)
    }

    @Test fun putsBackWhatWasThere() {
        val p = plan()
        p.write(p.mark("A"), "Default")
        p.write(p.mark("A"), "Watch") // the next report
        val back = p.unmark("A")!!
        assertEquals(Write("A", "Default", "Watch"), back)
        p.write(back, "Watch")
        assertNull(p.unmark("A"))
        assertEquals(emptyMap<String, String>(), befores)
    }

    @Test fun leavesAMarkThatWasThereAlready() {
        val p = plan()
        p.write(p.mark("A"), "Watch")
        assertNull(p.unmark("A"))
    }

    @Test fun aDeathDuringTheWriteCounts() {
        plan().apply { starting(mark("A")) }
        assertEquals(Write("A", "", "Watch"), plan().unmark("A"))
    }

    @Test fun aMarkWrittenWhileTheRemovalRanStays() {
        val p = plan()
        p.write(p.mark("A"), "")
        val back = p.unmark("A")!!
        val again = p.mark("A")
        p.starting(again)
        p.done(back, "Watch")
        p.done(again, "")
        assertEquals(setOf("A"), ours)
    }
}
