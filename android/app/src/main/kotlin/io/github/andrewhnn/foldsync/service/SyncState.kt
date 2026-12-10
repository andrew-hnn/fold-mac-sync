package io.github.andrewhnn.foldsync.service

import io.github.andrewhnn.foldsync.shizuku.ShizukuClipboard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Process-wide status for the settings UI and the service notification. */
object SyncState {
    enum class Ble { STOPPED, BLUETOOTH_OFF, STARTING, ADVERTISING, CONNECTED, SUBSCRIBED, ERROR }

    data class Status(
        val serviceRunning: Boolean = false,
        val ble: Ble = Ble.STOPPED,
        val detail: String? = null,
        val lastEvent: String? = null,
        /** Automatic clipboard state while the service runs; null when the service is stopped. */
        val shizuku: ShizukuClipboard.Status? = null,
        val shizukuDetail: String? = null,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    fun update(f: (Status) -> Status) = _status.update(f)
}
