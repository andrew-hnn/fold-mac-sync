package io.github.andrewhnn.models.speech

import org.json.JSONObject
import java.io.ByteArrayOutputStream

internal class WhisperTokenizer(json: JSONObject) {
    private val tokens = arrayOfNulls<ByteArray>(EOS)

    init {
        val inverse = IntArray(512) { -1 }
        var extra = 256
        for (b in 0..255) {
            val visible = b in 33..126 || b in 161..172 || b in 174..255
            inverse[if (visible) b else extra++] = b
        }
        val vocab = json.getJSONObject("model").getJSONObject("vocab")
        for (key in vocab.keys()) {
            val id = vocab.getInt(key)
            if (id < EOS) tokens[id] = ByteArray(key.length) {
                inverse[key[it].code].also { b -> require(b >= 0) }.toByte()
            }
        }
    }

    fun decode(ids: IntArray, count: Int): String {
        val bytes = ByteArrayOutputStream()
        for (i in 0 until count) if (ids[i] < EOS) bytes.write(checkNotNull(tokens[ids[i]]))
        return bytes.toString("UTF-8").trim()
    }
}

internal const val EOS = 50257
