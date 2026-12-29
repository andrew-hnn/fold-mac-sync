package io.github.andrewhnn.agent.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTest {
    @Test fun cutsSentences() = assertEquals(
        listOf("Hôm nay trời nóng.", "Bạn có họp ở TP. Hồ Chí Minh lúc 9 giờ.", "Mr. Tan is there at 9 a.m. tomorrow!", "Quận 1.", "It costs 3.5 dollars."),
        Script.sentences("Hôm nay trời nóng. Bạn có họp ở TP. Hồ Chí Minh lúc 9 giờ.\nMr. Tan is there at 9 a.m. tomorrow! Quận 1. It costs 3.5 dollars."),
    )

    @Test fun leavesOutWhatIsOnlyForTheEye() = assertEquals(
        listOf("Weather", "Sunny ☀ and 31°C".replace(" ☀", ""), "1, Bring water", "Source: VnExpress"),
        Script.sentences("## Weather\n- **Sunny** ☀️ and 31°C\n1. Bring water 😀\n```\nval x = 1\n```\nSource: [VnExpress](https://vnexpress.net/a) https://vnexpress.net/b\n\n---\n👍"),
    )

    /** What is written while it is read is said once, and only when it is whole. */
    @Test fun followsAGrowingAnswer() {
        val script = Script()
        assertEquals(emptyList<String>(), script.more("The sky is", false))
        assertEquals(listOf("The sky is red."), script.more("The sky is red. Blue light", false))
        assertEquals(emptyList<String>(), script.more("The sky is red. Blue light is gone.", false))
        assertEquals(listOf("Blue light is gone."), script.more("The sky is red. Blue light is gone.", true))
        assertEquals(emptyList<String>(), script.more("The sky is red. Blue light is gone.", true))
    }

    @Test fun startsOverWhenTheAnswerIsReplaced() {
        val script = Script()
        assertEquals(listOf("Let me look."), script.more("Let me look. One moment", false))
        assertEquals(listOf("It is 31 degrees.", "Bring water."), script.more("It is 31 degrees. Bring water.", true))
    }

    @Test fun cutsLongSentencesWithoutLosingWords() {
        val long = (1..80).joinToString(" ") { if (it % 9 == 0) "từ$it," else "từ$it" } + "."
        val parts = Script.sentences(long)
        assertTrue(parts.size > 1 && parts.all { it.length <= 200 })
        assertEquals(long, parts.joinToString(" "))
        assertEquals("a".repeat(500), Script.sentences("a".repeat(500)).joinToString(""))
    }

    /** The same words can stand twice in an answer, and a bold span can hold two sentences. */
    @Test fun saysEverySentenceInItsPlace() {
        for (text in listOf("1. Quán Mây. Mở cửa đến 22 giờ. Có chỗ đậu xe.\n2. Quán Nắng. Mở cửa đến 22 giờ. Không có chỗ đậu xe.", "**Trời nắng. Rất nóng.** Mang nước. Xong.")) {
            val script = Script()
            val said = (1..text.length).flatMap { script.more(text.take(it), false) } + script.more(text, true)
            assertEquals(Script.sentences(text), said)
        }
    }
}
