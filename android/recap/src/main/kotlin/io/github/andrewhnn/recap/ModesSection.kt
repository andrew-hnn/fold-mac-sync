package io.github.andrewhnn.recap

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.delay

/**
 * Which Samsung Modes pause the watch's automatic recording. Modes sync between the Fold and the watch, so the
 * names seen here are the names the watch sees. Unchecked modes are remembered as "ignored"; a mode the list
 * doesn't know yet pauses recording until you uncheck it.
 */
object QuietPrefs {
    const val ENABLED = "quiet_enabled"
    const val DND = "quiet_dnd"
    const val IGNORE = "quiet_ignore"
    private const val KNOWN = "quiet_known"
    /** Modes seen on the Fold; custom ones get added when you switch them on (or by name below). */
    private val DEFAULTS = setOf("Sleep", "Work", "Personal", "Game", "Theatre")

    private fun prefs(ctx: Context) = RecapProcessor.prefs(ctx)
    fun known(ctx: Context): Set<String> = DEFAULTS + prefs(ctx).getStringSet(KNOWN, emptySet()).orEmpty()
    fun add(ctx: Context, name: String) {
        if (name.isBlank()) return
        prefs(ctx).edit().putStringSet(KNOWN, prefs(ctx).getStringSet(KNOWN, emptySet()).orEmpty() + name.trim()).apply()
    }

    /** The mode that is on right now: a Samsung setting, not public API, so it may disappear in an update. */
    fun active(ctx: Context): String? {
        val cr = ctx.contentResolver
        if (Settings.Global.getInt(cr, "mode_enabled", 0) != 1) return null
        return Settings.Global.getString(cr, "mode_display_name")?.takeIf { it.isNotBlank() }
    }

    fun learn(ctx: Context) { active(ctx)?.let { add(ctx, it) } }

    fun push(ctx: Context, enabled: Boolean, dnd: Boolean, ignore: Set<String>) {
        val req = PutDataMapRequest.create("/recap/quiet").apply {
            dataMap.putBoolean("enabled", enabled)
            dataMap.putBoolean("dnd", dnd)
            dataMap.putStringArray("ignore", ignore.sorted().toTypedArray())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(ctx.applicationContext).putDataItem(req)
    }
}

@Composable
fun ModesSection() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = RecapProcessor.prefs(ctx)
    var enabled by remember { mutableStateOf(prefs.getBoolean(QuietPrefs.ENABLED, true)) }
    var dnd by remember { mutableStateOf(prefs.getBoolean(QuietPrefs.DND, true)) }
    var ignore by remember { mutableStateOf(prefs.getStringSet(QuietPrefs.IGNORE, emptySet()).orEmpty().toSet()) }
    var known by remember { mutableStateOf(QuietPrefs.known(ctx)) }
    var active by remember { mutableStateOf(QuietPrefs.active(ctx)) }
    var newName by remember { mutableStateOf("") }

    // Learn custom modes as you switch them on while this screen is open.
    DisposableEffect(Unit) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                QuietPrefs.learn(ctx)
                known = QuietPrefs.known(ctx)
                active = QuietPrefs.active(ctx)
            }
        }
        QuietPrefs.learn(ctx)
        known = QuietPrefs.known(ctx)
        ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor("mode_display_name"), false, observer)
        ctx.contentResolver.registerContentObserver(Settings.Global.getUriFor("mode_enabled"), false, observer)
        onDispose { ctx.contentResolver.unregisterContentObserver(observer) }
    }
    // Saved and synced to the watch shortly after any change.
    LaunchedEffect(enabled, dnd, ignore) {
        delay(600)
        prefs.edit().putBoolean(QuietPrefs.ENABLED, enabled).putBoolean(QuietPrefs.DND, dnd).putStringSet(QuietPrefs.IGNORE, ignore).apply()
        QuietPrefs.push(ctx, enabled, dnd, ignore)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Pause recording during modes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(enabled, { enabled = it })
            }
            Text("Automatic recording on the watch skips its listening checks while a checked mode is on. " +
                "Recaps you start by hand always record.", style = MaterialTheme.typography.bodySmall)
            if (enabled) {
                Text(active?.let { "On now: $it" } ?: "No mode is on right now.", style = MaterialTheme.typography.labelMedium)
                known.sorted().forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { ignore = if (name in ignore) ignore - name else ignore + name }) {
                        Checkbox(name !in ignore, { ignore = if (it) ignore - name else ignore + name })
                        Text(name)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { dnd = !dnd }) {
                    Checkbox(dnd, { dnd = it })
                    Text("Do Not Disturb, Theater and Sleep when no mode is on")
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(newName, { newName = it }, label = { Text("Add a mode by name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton({
                        QuietPrefs.add(ctx, newName); known = QuietPrefs.known(ctx); newName = ""
                    }, enabled = newName.isNotBlank()) { Text("Add") }
                }
            }
        }
    }
}
