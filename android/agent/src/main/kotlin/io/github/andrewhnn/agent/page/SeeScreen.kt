package io.github.andrewhnn.agent.page

import io.github.andrewhnn.agent.task.Offered
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** [onSeen] runs once the pictures have gone out. */
class SeeScreen(private val onSeen: () -> Unit = {}, private val parts: () -> List<ByteArray>) : Offered {
    @Volatile private var ready = false

    override fun list(): JSONArray = JSONArray().put(JSONObject().put("name", "see_screen")
        .put("description", "See the user's screen from top to bottom.")
        .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject()).put("additionalProperties", false)))

    override fun content(name: String, args: JSONObject): JSONArray {
        require(name == "see_screen" && args.length() == 0)
        val images = parts()
        val result = JSONArray()
        images.forEachIndexed { index, bytes ->
            result.put(JSONObject().put("type", "text").put("text", "Part ${index + 1} of ${images.size}, from top to bottom"))
            result.put(JSONObject().put("type", "image").put("mimeType", "image/webp").put("data", Base64.getEncoder().encodeToString(bytes)))
        }
        ready = true
        return result
    }

    override fun sent(name: String) { if (ready) onSeen() }
}
