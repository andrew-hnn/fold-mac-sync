package io.github.andrewhnn.agent.assistant

import android.app.role.RoleManager
import android.content.Context
import android.util.Log
import io.github.andrewhnn.agent.task.Phone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's link to [AssistantService]. An update of Agent can end it, and on the Fold Android didn't make it again by itself. The card still opens then, but Android gives it silence instead of the microphone's sound.
 */
object Link {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mending: Deferred<Boolean>? = null

    /**
     * Whether the card can hear. Without the link it asks Android for a new one, which also closes the card, so [again] opens it once more.
     * That goes on when the caller is cancelled. False when Shizuku isn't there for it, or it didn't work.
     */
    suspend fun mend(ctx: Context, again: Boolean): Boolean {
        // When Android has just started Agent, the link comes a moment after the card.
        if (linked(SOON_MS)) return true
        val app = ctx.applicationContext
        if (!app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)) return false
        val job = synchronized(this) { mending?.takeIf { it.isActive } ?: scope.async { relink(app) }.also { mending = it } }
        if (again) scope.async { if (job.await()) AssistantService.show() }
        return job.await()
    }

    private suspend fun relink(ctx: Context): Boolean = try {
        // After an update Shizuku needs a moment to find Agent again.
        withTimeoutOrNull(SHIZUKU_MS) { while (Phone.problem() != null) delay(LOOK_MS) }
        if (!AssistantService.ready && Phone.problem() == null) Phone.use(ctx) { it.relink() }
        linked(LINK_MS).also { Log.i(TAG, if (it) "Android has its link to the assistant again" else "Android still has no link to the assistant") }
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        Log.w(TAG, "The link to the assistant couldn't be made: ${e.javaClass.simpleName}")
        false
    }

    private suspend fun linked(ms: Long) = withTimeoutOrNull(ms) { while (!AssistantService.ready) delay(LOOK_MS); true } == true

    private const val TAG = "AgentAssistant"
    private const val LOOK_MS = 50L
    private const val SOON_MS = 1_500L
    private const val SHIZUKU_MS = 3_000L
    private const val LINK_MS = 5_000L
}
