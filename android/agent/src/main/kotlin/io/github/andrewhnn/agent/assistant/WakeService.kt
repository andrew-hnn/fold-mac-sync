package io.github.andrewhnn.agent.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import io.github.andrewhnn.agent.Mic
import io.github.andrewhnn.agent.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Listens for "Okay Agent" and "Hello Agent" with a small model on the phone, and opens the card. Nothing is stored or sent. It only
 * listens while the phone is on and unlocked: a locked phone can't work in apps, and the model would keep it awake.
 *
 * Android's low-power hotword chip is closed to apps that didn't come with the phone, so this uses the normal microphone and its green dot.
 */
class WakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) = update()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val changes = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
        ContextCompat.registerReceiver(this, screen, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == OFF) {
            set(this, false)
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: SecurityException) {
            Log.w(TAG, "No microphone for the wake words", e)
            stopSelf()
            return START_NOT_STICKY
        }
        update()
        return START_NOT_STICKY
    }

    private fun update() {
        val on = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!on) { job?.cancel(); job = null }
        else if (job?.isActive != true) job = scope.launch {
            try { listen() } catch (e: CancellationException) { throw e } catch (e: Throwable) { Log.w(TAG, "Listening for the wake words failed", e); stopSelf() }
        }
    }

    private suspend fun listen() {
        val spotter = KeywordSpotter(assets, KeywordSpotterConfig(
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(encoder = "wake/encoder.onnx", decoder = "wake/decoder.onnx", joiner = "wake/joiner.onnx"),
                tokens = "wake/tokens.txt", numThreads = 1,
            ),
            keywordsFile = "wake/keywords.txt",
        ))
        try {
            while (true) {
                // The card has the microphone now.
                Mic.busy.first { !it }
                if (hear(spotter)) AssistantService.show()
            }
        } finally { spotter.release() }
    }

    /** True when the wake words were said, false when [Mic] needs the microphone for something else. */
    @SuppressLint("MissingPermission")
    private suspend fun hear(spotter: KeywordSpotter): Boolean {
        val size = maxOf(AudioRecord.getMinBufferSize(Mic.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), Mic.RATE * 2)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Mic.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        val stream = spotter.createStream("")
        try {
            recorder.startRecording()
            val part = ShortArray(Mic.RATE / 10)
            while (!Mic.busy.value) {
                currentCoroutineContext().ensureActive()
                val n = recorder.read(part, 0, part.size)
                if (n <= 0) error("Recording failed ($n)")
                stream.acceptWaveform(FloatArray(n) { part[it] / 32_768f }, Mic.RATE)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    if (spotter.getResult(stream).keyword.isNotEmpty()) return true
                }
            }
            return false
        } finally {
            recorder.release()
            stream.release()
        }
    }

    override fun onDestroy() {
        unregisterReceiver(screen)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Okay Agent", NotificationManager.IMPORTANCE_MIN))
        val off = PendingIntent.getService(this, 0, Intent(this, WakeService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Say “Okay Agent”")
            .setContentText("Listens on this phone while it’s unlocked")
            .addAction(Notification.Action.Builder(null as Icon?, "Turn off", off).build())
            .build()
    }

    companion object {
        private const val TAG = "AgentWake"
        private const val OFF = "off"
        private const val CHANNEL = "wake"
        private const val NOTIFICATION = 40

        /** Whether the user turned it on. */
        fun wanted(ctx: Context) = ctx.getSharedPreferences("wake", MODE_PRIVATE).getBoolean("on", false)

        fun set(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("wake", MODE_PRIVATE).edit().putBoolean("on", on).apply()
            if (!on) stop(ctx) else if (AssistantService.ready) start(ctx)
        }

        /** Needs the microphone permission, or Android ends the app for a microphone service that may not listen. */
        fun start(ctx: Context) {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, WakeService::class.java))
            } catch (e: IllegalStateException) { Log.w(TAG, "Android didn't let the wake words start", e) }
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, WakeService::class.java)) }
    }
}
