package io.github.andrewhnn.agent.voice

/** Which language the voice reads a sentence in. */
object Language {
    fun of(line: String) = if (MARKS.containsMatchIn(line)) "vi" else "en"

    /** The letters that only Vietnamese has, among the languages that Agent speaks. */
    private val MARKS = Regex("[ăâđêôơưàảãáạằẳẵắặầẩẫấậèẻẽéẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ]", RegexOption.IGNORE_CASE)
}
