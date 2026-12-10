package io.github.andrewhnn.foldsync.call

import android.util.Log
import io.github.andrewhnn.foldsync.data.PairingStore
import io.github.andrewhnn.foldsync.protocol.AudioOffer
import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard

/**
 * App side of call audio (docs/protocol.md, "Call audio (v5)"): on the Mac's `audio_offer` for the active call,
 * asks the Shizuku UserService (shell) to connect to the Mac and stream; stops it when the phone is idle again.
 * Holds the UserService bound while a stream may run. Logs outcomes only (no addresses, numbers or audio).
 */
class CallAudioLink(
    private val shizuku: ShizukuClipboard,
    private val store: PairingStore,
    private val activeCallId: () -> String?,
) {
    companion object {
        private const val TAG = "FoldSyncCallAudio"
        private const val HOLD = "callAudio"
    }

    @Volatile private var streaming = false
    /** A stream was started for this call, so the Fold's earpiece may be silenced (restored in [stop]). */
    @Volatile private var mayHaveSilenced = false

    /** `audio_offer` from the Mac (BLE thread). */
    fun onOffer(offer: AudioOffer) {
        val active = activeCallId()
        when {
            active == null -> { Log.i(TAG, "audio_offer: no active call, ignored"); return }
            active != offer.call -> { Log.i(TAG, "audio_offer: not the active call, ignored"); return }
            !ShizukuClipboard.usable() -> { Log.i(TAG, "audio_offer: Shizuku not available"); return }
        }
        val keys = store.load()?.keys ?: run { Log.i(TAG, "audio_offer: not paired"); return }
        streaming = true
        mayHaveSilenced = true
        shizuku.setHold(true, HOLD)
        val csv = offer.addrs.joinToString(",")
        shizuku.withService { svc ->
            val r = try {
                svc?.startCallAudio(csv, offer.port, offer.call, keys.foldToMac, keys.macToFold, offer.mic)
                    ?: "error Shizuku service unavailable"
            } catch (t: Throwable) {
                "error ${t.javaClass.simpleName}"
            }
            Log.i(TAG, "audio_offer: addrs=${offer.addrs.size} mic=${offer.mic} -> $r")
            if (r.startsWith("error")) {
                streaming = false
                shizuku.setHold(false, HOLD)
            }
        }
    }

    /**
     * The phone is idle again (call thread), or the service stops: ends the stream and restores the Fold's voice-call
     * volume (the UserService also restores it when the stream ends; this covers a stream that never ended cleanly).
     */
    fun stop(reason: String) {
        if (!streaming && !mayHaveSilenced) return
        val wasStreaming = streaming
        streaming = false
        mayHaveSilenced = false
        shizuku.withService { svc ->
            val r = try {
                if (svc == null) "no service" else {
                    val s = if (wasStreaming) svc.stopCallAudio() else "not streaming"
                    "$s; volume: ${svc.restoreCallVolume()}"
                }
            } catch (t: Throwable) {
                "error ${t.javaClass.simpleName}"
            }
            Log.i(TAG, "stop ($reason): $r")
            shizuku.setHold(false, HOLD)
        }
    }
}
