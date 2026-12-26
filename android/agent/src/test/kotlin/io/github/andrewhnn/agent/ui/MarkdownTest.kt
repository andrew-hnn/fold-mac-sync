package io.github.andrewhnn.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    private fun read(s: String) = Markdown.blocks(s).map { Triple(it.kind, it.mark, it.text.text) }

    @Test fun `blocks`() = assertEquals(
        listOf(
            Triple(Block.Kind.HEADING, "", "Phở"), Triple(Block.Kind.TEXT, "", "Two places\nare open:"),
            Triple(Block.Kind.ITEM, "•", "Phở Hòa until 22:00"), Triple(Block.Kind.ITEM, "2.", "Phở Lệ"), Triple(Block.Kind.CODE, "", "a * b * c"), Triple(Block.Kind.TEXT, "", "Name · Price"), Triple(Block.Kind.TEXT, "", "A · 5"),
        ),
        read("## Phở\nTwo places\nare open:\n- **Phở Hòa** until `22:00`\n2. [Phở Lệ](https://a.vn/x)\n\n---\n```kotlin\na * b * c\n```\n| Name | Price |\n|---|:--|\n| A | 5 |"),
    )

    @Test fun `half an answer and plain signs stay readable`() {
        assertEquals("It is **bo", read("It is **bo").single().third)
        assertEquals("2 * 3 * 4 and a_b_c", read("2 * 3 * 4 and a_b_c").single().third)
        assertEquals("see Lệ, a very good one", read("**see [Lệ](https://a.vn/x)**, a *very* good one").single().third)
        assertEquals("I made test.txt", read("I made [test.txt](file:///data/work/test.txt)").single().third)
        assertEquals(emptyList<Markdown.Link>(), Markdown.links("[test.txt](file:///data/work/test.txt)"))
        assertEquals("a", read("```\na").single().third)
    }

    @Test fun `each page once`() = assertEquals(
        listOf(Markdown.Link("Lệ", "https://a.vn/x"), Markdown.Link("", "https://b.vn/y")),
        Markdown.links("[Lệ](https://a.vn/x), again [here](https://a.vn/x). See https://b.vn/y."),
    )
}
