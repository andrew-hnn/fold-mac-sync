package io.github.andrewhnn.agent.suggest

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.CalendarContract
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.andrewhnn.agent.Actions
import io.github.andrewhnn.agent.Behind
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.backGesture
import io.github.andrewhnn.agent.chat.Request
import io.github.andrewhnn.agent.recall.Private
import io.github.andrewhnn.agent.task.Event
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.ui.LEAVE_MS
import io.github.andrewhnn.agent.ui.LocalBlurred
import io.github.andrewhnn.agent.ui.Melting
import io.github.andrewhnn.agent.ui.PhoneTheme
import io.github.andrewhnn.agent.ui.PickActions
import io.github.andrewhnn.agent.ui.PickCard
import io.github.andrewhnn.agent.ui.Picked
import io.github.andrewhnn.agent.ui.Rising
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Ask Agent" in the menu on selected text. Any app can open it with any text, so nothing happens before the user taps something here,
 * and it says nothing back but the wording that the user chose.
 */
class AskTextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.take(LONGEST).orEmpty()
        if (text.isBlank()) return finish()
        mine = savedInstanceState?.getLong(MINE) ?: 0
        val app = callingActivity?.packageName.orEmpty()
        secret = Private.has(text) || app.isNotEmpty() && Private.app(app, label(app))
        enableEdgeToEdge()
        // Otherwise Android draws a strip behind the navigation bar.
        window.isNavigationBarContrastEnforced = false
        val behind = Behind(this, window).apply { io.github.andrewhnn.agent.ui.TRY = intent.getStringExtra("try").orEmpty(); if ('b' !in io.github.andrewhnn.agent.ui.TRY) begin() }
        this.behind = behind
        setContent { PhoneTheme { CompositionLocalProvider(LocalBlurred provides behind.blurred) { Page(text, own = !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false), secret) } } }
    }

    private var behind: Behind? = null

    override fun onDestroy() {
        behind?.end()
        // Nobody would see the answer.
        if (isFinishing) { Aside.stop(this, mine); Aside.clear(mine) }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(MINE, mine)
    }

    /** The number of this card's answer, because two cards can be open. */
    private var mine by mutableLongStateOf(0)

    private fun label(app: String) = try { packageManager.getApplicationInfo(app, 0).loadLabel(packageManager).toString() } catch (_: PackageManager.NameNotFoundException) { "" }

    @Composable
    private fun Page(text: String, own: Boolean, secret: Boolean) {
        val all by Aside.state.collectAsState()
        val state = Aside.of(mine, all)
        val event = remember { if (own) null else Picks.event(text, LocalDateTime.now()) }
        val place = remember { if (own) null else Picks.place(text) }
        var asked by rememberSaveable { mutableStateOf<String?>(null) }
        var chosen by rememberSaveable { mutableStateOf<Aside.Way?>(null) }
        var leaving by remember { mutableStateOf(false) }
        LaunchedEffect(leaving) { if (leaving) { delay(LEAVE_MS); finish() } }
        val pull = backGesture(true) { leaving = true }
        val answer = if (own) Aside.clean(state.text) else state.text
        val on = object : PickActions {
            override fun close() { leaving = true }
            override fun calendar() { event?.let { add(it, text) } }
            override fun ride() {
                place?.let { MainActivity.request = Request(Picks.ride(it), ready = true) } ?: return
                startActivity(Intent(this@AskTextActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.PAGE, MainActivity.HOME))
                finish()
            }
            override fun ask(question: String) { asked = question; mine = Aside.ask(this@AskTextActivity, text, question) }
            override fun rewrite(way: String) { ready(); chosen = Aside.Way.entries.first { it.label == way }.also { mine = Aside.rewrite(this@AskTextActivity, text, it) } }
            override fun stop() = Aside.stop(this@AskTextActivity, mine)
            override fun replace() = put(text, Picks.edged(text, answer))
            override fun copy() {
                clip(answer)
                finish()
            }
        }
        Rising(leaving, on::close, pull) { Melting(state.working) {
            PickCard(
                Picked(text, own, event?.line().orEmpty(), place.orEmpty(), Aside.Way.entries.map { it.label }, chosen?.label, asked, answer, state.working, state.looking, state.trouble, text.length > Aside.MOST, secret),
                on, Modifier.safeDrawingPadding().padding(20.dp).widthIn(max = 520.dp).clickable(remember { MutableInteractionSource() }, null) {},
            )
        } }
    }

    private fun clip(text: String) = clip(this, text, secret)

    /**
     * Puts [answer] in the place of the selected [text]. An app does that itself with what it gets back. A web page puts it only in the
     * place of the word that the keyboard still works on, so there Agent writes it into the field, or leaves it to be pasted. A browser's own
     * fields, such as the address bar, always get it to be pasted. When no app waits for the answer, it is left to be pasted too.
     */
    private fun put(text: String, answer: String) {
        if (putting) return
        putting = true
        val app = callingActivity?.packageName.orEmpty()
        lifecycleScope.launch {
            // The second tap of a double tap is not for the app behind.
            delay(DOUBLE_MS)
            if (Actions.browser(this@AskTextActivity, app)) {
                // The page has to be in front again: only then is it listed, and the cursor in its field. So the card goes first.
                val out = applicationContext
                val hidden = secret
                SCOPE.launch { if (page(out, app, text, answer) != 1) copied(out, answer, hidden) }
                return@launch finish()
            }
            // Android tells Agent nothing about that app as long as this window lies over all of it and takes the taps.
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            when (if (app.isEmpty()) 0 else write(this@AskTextActivity, app, text, answer) ?: 2) {
                0, 4 -> copied(this@AskTextActivity, answer, secret)
                1 -> {}
                else -> setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, answer))
            }
            finish()
        }
    }
    private var putting = false

    /** Connects to the phone while the new wording is written, so that Replace needn't wait for it. Reads nothing. */
    private fun ready() {
        if (ready?.isActive == true) return
        ready = lifecycleScope.launch(Dispatchers.IO) {
            try { Phone.use(this@AskTextActivity) { it.follow(); awaitCancellation() } } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }
    private var ready: Job? = null

    override fun onStop() {
        super.onStop()
        ready?.cancel()
    }

    /** The text looks private or comes from a private app. */
    private var secret = false

    /** Opens the calendar's own page for a new event, where the user saves it. */
    private fun add(event: Event, text: String) {
        // A whole day is counted in UTC there.
        val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.systemDefault()
        val insert = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.start.atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end.atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay)
            .putExtra(CalendarContract.Events.TITLE, event.title)
            .putExtra(CalendarContract.Events.EVENT_LOCATION, event.place)
            .putExtra(CalendarContract.Events.DESCRIPTION, text)
        try { startActivity(insert); finish() } catch (_: ActivityNotFoundException) { Toast.makeText(this, "No calendar app found", Toast.LENGTH_SHORT).show() }
    }

    private companion object {
        /** For what goes on after the card has gone. */
        val SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        fun clip(ctx: Context, text: String, secret: Boolean) = ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From Agent", text).apply {
            // Android doesn't show it on the screen then.
            if (secret) description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        })

        fun copied(ctx: Context, text: String, secret: Boolean) {
            clip(ctx, text, secret)
            Toast.makeText(ctx, "Copied. Select your text again and paste.", Toast.LENGTH_LONG).show()
        }

        /** What [io.github.andrewhnn.agent.IPhoneService.replace] says, or null when it can't be asked. */
        suspend fun write(ctx: Context, app: String, was: String, text: String): Int? = withContext(Dispatchers.IO) {
            try { if (Phone.problem() == null) Phone.use(ctx) { it.replace(app, was, text) } else null } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }

        /** The same in a browser, which can take some seconds to show its page to Agent. */
        suspend fun page(ctx: Context, app: String, was: String, text: String): Int? {
            val end = SystemClock.uptimeMillis() + PAGE_MS
            var got = write(ctx, app, was, text)
            while ((got == 3 || got == 4) && SystemClock.uptimeMillis() < end) got = write(ctx, app, was, text)
            return got
        }

        /** More than anyone reads in a card. */
        const val LONGEST = 100_000
        const val MINE = "mine"
        const val DOUBLE_MS = 300L
        /** How long to look for the field in a browser before the text is copied instead. */
        const val PAGE_MS = 5_000L
    }
}
