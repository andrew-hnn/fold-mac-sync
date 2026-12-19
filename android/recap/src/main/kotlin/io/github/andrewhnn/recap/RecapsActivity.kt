package io.github.andrewhnn.recap

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import io.github.andrewhnn.models.speech.EngineStatus
import io.github.andrewhnn.models.speech.ModelStore

import android.Manifest
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.material3.ToggleButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrewhnn.recap.ui.RecapTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Tabs: Summaries (by day, then topic) and Recordings (audio with its transcript attached).
 * Unfolded / tablet widths show list and detail side by side; the cover screen shows one pane at a time.
 */
class RecapsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The on-device recogniser checks the caller's RECORD_AUDIO even when audio comes from a file.
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
        Background.ensure(this)
        val recapPrefs = RecapProcessor.prefs(this)
        if (!recapPrefs.getBoolean("batteryTimingApplied", false)) {
            recapPrefs.edit().putInt("probeSec", 8).putInt("gapSec", 240)
                .putBoolean("batteryTimingApplied", true).apply()
        }
        WatchSync.syncSchedule(this)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) Player.stop()
        })
        setContent { RecapTheme { RecapsApp() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecapsApp() {
    val ctx = LocalContext.current
    val tick by RecapProcessor.changes.collectAsState()
    var recaps by remember { mutableStateOf(RecapStore.all(ctx)) }
    LaunchedEffect(tick) { recaps = RecapStore.all(ctx) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    // Same rule as Fold Review: two panes from 438 dp (half of the unfolded Fold), one pane on the cover screen.
    val widthDp = LocalConfiguration.current.screenWidthDp
    val wide = widthDp >= 438
    val recordings = remember(recaps) { recaps.filter { RecapStore.audio(ctx, it.id).isNotEmpty() } }
    val shown = if (tab == 0) recaps else recordings
    val current = shown.firstOrNull { it.id == openId } ?: if (wide) shown.firstOrNull() else null
    BackHandler(settings || (!wide && openId != null)) { if (settings) settings = false else { Player.stop(); openId = null } }
    if (settings) { SettingsScreen(onBack = { settings = false }); return }
    fun delete(r: Recap) { Player.stop(); RecapStore.delete(ctx, r.id); openId = null; recaps = RecapStore.all(ctx) }
    val detail: @Composable (Recap) -> Unit = { r ->
        if (tab == 0) SummaryDetail(r, onRecording = { tab = 1; openId = r.id }, onDelete = { delete(r) })
        else RecordingDetail(r, onDelete = { delete(r) })
    }
    val showingDetail = !wide && current != null
    Scaffold(topBar = {
        Column {
            TopAppBar(
                title = { Text(if (showingDetail) "" else "Recaps") },
                navigationIcon = { if (showingDetail) IconButton({ Player.stop(); openId = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    if (current != null && (wide || showingDetail)) {
                        if (current.allParts().size == 1 && RecapStore.audio(ctx, current.id).isNotEmpty()) IconButton({ RecapProcessor.process(ctx, current.id, RecapStore.audio(ctx, current.id).size) }) { Icon(Icons.Rounded.Refresh, "Redo transcript and summary") }
                        IconButton({ delete(current) }) { Icon(Icons.Rounded.Delete, "Delete") }
                    }
                    androidx.compose.material3.FilledTonalIconButton({ settings = true }) { Icon(Icons.Rounded.Settings, "Settings") }
                })
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                showingDetail -> detail(current!!)
                wide -> Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // List pane = 40% of the window, clamped to 168..320 dp (Fold Review's list pane).
                    androidx.compose.material3.Surface(Modifier.width((widthDp * 0.4f).coerceIn(168f, 320f).dp).fillMaxSize(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Box(Modifier.fillMaxSize()) {
                            RecapList(tab, shown, current?.id) { openId = it.id }
                            TabPill(tab, { tab = it; Player.stop() }, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(12.dp))
                        }
                    }
                    androidx.compose.material3.Surface(Modifier.weight(1f).fillMaxSize(),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        if (current != null) detail(current) else Empty()
                    }
                }
                else -> Box(Modifier.fillMaxSize()) {
                    RecapList(tab, shown, null) { openId = it.id }
                    TabPill(tab, { tab = it; Player.stop() }, Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(16.dp))
                }
            }
        }
    }
}

/** Bottom pill (Material 3 Expressive floating toolbar): the active view is a toggle button that shows its label. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TabPill(tab: Int, onTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    HorizontalFloatingToolbar(expanded = true, modifier = modifier) {
        PillItem(tab == 0, Icons.Rounded.AutoAwesome, "Summaries") { onTab(0) }
        PillItem(tab == 1, Icons.Rounded.GraphicEq, "Recordings") { onTab(1) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PillItem(selected: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    ToggleButton(checked = selected, onCheckedChange = { onClick() }) {
        Icon(icon, if (selected) null else label)
        AnimatedVisibility(selected,
            enter = expandHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = shrinkHorizontally(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec())) {
            Text(label, Modifier.padding(start = 8.dp), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Empty() = Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Box(Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    Text("No recaps yet", style = MaterialTheme.typography.headlineSmall)
    Text("Start a recap on your watch. Summaries show up here when you stop it, and sync back to the watch.",
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

private fun dayOf(r: Recap): LocalDate = Instant.ofEpochMilli(r.endedAt).atZone(ZoneId.systemDefault()).toLocalDate()
private fun dayLabel(d: LocalDate): String {
    val today = LocalDate.now()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
    }
}
private fun whenText(r: Recap) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.endedAt))
private fun timeText(r: Recap) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.endedAt))
private fun titleOf(r: Recap) = WatchSync.title(r).ifBlank { if (r.error != null) "Recap needs attention" else "Recap" }
private fun clock(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

/** Summaries: day headers (newest first), topic subheaders inside each day. Recordings: day headers, newest first. */
@Composable
private fun RecapList(tab: Int, items: List<Recap>, selected: String?, onOpen: (Recap) -> Unit) {
    if (items.isEmpty()) { Empty(); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp)) {
        items.groupBy(::dayOf).toSortedMap(compareByDescending { it }).forEach { (day, ofDay) ->
            item(key = "day$day") {
                Text(dayLabel(day), Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.primary)
            }
            if (tab == 0) {
                ofDay.groupBy(WatchSync::topic).entries.sortedByDescending { e -> e.value.maxOf { it.endedAt } }.forEach { (topic, rs) ->
                    item(key = "topic$day$topic") {
                        Text(topic.uppercase(), Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = 0.8.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    itemsIndexed(rs, key = { _, r -> "s${r.id}" }) { i, r -> SummaryRow(r, i, r.id == selected, onOpen) }
                }
            } else itemsIndexed(ofDay, key = { _, r -> "r${r.id}" }) { i, r -> RecordingRow(r, i, r.id == selected, onOpen) }
        }
    }
}

/** A distinct, colored surface for each recap; selected items use the strongest accent. */
@Composable
private fun RecapCard(index: Int, selected: Boolean, onClick: () -> Unit, overline: String? = null,
                       supporting: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (container, foreground) = when {
        selected -> scheme.primary to scheme.onPrimary
        index % 3 == 0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        index % 3 == 1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = container, contentColor = foreground)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            overline?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = foreground.copy(alpha = 0.8f)) }
            content()
            supporting?.invoke()
        }
    }
}

@Composable
private fun SummaryRow(r: Recap, index: Int, selected: Boolean, onOpen: (Recap) -> Unit) =
    RecapCard(index, selected, { onOpen(r) }, overline = "${timeText(r)} · ${r.minutes} min", supporting = {
        val preview = WatchSync.body(r).ifBlank { r.error.orEmpty() }.replace('\n', ' ')
        if (preview.isNotBlank()) Text(preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }) { Text(titleOf(r), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMediumEmphasized) }

@Composable
private fun RecordingRow(r: Recap, index: Int, selected: Boolean, onOpen: (Recap) -> Unit) =
    RecapCard(index, selected, { onOpen(r) }, supporting = {
        Text(listOf(WatchSync.title(r).ifBlank { null }, if (r.transcript.isNotBlank()) "Transcript attached" else "No transcript")
            .filterNotNull().joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }) { Text("${timeText(r)} · ${r.minutes} min", style = MaterialTheme.typography.titleMediumEmphasized) }

/** To-do lines in bold, bullets as dots, so the summary scans like Siri's. */
private fun formatBody(body: String): androidx.compose.ui.text.AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
    body.lines().forEachIndexed { i, raw ->
        if (i > 0) append("\n")
        val line = raw.trimEnd()
        when {
            line.trimStart().startsWith("To do", ignoreCase = true) ->
                withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append(line) }
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> append("\u2022  " + line.trimStart().drop(2))
            else -> append(line)
        }
    }
}

/** Summary only; the audio and transcript are one tap away on the Recordings tab. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SummaryDetail(r: Recap, onRecording: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val regen by RegenSummary.running.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Text(WatchSync.topic(r).uppercase(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = 0.8.sp),
                color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(titleOf(r), style = MaterialTheme.typography.headlineMediumEmphasized)
            Spacer(Modifier.height(4.dp))
            Text("${whenText(r)} · ${r.minutes} min", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val body = WatchSync.body(r)
        if (body.isNotBlank()) item { Text(formatBody(body), style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)) }
        r.error?.let { item { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (r.allParts().size == 1 && r.transcript.isNotBlank()) Button({ RegenSummary.run(ctx, r) }, enabled = regen == null, shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.ContentPadding) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (regen == r.id) "Regenerating…" else "Regenerate summary", style = MaterialTheme.typography.labelLarge)
                }
                if (regen == r.id) androidx.compose.material3.ContainedLoadingIndicator(Modifier.size(40.dp))
            }
            if (r.transcript.isNotBlank()) Text("Regenerating writes a new summary from the transcript text, not from the audio.",
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (r.allParts().size > 1) item {
            Text("${r.allParts().size} conversations combined", style = MaterialTheme.typography.titleSmall)
            TextButton({ RecapStore.undoMerge(ctx, r); Player.stop(); RecapProcessor.changes.value++ }) {
                Text("Undo merge")
            }
        }
        if (RecapStore.audio(ctx, r.id).isNotEmpty()) item {
            FilledTonalButton(onRecording, shapes = ButtonDefaults.shapes()) { Text("Open recording and transcript", style = MaterialTheme.typography.labelLarge) }
        }
        item { Spacer(Modifier.height(96.dp)) }
    }
}

/** The stored audio with a seekable player, and the transcript attached below it. */
@Composable
private fun RecordingDetail(r: Recap, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val parts = r.allParts()
    val chunksByPart = remember(r.id, r.endedAt) { parts.map { RecapStore.audioPart(ctx, it.id) } }
    LaunchedEffect(r.id, r.endedAt) { if (chunksByPart.any { it.isNotEmpty() }) Player.load(r.id, chunksByPart) }
    androidx.compose.runtime.DisposableEffect(r.id) { onDispose { Player.stop() } }
    val st by Player.state.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Text(whenText(r), style = MaterialTheme.typography.headlineMediumEmphasized)
            Spacer(Modifier.height(4.dp))
            Text("${r.minutes} min recording", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            val mine = st.id == r.id
            Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Slider(value = if (mine && st.durMs > 0) st.posMs.toFloat() / st.durMs else 0f,
                        onValueChange = { if (mine) Player.seekTo((it * st.durMs).toLong()) })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(clock(if (mine) st.posMs else 0), style = MaterialTheme.typography.labelLarge)
                        Text(clock(if (mine) st.durMs else 0), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconButton({ Player.seekTo(st.posMs - 10_000) }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds") }
                        val playing = mine && st.playing
                        FilledIconToggleButton(checked = playing, onCheckedChange = { Player.toggle() },
                            modifier = Modifier.padding(horizontal = 12.dp).size(IconButtonDefaults.mediumContainerSize(IconButtonDefaults.IconButtonWidthOption.Wide)),
                            shapes = IconButtonDefaults.toggleableShapes()) {
                            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play",
                                Modifier.size(IconButtonDefaults.mediumIconSize))
                        }
                        IconButton({ Player.seekTo(st.posMs + 10_000) }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
                    }
                }
            }
        }
        if (parts.size > 1) items(parts.size) { index ->
            val part = parts[index]
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(part.endedAt))
            TextButton({ if (st.id == r.id) Player.seekTo(st.partStartsMs.getOrElse(index) { 0L }) }) {
                Text("Part ${index + 1} · $time · ${part.minutes} min")
            }
        }
        item {
            Text("Transcript", style = MaterialTheme.typography.titleMediumEmphasized)
            Spacer(Modifier.height(4.dp))
            Text("The summary is written from this transcript, so recognition errors here can carry into the recap.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item { androidx.compose.foundation.text.selection.SelectionContainer {
            Text(r.transcript.ifBlank { "No transcript." }, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                color = if (r.transcript.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        } }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val snippetCount by SnippetStore.count.collectAsState()
    LaunchedEffect(ctx) { withContext(Dispatchers.IO) { SnippetStore.refresh(ctx) } }
    val prefs = RecapProcessor.prefs(ctx)
    var key by remember { mutableStateOf(prefs.getString("anthropic_key", "").orEmpty()) }
    var lang by remember { mutableStateOf(prefs.getString("language", "").orEmpty()) }
    var auto by remember { mutableStateOf(prefs.getBoolean("autoListen", true)) }
    var probe by remember { mutableStateOf(prefs.getInt("probeSec", 8).toString()) }
    var gap by remember { mutableStateOf((prefs.getInt("gapSec", 240) / 60).toString()) }
    var diagnosticsUntil by remember { mutableStateOf(prefs.getLong("diagnosticsUntil", 0L)) }
    val diagnosticsOn = diagnosticsUntil > System.currentTimeMillis()
    LaunchedEffect(diagnosticsUntil) {
        if (diagnosticsUntil > 0L) {
            delay((diagnosticsUntil - System.currentTimeMillis()).coerceAtLeast(0L))
            diagnosticsUntil = 0L
            prefs.edit().remove("diagnosticsUntil").apply()
            WatchSync.syncSchedule(ctx)
        }
    }
    // Automatic listening and its timing sync to the watch by themselves shortly after they change.
    LaunchedEffect(auto, probe, gap) {
        delay(800)
        prefs.edit().putBoolean("autoListen", auto)
            .putInt("probeSec", (probe.toIntOrNull() ?: 8).coerceIn(3, 60))
            .putInt("gapSec", ((gap.toIntOrNull() ?: 4) * 60).coerceIn(60, 1800)).apply()
        WatchSync.syncSchedule(ctx)
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        })
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(lang, { lang = it; prefs.edit().putString("language", it.trim().ifEmpty { null }).apply() },
                    label = { Text("Fallback transcription language (blank = phone's, e.g. en-US, vi-VN)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Listen for conversations", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text("The watch checks the mic briefly all day and keeps recording only while people talk.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.Switch(auto, { auto = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(probe, { probe = it.filter(Char::isDigit) }, label = { Text("Listen (s)") },
                        singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(gap, { gap = it.filter(Char::isDigit) }, label = { Text("Every (min)") },
                        singleLine = true, modifier = Modifier.weight(1f))
                }
                Text("Listen = seconds per check, Every = minutes between checks. Changes sync to the watch automatically.",
                    style = MaterialTheme.typography.bodySmall)
            }
            item { ModesSection() }
            item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Diagnostic WAV uploads")
                        Text("Saves and sends short probe clips for 30 minutes.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(diagnosticsOn, { enabled ->
                        diagnosticsUntil = if (enabled) System.currentTimeMillis() + 30 * 60_000L else 0L
                        prefs.edit().putLong("diagnosticsUntil", diagnosticsUntil).apply()
                        WatchSync.syncSchedule(ctx)
                    })
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Saved snippets: $snippetCount")
                    TextButton(
                        onClick = { scope.launch(Dispatchers.IO) { SnippetStore.clear(ctx) } },
                        enabled = snippetCount > 0,
                    ) { Text("Clear") }
                }
            }
            item {
                OutlinedTextField(key, { key = it; prefs.edit().putString("anthropic_key", it.trim()).apply() },
                    label = { Text("Claude API key (fallback summaries)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            }
            item {
                SpeechSettings()
            }
            item {
                var ai by remember { mutableStateOf("Checking on-device AI…") }
                val scope = rememberCoroutineScope()
                LaunchedEffect(lang) {
                    ai = OnDevice.status(lang.ifBlank { Locale.getDefault().toLanguageTag() })
                    Log.i("RecapOnDevice", ai.replace('\n', ';'))
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("On-device AI", style = MaterialTheme.typography.titleSmall)
                        Text(ai, style = MaterialTheme.typography.bodySmall)
                        var g by remember { mutableStateOf(Gemma.also { it.finishDownload(ctx) }.status(ctx)) }
                        LaunchedEffect(Unit) { while (true) { delay(3000); Gemma.finishDownload(ctx); g = Gemma.status(ctx) } }
                        Text(g, style = MaterialTheme.typography.bodySmall)
                        if (!Gemma.available(ctx) && !g.contains("downloading"))
                            TextButton({ Gemma.download(ctx); g = Gemma.status(ctx) }) { Text("Download Gemma 4 (2.6 GB, listens to audio on the phone)") }
                        TextButton({
                            scope.launch {
                                val l = lang.ifBlank { Locale.getDefault().toLanguageTag() }
                                ai = "Downloading…"
                                val log = OnDevice.download(l)
                                Log.i("RecapOnDevice", log.replace('\n', ';'))
                                ai = OnDevice.status(l) + "\n" + log.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()
                            }
                        }) { Text("Download ML Kit models") }
                    }
                }
            }
            item {
                // A new package or a reinstall starts battery-limited; background processing then gets cut off.
                val pm = ctx.getSystemService(android.os.PowerManager::class.java)
                var unrestricted by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
                LaunchedEffect(Unit) { while (true) { delay(2000); unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName) } }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Background running", style = MaterialTheme.typography.titleSmallEmphasized)
                        Text(if (unrestricted) "Battery: unrestricted. Recap can process recordings in the background."
                            else "Battery: optimised. Android may stop Recap from processing recordings in the background.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!unrestricted) FilledTonalButton({
                            runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                android.net.Uri.parse("package:${ctx.packageName}"))) }
                        }, shapes = ButtonDefaults.shapes()) { Text("Allow background running") }
                    }
                }
            }
            item { TextButton({ WatchSync.pushAll(ctx) }) { Text("Resend all recaps to the watch") } }
        }
    }
}

