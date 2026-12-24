package io.github.andrewhnn.foldsync.watch

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import io.github.andrewhnn.foldsync.watch.unlock.UnlockService

/** Bridge (FoldSync in the code) on the watch. Its one feature so far is unlocking the Mac: the Mac's question when there is one, the pairing code while pairing, otherwise Lock Mac. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!UnlockService.start(this)) askPermissions.launch(UnlockService.PERMISSIONS)
        setContent { MaterialTheme { AppScaffold { Home() } } }
    }

    /** Whether the watch may freeze Bridge while the screen is off, which leaves the Mac without an answer. */
    private var mayFreeze by mutableStateOf(false)

    override fun onResume() {
        super.onResume()
        mayFreeze = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("BatteryLife") // the Mac has to reach the watch while its screen is off
    private fun askToKeepRunning() {
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            .onFailure { Log.w("FoldSyncUnlock", "no battery screen", it) }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) UnlockService.instance?.setPairing(false)
    }

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { UnlockService.start(this) }

    @Composable
    private fun Home() {
        val state by UnlockService.current.collectAsState()
        val service = UnlockService.instance
        val list = rememberScalingLazyListState()
        ScreenScaffold(scrollState = list) { padding ->
            ScalingLazyColumn(state = list, contentPadding = padding) {
                when {
                    !state.running -> {
                        title("Bridge")
                        text("Allow Nearby devices so your Mac can reach the watch.")
                        main("Allow") { askPermissions.launch(UnlockService.PERMISSIONS) }
                    }
                    state.asking -> {
                        title("Unlock your Mac?")
                        main("Unlock") { service?.answer(true) }
                        other("Not now") { service?.answer(false); finish() }
                    }
                    state.codeConfirmed -> {
                        title("Watch confirmed")
                        text("Now confirm on the Mac.")
                        main("Done") { service?.setPairing(false) }
                    }
                    state.code != null -> {
                        title(state.code!!.chunked(3).joinToString(" "))
                        text("Same code on the Mac?")
                        main("Codes match") { service?.confirmCode() }
                        other("Cancel") { service?.setPairing(false) }
                    }
                    state.pairing -> {
                        title("Pairing")
                        text("On the Mac, open Bridge Settings, Watch Unlock, and choose Pair.")
                        other("Cancel") { service?.setPairing(false) }
                    }
                    else -> {
                        title("Bridge")
                        if (state.canLock) main("Lock Mac") { service?.lockMac() }
                        else text(if (state.paired) "When your Mac is locked and near, a notification lets you unlock it." else "Pair with Bridge on your Mac to start.")
                        if (state.paired && mayFreeze) {
                            text("With its screen off, the watch pauses Bridge and your Mac can't reach it.")
                            main("Keep running") { askToKeepRunning() }
                        }
                        other(if (state.paired) "Pair again" else "Pair") { service?.setPairing(true) }
                    }
                }
            }
        }
    }

    private fun ScalingLazyListScope.title(text: String) = item { ListHeader { Text(text, textAlign = TextAlign.Center) } }
    private fun ScalingLazyListScope.text(text: String) = item { Text(text, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
    private fun ScalingLazyListScope.main(label: String, onClick: () -> Unit) =
        item { Button(onClick = onClick, modifier = Modifier.fillMaxWidth(), label = { Text(label) }) }
    private fun ScalingLazyListScope.other(label: String, onClick: () -> Unit) =
        item { FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(), label = { Text(label) }) }
}
