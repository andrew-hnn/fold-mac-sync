package io.github.andrewhnn.foldsync.airplay

import com.henry.kite.airplay.discovery.AirPlayReceiver
import com.henry.kite.airplay.discovery.FeatureFlags
import java.io.Serializable
import java.net.InetAddress

/** Keep mDNS metadata intact across the projection consent activity and service. */
data class ReceiverParcel(
    val name: String,
    val address: ByteArray,
    val port: Int,
    val deviceId: String?,
    val model: String?,
    val features: Long,
    val audioOnly: Boolean,
    val hasAudioOnlyService: Boolean,
    val txt: Map<String, String>,
) : Serializable {
    fun receiver() = AirPlayReceiver(
        name, InetAddress.getByAddress(address), port, deviceId, model,
        null, null, null, FeatureFlags(features), audioOnly, hasAudioOnlyService, txt,
    )

    companion object {
        private const val serialVersionUID = 1L
        fun from(value: AirPlayReceiver) = ReceiverParcel(
            value.name, value.address.address, value.port, value.deviceId, value.model,
            value.features.raw, value.isAudioOnly, value.hasAudioOnlyService, value.txtRecords,
        )
    }
}