@Composable
private fun SpeechSettings() {
    val ctx = LocalContext.current
    val prefs = RecapProcessor.prefs(ctx)
    val scope = rememberCoroutineScope()
    var variant by remember { mutableStateOf(prefs.getString(Speech.VARIANT, null) ?: "int8") }
    var language by remember { mutableStateOf(prefs.getString(Speech.LANGUAGE, null) ?: "auto") }
    var store by remember(variant) { mutableStateOf<ModelStore?>(null) }
    var status by remember(variant) { mutableStateOf<EngineStatus?>(null) }
    var size by remember(variant) { mutableStateOf(0L) }
    var timing by remember { mutableStateOf("") }
    LaunchedEffect(variant) {
        val model = try {
            withContext(Dispatchers.IO) { Speech.store(ctx, variant) }
        } catch (e: IllegalStateException) {
            status = EngineStatus.Failed(e.message ?: "Storage unavailable")
            return@LaunchedEffect
        }
        store = model
        while (true) {
            val snapshot = withContext(Dispatchers.IO) { model.status to model.sizeBytes() }
            status = snapshot.first
            size = snapshot.second
            timing = prefs.getString(Speech.TIMING, "").orEmpty()
            delay(750)
        }
    }
    val downloading = status is EngineStatus.Downloading
    val description = when (val s = status) {
        is EngineStatus.Ready -> "Ready ${s.backend.name.replace('_', ' ')}"
        is EngineStatus.Downloading -> "Downloading ${s.progress}%"
        is EngineStatus.Failed -> "Failed · ${s.message}"
        EngineStatus.NotDownloaded -> "Not downloaded"
        null -> "Checking…"
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Speech engine", style = MaterialTheme.typography.titleSmall)
            Text("Whisper · $description · ${size / 1000000} MB on disk", style = MaterialTheme.typography.bodySmall)
            Row {
                for ((id, label) in listOf("int8" to "Int8", "q4" to "Compact (q4)")) {
                    TextButton({
                        variant = id
                        prefs.edit().putString(Speech.VARIANT, id).apply()
                    }, enabled = !downloading) { Text(if (variant == id) "✓ $label" else label) }
                }
            }
            Row {
                TextButton({
                    if (downloading) store?.cancel() else ctx.startForegroundService(
                        android.content.Intent(ctx, SpeechDownloadService::class.java).putExtra(Speech.VARIANT, variant))
                }, enabled = store != null && status != null && status !is EngineStatus.Ready) {
                    Text(if (downloading) "Cancel" else "Download")
                }
                TextButton({
                    val selected = store
                    scope.launch { selected?.delete() }
                }, enabled = !downloading && size > 0) { Text("Delete") }
            }
            Text("Speech language", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for ((id, label) in listOf("auto" to "Auto", "vi" to "Vietnamese", "en" to "English")) {
                    TextButton({
                        language = id
                        prefs.edit().putString(Speech.LANGUAGE, id).apply()
                    }) { Text(if (language == id) "✓ $label" else label) }
                }
            }
            if (timing.isNotEmpty()) Text(timing, Modifier.horizontalScroll(rememberScrollState()),
                maxLines = 1, style = MaterialTheme.typography.bodySmall)
        }
    }
}
