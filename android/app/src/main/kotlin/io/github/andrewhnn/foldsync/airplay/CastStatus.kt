package io.github.andrewhnn.foldsync.airplay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal object CastStatus {
    /** Name of the receiver FoldSync is casting to, once the session is up. */
    val receiver = MutableStateFlow<String?>(null)
    /** Name of the receiver FoldSync is connecting to, until the session is up or fails. */
    val connecting = MutableStateFlow<String?>(null)
    /** [AudioCastService] mode of the current or pending cast. */
    val mode = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    /** The receiver's own volume slider, while the cast has one (see [ReceiverSlider]). */
    val slider = MutableStateFlow<ReceiverSlider?>(null)
    data class Challenge(val receiverName: String, val password: Boolean, val answer: CompletableDeferred<String?>)
    val challenge = MutableStateFlow<Challenge?>(null)

    suspend fun requestPin(name: String): String? = request(name, false)
    suspend fun requestPassword(name: String): String? = request(name, true)

    private suspend fun request(name: String, password: Boolean): String? {
        val pending = Challenge(name, password, CompletableDeferred())
        challenge.value = pending
        return try {
            withTimeoutOrNull(120_000) { pending.answer.await() }
        } finally {
            if (challenge.value === pending) challenge.value = null
        }
    }

    fun answer(value: String?) {
        challenge.value?.let { pending ->
            pending.answer.complete(value)
            challenge.value = null
        }
    }
}
