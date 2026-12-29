package io.github.andrewhnn.agent.assistant

import android.app.role.RoleManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import io.github.andrewhnn.agent.task.Phone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's link to [AssistantService]. An update of Agent can end it, and on the Fold Android didn't make it again by itself. The card still opens then, but Android gives it silence instead of the microphone's sound.
 */
object Link {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mending: Deferred<Boolean>? = null
    /** Whether the card opens once more after the repair closed it. Not when the user closed it. */
    @Volatile private var again = false

    /**
     * Whether the card can hear. Without the link it asks Android for a new one, which also closes the card. For one that is [open] it goes on
     * when the caller ends with it, and opens it once more. False when Shizuku isn't there for it, or it didn't work.
     */
    suspend fun mend(ctx: Context, open: Boolean): Boolean {
        // When Android has just started Agent, the link comes a moment after the card.
        if (linked(SOON_MS)) return true
        val app = ctx.applicationContext
        if (!app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)) return false
        return synchronized(this) {
            if (open) again = true
            mending?.takeIf { it.isActive } ?: scope.async { relink(app) }.also { mending = it }
        }.await()
    }

    /** The user closed the card. */
    fun closed() { again = false }

    private suspend fun relink(ctx: Context): Boolean {
        // After an update Shizuku needs a moment to find Agent again.
        withTimeoutOrNull(SHIZUKU_MS) { while (Phone.problem() != null) delay(LOOK_MS) }
        if (AssistantService.ready) return true
        if (Phone.problem() != null) return false
        try { Phone.use(ctx) { it.relink() } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.w(TAG, "The link to the assistant couldn't be made: ${e.javaClass.simpleName}")
        }
        val mended = linked(LINK_MS)
        Log.i(TAG, if (mended) "Android has its link to the assistant again" else "Android still has no link to the assistant")
        if (again) {
            again = false
            // The card is gone by now, so it can't say it itself.
            if (mended) AssistantService.show() else withContext(Dispatchers.Main) { Toast.makeText(ctx, "Agent can’t hear you from here now. Open Agent to speak.", Toast.LENGTH_LONG).show() }
        }
        return mended
    }

    private suspend fun linked(ms: Long) = withTimeoutOrNull(ms) { while (!AssistantService.ready) delay(LOOK_MS); true } == true

    private const val TAG = "AgentAssistant"
    private const val LOOK_MS = 50L
    private const val SOON_MS = 1_500L
    private const val SHIZUKU_MS = 3_000L
    private const val LINK_MS = 5_000L
}
