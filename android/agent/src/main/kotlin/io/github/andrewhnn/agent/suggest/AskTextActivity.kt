package io.github.andrewhnn.agent.suggest

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.agent.MainActivity
import io.github.andrewhnn.agent.task.Event
import io.github.andrewhnn.agent.ui.AgentTheme
import io.github.andrewhnn.agent.ui.BeVietnam
import io.github.andrewhnn.agent.ui.PickActions
import io.github.andrewhnn.agent.ui.PickCard
import io.github.andrewhnn.agent.ui.Picked
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * "Ask Agent" in the menu on selected text. Any app can open it with any text, so nothing happens before the user taps something here,
 * and it says nothing back but the wording that the user chose.
 */
class AskTextActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.take(LONGEST).orEmpty()
        if (text.isBlank()) return finish()
        if (savedInstanceState == null) Aside.clear()
        enableEdgeToEdge()
        setContent { AgentTheme(BeVietnam) { Page(text, own = !intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)) } }
    }

    override fun onDestroy() {
        // Nobody would see the answer.
        if (isFinishing) { Aside.stop(this); Aside.clear() }
        super.onDestroy()
    }

    @Composable
    private fun Page(text: String, own: Boolean) {
        val state by Aside.state.collectAsState()
        val event = remember { if (own) null else Picks.event(text, LocalDateTime.now()) }
        val place = remember { if (own) null else Picks.place(text) }
        var asked by rememberSaveable { mutableStateOf<String?>(null) }
        var chosen by rememberSaveable { mutableStateOf<Aside.Way?>(null) }
        val answer = if (own) Aside.clean(state.text) else state.text
        val on = object : PickActions {
            override fun close() = finish()
            override fun calendar() { event?.let { add(it, text) } }
            override fun ride() {
                place?.let { MainActivity.request = Picks.ride(it) } ?: return
                startActivity(Intent(this@AskTextActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.PAGE, MainActivity.HOME))
                finish()
            }
            override fun ask(question: String) { asked = question; Aside.ask(this@AskTextActivity, text, question) }
            override fun rewrite(way: String) { chosen = Aside.Way.entries.first { it.label == way }.also { Aside.rewrite(this@AskTextActivity, text, it) } }
            override fun stop() = Aside.stop(this@AskTextActivity)
            override fun replace() { setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, answer)); finish() }
            override fun copy() {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From Agent", answer))
                finish()
            }
        }
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Close", onClick = ::finish).safeDrawingPadding().padding(8.dp), Alignment.BottomCenter) {
            PickCard(
                Picked(text, own, event?.line().orEmpty(), place.orEmpty(), Aside.Way.entries.map { it.label }, chosen?.label, asked, answer, state.working, state.looking, state.trouble, text.length > Aside.MOST),
                on, Modifier.widthIn(max = 480.dp).clickable(remember { MutableInteractionSource() }, null) {},
            )
        }
    }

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
        /** More than anyone reads in a card. */
        const val LONGEST = 100_000
    }
}
