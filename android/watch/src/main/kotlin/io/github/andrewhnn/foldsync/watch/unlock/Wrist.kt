package io.github.andrewhnn.foldsync.watch.unlock

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Whether the watch is on a wrist. The screen lock alone doesn't say: off the wrist, a Galaxy Watch stays
 * unlocked until its screen turns off. Runs only while the Mac asks.
 */
class Wrist(context: Context, private val changed: (worn: Boolean) -> Unit) {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val silent = Runnable { changed(false) }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            main.removeCallbacks(silent)
            changed(event.values[0] >= 1f)
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
    }

    /** Reports the current state at once, then every change. No sensor, or no word from it, counts as not worn. */
    fun start() {
        stop()
        main.postDelayed(silent, FIRST_REPORT_MS)
        sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
            ?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_FASTEST, main) }
    }

    fun stop() {
        main.removeCallbacks(silent)
        sensors.unregisterListener(listener)
    }

    private companion object {
        const val FIRST_REPORT_MS = 1_500L
    }
}
