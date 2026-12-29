package io.github.andrewhnn.agent.ui

import android.content.Context
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.function.Consumer

/** Blurs the app behind [window], from [begin] to [end]. Android doesn't do it in battery saver, or when the user turned blurs off. */
class Behind(ctx: Context, private val window: Window) {
    /** Whether it is blurred now. */
    var blurred by mutableStateOf(false)
        private set
    private val windows = ctx.getSystemService(WindowManager::class.java)
    private val radius = (BLUR_DP * ctx.resources.displayMetrics.density).toInt()
    private val told = Consumer<Boolean> { on ->
        blurred = on
        window.attributes = window.attributes.apply { blurBehindRadius = if (on) radius else 0 }
    }

    fun begin() {
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        // It is told at once how things stand, and again with each change.
        windows.addCrossWindowBlurEnabledListener(told)
    }

    fun end() = windows.removeCrossWindowBlurEnabledListener(told)

    private companion object {
        /** Enough that the app behind is out of focus, and little enough to stay light work for the phone. */
        const val BLUR_DP = 10
    }
}
