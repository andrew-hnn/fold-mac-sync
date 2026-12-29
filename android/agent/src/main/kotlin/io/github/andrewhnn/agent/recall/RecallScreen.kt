package io.github.andrewhnn.agent.recall

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.andrewhnn.agent.task.Phone
import io.github.andrewhnn.agent.ui.Found
import io.github.andrewhnn.agent.ui.Recall
import io.github.andrewhnn.agent.ui.RecallActions
import io.github.andrewhnn.agent.ui.RecallPage
import io.github.andrewhnn.agent.ui.Use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Brings [Memory] and [RecallPage] together. */
@Composable
fun RecallScreen(onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by RecallService.state.collectAsState()
    var asked by rememberSaveable { mutableStateOf("") }
    /** Goes up when the memory has changed. */
    var turn by remember { mutableIntStateOf(0) }
    var recall by remember { mutableStateOf(Recall(on = Memory.wanted(ctx), screenshots = Screenshots.on(ctx))) }

    val images = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // After two refusals Android doesn't ask any more.
        if (ok) Memory.wantPictures(ctx, true) else ctx.go(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
        turn++
    }
    val notices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(recall.screenshots) {
        try { Screenshots.scan(ctx) { scope.launch { turn++ } } } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        turn++
    }
    LaunchedEffect(Unit) {
        // Pages come in while this one is open, for example beside another app.
        while (true) { delay(3_000); if (withContext(Dispatchers.IO) { Memory.of(ctx).size() } != recall.size) turn++ }
    }
    // The notification can turn it off as well.
    LaunchedEffect(asked, turn, state) {
        // While the user types, and while many screenshots come in.
        delay(200)
        recall = withContext(Dispatchers.IO) {
            val memory = Memory.of(ctx)
            memory.tidy()
            val search = Search.of(asked)
            val pages = if (asked.isBlank()) memory.find(Search(emptyList())) else memory.find(search)
            val out = Memory.leftOut(ctx).map { it to Memory.name(ctx, it) }.sortedBy { it.second }
            val before = recall.found.orEmpty().associateBy { it.id }
            recall.copy(on = Memory.wanted(ctx), screenshots = Screenshots.on(ctx), size = memory.size(), leftOut = out,
                found = pages.map { m -> found(ctx, m, if (asked.isBlank()) "" else search.line(m), before[m.id]) })
        }
    }

    val on = object : RecallActions {
        override fun turn(on: Boolean) {
            if (on) notices.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            if (on && Phone.running() && Phone.problem() != null) Phone.askPermission()
            RecallService.set(ctx, on)
            recall = recall.copy(on = on)
        }
        override fun screenshots(on: Boolean) {
            if (on && !Screenshots.allowed(ctx)) return images.launch(Screenshots.PERMISSION)
            Memory.wantPictures(ctx, on)
            turn++
        }
        override fun choose(open: Boolean) { scope.launch {
            val apps = if (!open) null else withContext(Dispatchers.IO) {
                val out = Memory.leftOut(ctx)
                ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.packageName }.distinct()
                    .map { it to Memory.name(ctx, it) }.filter { (app, name) -> app !in out && !Private.app(app, name) }.sortedBy { plain(it.second) }
            }
            recall = recall.copy(apps = apps)
        } }
        override fun search(text: String) { asked = text }
        override fun open(found: Found) { scope.launch {
            val m = withContext(Dispatchers.IO) { Memory.of(ctx).get(found.id) } ?: return@launch
            if (m.picture != null) ctx.go(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(m.picture), "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            else ctx.packageManager.getLaunchIntentForPackage(m.app)?.let { ctx.go(it) }
        } }
        override fun use(use: Use) = when (use.kind) {
            Use.Kind.COPY -> ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From Agent", use.text))
            // Stops at the dialer.
            Use.Kind.CALL -> ctx.go(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", use.text, null)))
            Use.Kind.OPEN -> ctx.go(Intent(Intent.ACTION_VIEW, Uri.parse(use.text)))
        }
        override fun forget(found: Found) = change { Memory.of(ctx).forget(found.id) }
        override fun leaveOut(app: String, out: Boolean) = change {
            Memory.leaveOut(ctx, app, out)
            if (out) recall = recall.copy(apps = recall.apps?.filter { it.first != app })
        }
        override fun forgetAll() = change { Memory.of(ctx).forgetAll() }
        private fun change(block: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { block() }; RecallService.hush(ctx); turn++ } }
    }
    RecallPage(recall.copy(asked = asked, news = when {
        !recall.on -> ""
        state.news.isEmpty() && !ctx.getSystemService(NotificationManager::class.java).areNotificationsEnabled() -> "Pages are kept, but suggestions can’t show while Agent’s notifications are off."
        else -> state.news
    }), on, onBack, modifier)
}

private suspend fun found(ctx: Context, m: Moment, line: String, before: Found?): Found {
    val uses = Clue.all(m.lines).take(6).mapNotNull { c ->
        when (c.kind) {
            Clue.Kind.PHONE -> Use("Call ${c.text}", c.text, Use.Kind.CALL)
            Clue.Kind.LINK -> Use("Open ${Uri.parse(c.text).host ?: "link"}", c.text, Use.Kind.OPEN)
            Clue.Kind.CODE, Clue.Kind.EMAIL -> Use("Copy ${c.text}", c.text, Use.Kind.COPY)
            Clue.Kind.WHEN -> null
        }
    }
    val time = DateUtils.getRelativeDateTimeString(ctx, m.time, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0)
    return Found(m.id, m.title.ifEmpty { if (m.picture != null) "Screenshot without text" else m.label }, line, "${m.label}, $time", m.lines, uses,
        before?.picture ?: m.picture?.let { Screenshots.small(ctx, it)?.asImageBitmap() }, m.picture != null, if (m.picture == null) m.app else "")
}

private fun Context.go(intent: Intent) { try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) {} }
