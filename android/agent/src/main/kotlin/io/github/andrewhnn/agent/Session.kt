package io.github.andrewhnn.agent

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** What an app plays or has paused, as the phone's list of players says it. */
data class Session(val app: String, val playing: Boolean, val title: String) {
    companion object {
        /** The players of the main user in the output of `dumpsys media_session`. The work profile's stay out of it. */
        fun parse(dump: String): List<Session> {
            val all = mutableListOf<Session>()
            var user = ""
            var app = ""
            var active = false
            var playing = false
            for (line in dump.lines().map { it.trim() }) when {
                // Each player begins with its owner. The summary above it repeats some of the names.
                line.startsWith("ownerPid=") -> { user = USER.find(line)?.groupValues?.get(1).orEmpty(); app = ""; active = false; playing = false }
                user != "0" -> {}
                line.startsWith("package=") -> app = line.removePrefix("package=").substringBefore(' ')
                line.startsWith("active=") -> active = line == "active=true"
                line.startsWith("state=") -> playing = PLAYING.containsMatchIn(line)
                line.startsWith("metadata:") -> {
                    if (active && app.isNotEmpty() && app != "com.android.server.telecom") all += Session(app, playing, title(line.substringAfter("description=", "")))
                    user = ""
                }
            }
            return all.sortedByDescending { it.playing }
        }

        /** Android writes the title, the artist and the album with commas between them. A comma in a name makes it unclear which is which. */
        private fun title(description: String): String {
            val parts = description.split(", ").map { it.trim() }
            val known = parts.filter { it.isNotEmpty() && it != "null" }
            return if (parts.size == 3 && parts[0] in known && parts[1] in known) "${parts[0]} by ${parts[1]}" else known.distinct().joinToString(", ")
        }
        private val USER = Regex("userId=(\\d+)")
        private val PLAYING = Regex("state=(?:PLAYING\\(3\\)|3\\b)")
    }
}

/** Cider always wants the words, and beside them what they are when the user said so. */
internal fun arguments(wish: Command.Play) = JSONObject().put("query", wish.what).apply {
    when (wish.tune) { Tune.ANY -> null; Tune.SONG -> "title"; Tune.ARTIST -> "artist"; Tune.ALBUM -> "album"; Tune.PLAYLIST -> "playlist"; Tune.STATION -> "station" }?.let { put(it, wish.what) }
}.toString()

/** The sentence in the answer of an app function. */
internal fun spoken(output: String): String = runCatching { JSONObject(output) }.getOrNull()?.opt("androidAppfunctionsReturnValue").let { if (it is JSONArray) it.opt(0) else it }
    ?.takeIf { it != JSONObject.NULL }?.toString()?.trim()?.take(300).orEmpty()

/** The level from 0 to [max] for [wish]. A step always changes something, however coarse the levels are. */
internal fun level(wish: Command.Volume, now: Int, max: Int): Int {
    wish.to?.let { return if (it == 0) 0 else (max * it / 100.0).roundToInt().coerceIn(1, max) }
    val step = maxOf(1, (max * abs(wish.by) / 100.0).roundToInt())
    return (if (wish.by < 0) now - step else now + step).coerceIn(0, max)
}
