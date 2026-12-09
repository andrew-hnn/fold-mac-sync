package io.github.andrewhnn.foldsync.protocol

import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/** foldsync://pair?v=1&id=<macDeviceId>&name=<urlencoded>&k=<base64url(pairKey), no padding> */
data class PairingUri(val macDeviceId: String, val macName: String, val pairKey: ByteArray) {
    companion object {
        fun parse(text: String): PairingUri? {
            val uri = try { URI(text.trim()) } catch (e: Exception) { return null }
            if (!"foldsync".equals(uri.scheme, ignoreCase = true) || uri.host != "pair") return null
            val params = (uri.rawQuery ?: return null).split('&').mapNotNull { kv ->
                val i = kv.indexOf('=')
                if (i <= 0) null
                else kv.substring(0, i) to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
            }.toMap()
            if (params["v"] != "1") return null
            val id = params["id"]?.takeIf { it.isNotBlank() } ?: return null
            val key = try {
                Base64.getUrlDecoder().decode(params["k"] ?: return null)
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (key.size != Crypto.KEY_LEN) return null
            return PairingUri(id, params["name"].orEmpty(), key)
        }
    }

    override fun equals(other: Any?) = other is PairingUri && other.macDeviceId == macDeviceId &&
        other.macName == macName && other.pairKey.contentEquals(pairKey)

    override fun hashCode() = macDeviceId.hashCode()
}
