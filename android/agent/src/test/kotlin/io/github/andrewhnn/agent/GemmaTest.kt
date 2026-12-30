package io.github.andrewhnn.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GemmaTest {
    private val whole = 2_583_000_000L

    @Test fun `the build for the NPU comes first`() {
        assertEquals(Gemma.Way.NPU, Gemma.way(npu = true, smallBytes = 0))
        assertEquals(Gemma.Way.NPU, Gemma.way(npu = true, smallBytes = whole))
    }

    @Test fun `the build for the NPU is for the Fold6's chip only`() {
        assertEquals(listOf(true, true, false, false), listOf("SM8650", "SM8650-AC", "SM8750", "Tensor G4").map(Gemma::fits))
    }

    @Test fun `another phone uses the GPU once the model is whole`() {
        assertEquals(Gemma.Way.GPU, Gemma.way(npu = false, smallBytes = whole))
        assertNull(Gemma.way(npu = false, smallBytes = 1_200_000_000))
        assertNull(Gemma.way(npu = false, smallBytes = 0))
    }
}
