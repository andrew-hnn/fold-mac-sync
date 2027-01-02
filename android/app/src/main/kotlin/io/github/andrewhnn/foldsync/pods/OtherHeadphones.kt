package io.github.andrewhnn.foldsync.pods

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import io.github.andrewhnn.foldsync.ui.Headphones

/** Bluetooth headphones that are connected now and that [PodsService] doesn't handle, with the battery Android knows. */
@SuppressLint("MissingPermission") // checked first
object OtherHeadphones {
    private val KINDS = setOf(
        BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET, BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
    )

    fun connected(context: Context, except: String?): List<Headphones.Other> {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
        return context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .filter { it.address != except && it.bluetoothClass?.deviceClass in KINDS && PodsLink.isConnected(it) }
            .map { Headphones.Other(it.alias ?: it.name ?: "Headphones", battery(it)) }
    }

    /** Hidden; [PodsLink.isConnected] has opened BluetoothDevice's hidden calls. */
    private fun battery(device: BluetoothDevice): Int? = runCatching {
        BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(device) as Int
    }.getOrNull()?.takeIf { it in 0..100 }
}
