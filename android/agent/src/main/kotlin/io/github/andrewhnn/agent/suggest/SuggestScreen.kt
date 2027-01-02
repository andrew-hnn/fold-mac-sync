package io.github.andrewhnn.agent.suggest

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.andrewhnn.agent.call.CallCard
import io.github.andrewhnn.agent.recall.Memory
import io.github.andrewhnn.agent.ui.SuggestActions
import io.github.andrewhnn.agent.ui.SuggestPage
import io.github.andrewhnn.agent.ui.Suggesting
import kotlinx.coroutines.delay

/** Brings [Suggest] and [SuggestPage] together. [onMemory] opens the page of the memory. */
@Composable
fun SuggestScreen(onMemory: () -> Unit, onBack: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    var now by remember { mutableStateOf(read(ctx)) }
    // The permission is given on a page of Android's own, and the user can turn an app off from a suggestion.
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = read(ctx) } }
    val calls = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { given ->
        // After two refusals Android doesn't ask any more.
        if (given.values.any { !it }) ctx.go(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        now = read(ctx)
    }
    val on = object : SuggestActions {
        override fun turn(on: Boolean) = change { Suggest.want(ctx, on) }
        override fun allow() = ctx.go(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
        override fun memory() = onMemory()
        override fun menu(on: Boolean) = change { Suggest.menu(ctx, on) }
        override fun take(app: String) = change { Suggest.quiet(ctx, app, false) }
        override fun calls(on: Boolean) = change { CallCard.want(ctx, on); if (on && !CallCard.allowed(ctx)) allowCalls() }
        override fun callsLocked(on: Boolean) = change { CallCard.locked(ctx, on) }
        override fun allowCalls() = calls.launch(CallCard.PERMISSIONS)
        private fun change(block: () -> Unit) { block(); now = read(ctx) }
    }
    SuggestPage(now, on, onBack, modifier)
}

private fun read(ctx: Context) = Suggesting(Suggest.wanted(ctx), Suggest.allowed(ctx), Memory.wanted(ctx), Suggest.menu(ctx),
    Suggest.quiet(ctx).map { it to name(ctx, it) }.sortedBy { it.second }, CallCard.wanted(ctx), CallCard.allowed(ctx), CallCard.locked(ctx))

private fun Context.go(page: String) { try { startActivity(Intent(page, Uri.fromParts("package", packageName, null))) } catch (_: ActivityNotFoundException) {} }

private fun name(ctx: Context, app: String) = try { ctx.packageManager.getApplicationInfo(app, 0).loadLabel(ctx.packageManager).toString() } catch (_: PackageManager.NameNotFoundException) { app }
