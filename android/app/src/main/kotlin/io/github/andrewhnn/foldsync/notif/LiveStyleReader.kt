package io.github.andrewhnn.foldsync.notif

import android.app.Notification
import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Reads Android 16+ `Notification.ProgressStyle` and Android 17 `Notification.MetricStyle` from a posted
 * notification. The app compiles against an older SDK and the extras keys of these styles are not public,
 * so the style is recovered with `Notification.Builder.recoverBuilder` (what SystemUI does) and read
 * through its public getters by reflection. Every failure just means "no such style".
 */
internal object LiveStyleReader {
    private const val TAG = "FoldSyncLive"

    data class Progress(
        val progress: Int,
        val max: Int,
        val indeterminate: Boolean,
        val styledByProgress: Boolean,
        val segments: List<LiveMark>,
        val points: List<LiveMark>,
    )

    data class Metrics(val metrics: List<LiveMetric>, val critical: Int?)

    private fun style(context: Context, n: Notification): Any? = try {
        Notification.Builder.recoverBuilder(context, n).style
    } catch (e: Exception) {
        Log.w(TAG, "recoverBuilder failed: ${e.javaClass.simpleName}")
        null
    }

    private fun Any.get(name: String): Any? = javaClass.getMethod(name).invoke(this)
    private fun Any.int(name: String): Int = (get(name) as? Int) ?: 0

    /** Colour of a segment/point: its own colour, else its semantic style's, else null (the card accent). */
    private fun color(o: Any): Int? {
        val c = runCatching { o.int("getColor") }.getOrDefault(0)
        if (c != 0 && c != Notification.COLOR_DEFAULT) return c and 0xFFFFFF
        return LiveMessages.semanticRgb(runCatching { o.int("getSemanticStyle") }.getOrDefault(0))
    }

    /** Both styles at once (one recoverBuilder). */
    fun read(context: Context, n: Notification, template: String?): Pair<Progress?, Metrics?> {
        if (template != LiveDetect.PROGRESS_STYLE && template != METRIC_STYLE) return null to null
        val st = style(context, n) ?: return null to null
        return try {
            when (st.javaClass.name) {
                LiveDetect.PROGRESS_STYLE -> progress(st) to null
                METRIC_STYLE -> null to metrics(context, st)
                else -> null to null
            }
        } catch (e: Exception) {
            Log.w(TAG, "style read failed: ${e.javaClass.simpleName}")
            null to null
        }
    }

    private fun progress(st: Any): Progress {
        val segs = (st.get("getProgressSegments") as? List<*>).orEmpty().filterNotNull()
            .map { it.int("getLength") to color(it) }
        val pts = (st.get("getProgressPoints") as? List<*>).orEmpty().filterNotNull()
            .map { it.int("getPosition") to color(it) }
        val max = st.int("getProgressMax")
        val (s, p) = LiveMessages.marks(segs, pts, max)
        return Progress(
            progress = st.int("getProgress"),
            max = max,
            indeterminate = st.get("isProgressIndeterminate") as? Boolean ?: false,
            styledByProgress = st.get("isStyledByProgress") as? Boolean ?: true,
            segments = s,
            points = p,
        )
    }

    private fun metrics(context: Context, st: Any): Metrics {
        val list = (st.get("getMetrics") as? List<*>).orEmpty().filterNotNull()
        val critical = st.get("getCriticalMetric")
        val out = list.take(LiveMessages.METRICS_MAX).map { metric(context, it) }
        val idx = list.indexOfFirst { it === critical }.takeIf { it in out.indices }
        return Metrics(out, idx)
    }

    private fun metric(context: Context, m: Any): LiveMetric {
        val label = m.get("getLabel")?.toString().orEmpty()
        val color = LiveMessages.semanticRgb(runCatching { m.int("getSemanticStyle") }.getOrDefault(0))
        val v = m.get("getValue") ?: return LiveMetric(label, color = color)
        fun unit() = runCatching { v.get("getUnit")?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
        return when (v.javaClass.simpleName) {
            "TimeDifference" -> {
                val timer = v.get("isTimer") as? Boolean ?: false
                val zero = (v.get("getZeroTime") as? java.time.Instant)?.toEpochMilli()
                    ?: (v.get("getZeroElapsedRealtime") as? Long)?.let {
                        System.currentTimeMillis() - SystemClock.elapsedRealtime() + it
                    }
                val paused = v.get("getPausedDuration") as? java.time.Duration
                if (zero != null) {
                    LiveMetric(label, clock = if (timer) LiveClock.DOWN else LiveClock.UP, at = zero, color = color)
                } else {
                    LiveMetric(label, text = paused?.let { formatDuration(it.toMillis()) }.orEmpty(),
                        clock = LiveClock.PAUSED, color = color)
                }
            }
            "FixedText" -> LiveMetric(label, v.get("getValue")?.toString().orEmpty(), unit(), color = color)
            "FixedInt" -> LiveMetric(label, NumberFormat.getIntegerInstance().format(v.int("getValue")), unit(), color = color)
            "FixedFloat" -> {
                val f = NumberFormat.getNumberInstance().apply {
                    minimumFractionDigits = runCatching { v.int("getMinFractionDigits") }.getOrDefault(0)
                    maximumFractionDigits = runCatching { v.int("getMaxFractionDigits") }.getOrDefault(2)
                        .coerceAtLeast(minimumFractionDigits)
                }
                LiveMetric(label, f.format((v.get("getValue") as? Float ?: 0f).toDouble()), unit(), color = color)
            }
            "FixedDate" -> {
                val d = v.get("getValue") as? java.time.LocalDate
                val style = if (v.int("getFormat") == 1) FormatStyle.LONG else FormatStyle.MEDIUM
                LiveMetric(label, d?.format(DateTimeFormatter.ofLocalizedDate(style)).orEmpty(), color = color)
            }
            "FixedTime" -> {
                val t = v.get("getValue") as? java.time.LocalTime
                val fmt = android.text.format.DateFormat.getTimeFormat(context)
                val text = t?.let {
                    val cal = java.util.Calendar.getInstance().apply {
                        set(java.util.Calendar.HOUR_OF_DAY, it.hour); set(java.util.Calendar.MINUTE, it.minute)
                    }
                    fmt.format(cal.time)
                }.orEmpty()
                LiveMetric(label, text, color = color)
            }
            else -> LiveMetric(label, v.toString().take(40), color = color)
        }
    }

    /** "4:05" or "1:02:03". */
    fun formatDuration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
    }

    private const val METRIC_STYLE = LiveDetect.METRIC_STYLE
}
