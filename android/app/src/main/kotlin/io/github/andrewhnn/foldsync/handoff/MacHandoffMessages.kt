package io.github.andrewhnn.foldsync.handoff

import io.github.andrewhnn.foldsync.protocol.Message
import org.json.JSONObject
import java.net.URI
import java.util.UUID

internal object MacHandoffMessages {
    const val ICON_MAX_BYTES = 20 * 1024
    private const val ICON_MAX_BASE64 = (ICON_MAX_BYTES + 2) / 3 * 4
    const val OFFER = "mac_handoff"
    const val OPEN = "mac_handoff_open"
    const val TARGET = "mac_handoff_target"

    data class Offer(val id: UUID, val app: String, val icon: String?, val browser: Boolean = false, val pkg: String? = null)
    data class Target(val pkg: String?, val url: String?)

    fun offer(body: JSONObject): Offer? {
        val id = uuid(body.opt("offerId")) ?: return null
        val app = (body.opt("app") as? String)?.take(120)?.takeIf { it.isNotBlank() } ?: return null
        val icon = (body.opt("icon") as? String)?.takeIf { it.length in 1..ICON_MAX_BASE64 }
        return Offer(id, app, icon, body.optBoolean("browser"), pkg(body))
    }

    fun open(from: String, offer: Offer, request: UUID) =
        Message.new(OPEN, from, JSONObject().put("offerId", offer.id.toString()).put("requestId", request.toString()))

    fun target(body: JSONObject): Target? {
        val pkg = pkg(body)
        val url = (body.opt("url") as? String)?.let(::webUrl)
        return if (pkg != null || url != null) Target(pkg, url) else null
    }

    private fun pkg(body: JSONObject) = (body.opt("pkg") as? String)?.takeIf { it.length <= 255 && PACKAGE.matches(it) }

    fun uuid(value: Any?): UUID? {
        val text = value as? String ?: return null
        if (text.length != 36) return null
        return runCatching { UUID.fromString(text) }.getOrNull()
    }

    private fun webUrl(value: String): String? {
        if (value.toByteArray(Charsets.UTF_8).size > 4096) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null) return null
        return uri.toASCIIString()
    }

    private val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
}
