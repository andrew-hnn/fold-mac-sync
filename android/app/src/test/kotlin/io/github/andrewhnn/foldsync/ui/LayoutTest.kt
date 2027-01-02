package io.github.andrewhnn.foldsync.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutTest {
    @Test fun `a page cut short by folding keeps its place`() = assertEquals(false, movedByHand(from = 900, to = 400, end = 400))
    @Test fun `scrolling up, down and to the end moves the place`() {
        assertEquals(true, movedByHand(from = 900, to = 400, end = 1200))
        assertEquals(true, movedByHand(from = 400, to = 900, end = 1200))
        assertEquals(true, movedByHand(from = 400, to = 1200, end = 1200))
    }

    private val upright = Fold(true, 425.dp, 425.dp)
    private val across = Fold(false, 425.dp, 425.dp)

    @Test fun `outer screen is one column`() = assertEquals(Layout.ONE, layoutFor(409.dp, 860.dp, null))
    @Test fun `inner screen has two halves`() = assertEquals(Layout.SIDES, layoutFor(851.dp, 860.dp, upright))
    @Test fun `inner screen turned on its side still has them side by side`() = assertEquals(Layout.SIDES, layoutFor(882.dp, 860.dp, across))
    @Test fun `half open on a table they are one above the other`() = assertEquals(Layout.STACK, layoutFor(882.dp, 860.dp, across.copy(half = true)))
    @Test fun `half open like a book they are side by side`() = assertEquals(Layout.SIDES, layoutFor(851.dp, 860.dp, upright.copy(half = true)))
    @Test fun `a narrow split screen is one column`() = assertEquals(Layout.ONE, layoutFor(420.dp, 860.dp, null))

    @Test fun `half open with a narrow rest beside the fold is one column`() =
        assertEquals(Layout.ONE, layoutFor(560.dp, 860.dp, Fold(true, 415.dp, 415.dp, half = true)))

    @Test fun `half open with the fold near the top is not stacked`() =
        assertEquals(Layout.SIDES, layoutFor(882.dp, 500.dp, Fold(false, 90.dp, 90.dp, half = true)))
}
