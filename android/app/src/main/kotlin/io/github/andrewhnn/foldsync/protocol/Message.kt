package io.github.andrewhnn.foldsync.protocol

import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/** Plaintext JSON message from docs/protocol.md. Unknown [t] values are kept and ignored by callers. */
class Message(
    val id: String,
    val t: String,
    val ts: Long,
    val from: String,
    val body: JSONObject,
) {
    fun toJson(): String = JSONObject()
        .put("id", id)
        .put("t", t)
        .put("ts", ts)
        .put("from", from)
        .put("body", body)
        .toString()

    fun toBytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)

    companion object {
        const val T_HELLO = "hello"
        const val T_CLIP = "clip"
        const val T_ACK = "ack"
        const val T_PING = "ping"
        const val T_NOTIF = "notif"
        const val T_NOTIF_DISMISS = "notif_dismiss"
        const val T_NOTIF_REPLY = "notif_reply"
        const val T_CALL = "call"
        const val T_CALL_ACTION = "call_action"
        const val T_HOTSPOT = "hotspot"
        const val T_HOTSPOT_STATE = "hotspot_state"
        /** Live Update / Now Bar activity, Fold -> Mac (protocol v7). Start, update, or `"ended":true`. */
        const val T_LIVE = "live"
        /** Mac pressed a live card's button: `{"key","i"}`, Mac -> Fold (protocol v7). */
        const val T_LIVE_ACTION = "live_action"
        /** The Mac's battery for the Battery widget, Mac -> Fold, and the answer. */
        const val T_MAC_BATTERY = "mac_battery"
        const val T_MAC_BATTERY_STATE = "mac_battery_state"

        const val PROTO = 1
        /** Clip text larger than this (UTF-8 bytes) is not sent. */
        const val CLIP_MAX_BYTES = 32 * 1024

        fun new(t: String, from: String, body: JSONObject, nowMs: Long = System.currentTimeMillis()) =
            Message(UUID.randomUUID().toString(), t, nowMs, from, body)

        fun hello(from: String, name: String, appVersion: String) = new(
            T_HELLO, from,
            JSONObject().put("name", name).put("platform", "android").put("app", appVersion).put("proto", PROTO),
        )

        /** Returns null if [text] exceeds 32 KiB of UTF-8. */
        fun clip(from: String, text: String, source: String): Message? {
            if (text.toByteArray(Charsets.UTF_8).size > CLIP_MAX_BYTES) return null
            return new(T_CLIP, from, JSONObject().put("text", text).put("source", source))
        }

        fun ack(from: String, of: String) = new(T_ACK, from, JSONObject().put("of", of))

        fun ping(from: String) = new(T_PING, from, JSONObject())

        fun parse(bytes: ByteArray): Message? = try {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            Message(
                id = o.getString("id"),
                t = o.getString("t"),
                ts = o.getLong("ts"),
                from = o.optString("from", ""),
                body = o.optJSONObject("body") ?: JSONObject(),
            )
        } catch (e: JSONException) {
            null
        }
    }
}

object ClipSource {
    const val TILE = "tile"
    const val SHARE = "share"
    const val SHIZUKU = "shizuku"
    const val WATCHER = "watcher"
    /** Sent by an assistant (Gemini) through FoldSync's AppFunctions. */
    const val ASSISTANT = "assistant"
}
