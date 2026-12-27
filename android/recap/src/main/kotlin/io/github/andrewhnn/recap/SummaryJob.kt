package io.github.andrewhnn.recap

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Runs when the phone is charging, idle and its battery isn't low. It hands the work to [ProcessingService],
 * a foreground service, because a job is cut off after minutes and a recap can take longer than that.
 */
class SummaryJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        if (RecapStore.pending(this).isEmpty()) return false
        val i = Intent(this, ProcessingService::class.java).putExtra(ProcessingService.EXTRA_FORCE, false)
        val started = runCatching { startForegroundService(i) }.onFailure {
            Log.w(TAG, "foreground service not allowed, summarising in the job", it)
        }.isSuccess
        if (started) return false
        // Fall back to working inside the job; Android may stop it after a few minutes, and the next window retries.
        RecapProcessor.run(this, force = false).invokeOnCompletion { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val TAG = "RecapJob"
        private const val JOB_ID = 4001

        /** Asks Android to run the job at the next charging idle window; safe to call repeatedly. */
        fun schedule(ctx: Context, delayMs: Long = 0) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, SummaryJob::class.java))
                .setMinimumLatency(delayMs)
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build()
            val r = ctx.getSystemService(JobScheduler::class.java).schedule(job)
            Log.i(TAG, "scheduled: ${if (r == JobScheduler.RESULT_SUCCESS) "ok" else "refused"}")
        }
    }
}
