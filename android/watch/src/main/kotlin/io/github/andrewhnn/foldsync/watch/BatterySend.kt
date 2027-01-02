package io.github.andrewhnn.foldsync.watch

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.BatteryManager
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable

/**
 * Tells Bridge on the phone (android/app, watch/WatchBattery.kt) the watch's battery, as one Data Layer item. Sent on
 * a change while the unlock service runs and is awake, and by a job every half hour. The job
 * sends an unchanged level too: its time says the value is still true.
 */
object BatterySend {
    private const val JOB = 1
    private const val EVERY_MS = 30 * 60_000L
    private const val FLEX_MS = 10 * 60_000L

    private var last: Pair<Int, Boolean>? = null

    fun send(context: Context, onlyChanged: Boolean = false, done: () -> Unit = {}) {
        val battery = context.getSystemService(BatteryManager::class.java)
        val now = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) to battery.isCharging
        if (onlyChanged && now == last) return done()
        last = now
        val request = PutDataMapRequest.create("/bridge/battery").apply {
            dataMap.putInt("level", now.first)
            dataMap.putBoolean("charging", now.second)
            dataMap.putLong("at", System.currentTimeMillis())
        }.asPutDataRequest()
        Wearable.getDataClient(context).putDataItem(request).addOnCompleteListener {
            if (!it.isSuccessful) last = null
            done()
        }
    }

    /** Survives restarts. Scheduling again would start the half hour over, so only if it is missing. */
    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(context, Job::class.java)).setPeriodic(EVERY_MS, FLEX_MS).setPersisted(true).build(),
        )
        send(context)
    }

    class Job : JobService() {
        override fun onStartJob(params: JobParameters): Boolean {
            send(this) { jobFinished(params, false) }
            return true
        }

        override fun onStopJob(params: JobParameters) = false
    }
}
