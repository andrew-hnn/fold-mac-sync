package io.github.andrewhnn.agent.voice

/** Tells a Vietnamese sentence from an English one, by the letters that only Vietnamese has. One that mixes them counts as Vietnamese. */
object Language {
    fun vietnamese(line: String) = MARKS.containsMatchIn(line)

    private val MARKS = Regex("[ăâđêôơưàảãáạằẳẵắặầẩẫấậèẻẽéẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ]", RegexOption.IGNORE_CASE)
}
