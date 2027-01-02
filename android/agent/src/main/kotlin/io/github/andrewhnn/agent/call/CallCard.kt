package io.github.andrewhnn.agent.call

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.telephony.TelephonyManager
import android.util.Log
import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.suggest.Floating
import io.github.andrewhnn.agent.suggest.Suggest
import io.github.andrewhnn.agent.ui.CallView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Android tells this about every phone call while the user has the card on. Only the system can send it. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> Calls.State.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> Calls.State.TALKING
            else -> Calls.State.IDLE
        }
        // Agent reads the number for the card only, and it isn't logged.
        @Suppress("DEPRECATION") val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        val job = CallCard.on(ctx.applicationContext, state, number) ?: return
        // Android may stop Agent's process as soon as this returns, before the card is there.
        val pending = goAsync()
        job.invokeOnCompletion { pending.finish() }
    }
}

/** The card about the other side of a phone call, over the Phone app. It has nothing to do with the sound of the call. Only for the main thread. */
object CallCard {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val calls = Calls()
    private var looking: Job? = null
    private var up: Up? = null

    private class Up(val found: Caller.Found) {
        /** Nothing about the caller stands on a locked phone, unless the user wants that. */
        var hidden by mutableStateOf(true)
        lateinit var card: Floating
        /** From the top of the screen, in pixels. */
        var y = 0
        /** Where it was when the user took hold of it. */
        var grabbed = 0
        var watch: Job? = null
    }

    /** What the user chose. */
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("call", Context.MODE_PRIVATE)
    fun wanted(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun want(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("on", on).apply(); if (!on) close() }
    fun locked(ctx: Context) = prefs(ctx).getBoolean("locked", false)
    fun locked(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("locked", on).apply()

    val PERMISSIONS = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS)
    /** Without the first two, Android doesn't say who calls. */
    fun allowed(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** The work that this change started, or null. */
    fun on(ctx: Context, state: Calls.State, number: String?): Job? {
        val onCall = ctx.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_IN_CALL
        return when (val next = calls.on(state, number, onCall)) {
            Calls.Do.Keep -> null
            Calls.Do.Close -> { close(); null }
            is Calls.Do.Show -> { close(); if (!wanted(ctx) || !Suggest.allowed(ctx)) null else scope.launch { show(ctx, next.number) }.also { looking = it } }
        }
    }

    private suspend fun show(ctx: Context, number: String) {
        val found = withTimeoutOrNull(LOOK_MS) { withContext(Dispatchers.IO) { Caller.look(ctx, number) } } ?: return
        show(ctx, found)
    }

    /** Also for the phone test, with made-up facts. */
    fun show(ctx: Context, found: Caller.Found) {
        close()
        val u = Up(found)
        u.hidden = hides(ctx)
        u.card = Floating(ctx) {
            CallView(found.name, found.company, found.facts, u.hidden, most = u.card.dp(u.card.screen.height() * 2 / 5).dp, onClose = ::close, onGrab = { u.grabbed = u.y }, onDrag = { move(u, it) })
        }
        u.y = u.card.screen.height() * 3 / 10
        up = u
        u.card.blank = { Log.w(TAG, "No card: Android drew nothing"); if (up === u) close() }
        if (!put(u)) return
        u.watch = scope.launch {
            // Unlocked or locked meanwhile, or folded.
            var size = u.card.screen
            while (true) {
                delay(WATCH_MS)
                hides(ctx).let { if (it != u.hidden) { u.hidden = it; u.card.stir() } }
                val now = u.card.screen
                if (now != size) { u.y = u.y * now.height() / size.height().coerceAtLeast(1); size = now; if (!put(u)) return@launch }
            }
        }
    }

    private fun hides(ctx: Context) = !locked(ctx) && ctx.getSystemService(KeyguardManager::class.java).isDeviceLocked

    private fun move(u: Up, by: Float) {
        if (up !== u) return
        u.y = (u.grabbed + by.toInt()).coerceIn(0, (u.card.screen.height() - u.card.px(120)).coerceAtLeast(0))
        put(u)
    }

    /** The permission to show windows can go at any time. */
    private fun put(u: Up): Boolean = try {
        u.card.put(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, u.y, width = minOf(u.card.px(400), u.card.screen.width() - u.card.px(24)), locked = true)
        true
    } catch (e: RuntimeException) {
        if (e is CancellationException) throw e
        Log.w(TAG, "No window: ${e.javaClass.simpleName}")
        if (up === u) close()
        false
    }

    fun close() {
        looking?.cancel()
        looking = null
        val u = up ?: return
        up = null
        u.watch?.cancel()
        u.card.close()
    }

    /** For the phone test. Nobody real. */
    val SAMPLE = Caller.Found("Linh Example", "Example Studio", listOf(
        Fact(Fact.Kind.NOTE, "Prefers a call after 5. Has the spare key.", "Your note in Contacts"),
        Fact(Fact.Kind.EVENT, "Fri 8 Jan, 14:00 to 15:00: Coffee with Linh Example, at Example Street 1", "Your calendar"),
        Fact(Fact.Kind.PAGE, "Can we move it to Friday?", "Chat, 2 hours ago"),
        Fact(Fact.Kind.CALL, "You last spoke 3 days ago, for 4 minutes", "Your call history"),
    ))

    private const val TAG = "AgentCall"
    /** A receiver has 10 seconds. */
    private const val LOOK_MS = 7_000L
    private const val WATCH_MS = 700L
}
