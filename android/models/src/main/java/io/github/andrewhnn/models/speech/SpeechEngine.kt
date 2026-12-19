package io.github.andrewhnn.models.speech

import org.json.JSONObject

data class Segment(val text: String, val lang: String, val startMs: Long, val endMs: Long) {
    fun toJson(): JSONObject = JSONObject().put("text", text).put("lang", lang)
        .put("startMs", startMs).put("endMs", endMs)

    companion object {
        fun fromJson(o: JSONObject) = Segment(o.getString("text"), o.getString("lang"),
            o.getLong("startMs"), o.getLong("endMs"))
    }
}

enum class Backend { CPU, QNN_HTP }

sealed interface EngineStatus {
    object NotDownloaded : EngineStatus
    data class Downloading(val progress: Int) : EngineStatus
    data class Ready(val backend: Backend) : EngineStatus
    data class Failed(val message: String) : EngineStatus
}

interface SpeechEngine : AutoCloseable {
    suspend fun load()
    suspend fun transcribe(wav: ByteArray, lang: String): String
    suspend fun transcribeSegments(wav: ByteArray, lang: String): List<Segment>
    val status: EngineStatus
}

fun interface TimingListener {
    fun onWindow(encoderMs: Long, decodeMs: Long, tokens: Int, language: String, probability: Double?)
}
