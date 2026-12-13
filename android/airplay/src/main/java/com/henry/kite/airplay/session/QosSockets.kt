package com.henry.kite.airplay.session

import android.util.Log
import java.net.DatagramSocket

/*
 * Added by FoldSync (not in upstream Kite). Marks AirPlay audio packets as
 * voice priority so a Wi-Fi access point that honours WMM queues them ahead of
 * bulk traffic. The idea comes from HomePod Bridge's low-latency profile; this
 * is FoldSync's own code.
 */
internal object QosSockets {
    /** DSCP EF (46) in the upper six bits of the IPv4 TOS byte: WMM access category voice. */
    private const val DSCP_EF = 46 shl 2

    /** A new unbound UDP socket whose packets carry DSCP EF. */
    fun audio(): DatagramSocket = DatagramSocket().also(::markAudio)

    /** Marks an existing socket; a refusal leaves it unmarked and working. */
    fun markAudio(socket: DatagramSocket) {
        runCatching { socket.trafficClass = DSCP_EF }
            .onFailure { Log.w("KiteQos", "Could not mark AirPlay audio as voice priority", it) }
    }
}
