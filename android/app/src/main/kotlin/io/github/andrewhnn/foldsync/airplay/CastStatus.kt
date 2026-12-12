package io.github.andrewhnn.foldsync.airplay

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal object CastStatus {
    val receiver = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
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
