package io.github.andrewhnn.agent.voice

/** Tells Vietnamese text from English, for the numbers in it. */
object Language {
    /** Null when [text] has no word that tells. Names in the other language don't turn a sentence: "It is 31°C in Đà Nẵng" is English. */
    fun vietnamese(text: String): Boolean? {
        val words = WORD.findAll(text).map { it.value.lowercase() }.toList()
        val vi = words.count { it in VI || MARKS.containsMatchIn(it) }
        val en = words.count { it in EN }
        return if (vi == 0 && en == 0) null else vi > 2 * en
    }

    private val WORD = Regex("[\\p{L}\\p{M}]+")
    /** The letters that English doesn't have. "é" is in "café", so it tells nothing. */
    private val MARKS = Regex("[ăâđêôơưàảãáạằẳẵắặầẩẫấậèẻẽẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ]")
    private val VI = "trong qua cho sau khi theo anh em xin xem mua hai ba".split(' ').toSet()
    /** Without those that are Vietnamese words too, such as "to", "in" and "an". */
    private val EN = ("the is are was were at of with and or for your you it its from will by has have this that on not next about until " +
        "mon tue wed thu fri monday tuesday wednesday thursday friday saturday sunday today tomorrow " +
        "jan feb mar apr jun jul aug sep oct nov dec january february march april june july august september october november december").split(' ').toSet()
}
