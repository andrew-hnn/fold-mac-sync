package io.github.andrewhnn.agent

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import io.github.andrewhnn.agent.ui.Pull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Android's back gesture, while it is [on]. What goes away follows the finger through the [Pull], and [onBack] runs when the finger lets go.
 * When the user changes their mind it moves back. The back button and a keyboard's back key only run [onBack].
 */
@Composable
fun backGesture(on: Boolean, onBack: () -> Unit): Pull {
    val pull = remember { Pull() }
    val scope = rememberCoroutineScope()
    val spec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val then by rememberUpdatedState(onBack)
    val returning = remember { arrayOfNulls<Job>(1) }
    PredictiveBackHandler(on) { events ->
        try {
            events.collect {
                returning[0]?.cancel()
                pull.follow(it.progress, it.swipeEdge != BackEventCompat.EDGE_RIGHT)
            }
            pull.let()
            then()
        } catch (e: CancellationException) {
            returning[0] = scope.launch { animate(pull.at, 0f, animationSpec = spec) { at, _ -> pull.at = at }; pull.let() }
            throw e
        }
    }
    return pull
}
