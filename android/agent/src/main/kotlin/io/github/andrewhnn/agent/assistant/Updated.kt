package io.github.andrewhnn.agent.assistant

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Looks after an update whether the assistant's card can still hear, before the user needs it. */
class Updated : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            // Android gives a receiver about ten seconds. The card looks once more when it opens.
            try { withTimeoutOrNull(9_000) { Link.mend(ctx, again = false) } } finally { done.finish() }
        }
    }
}
