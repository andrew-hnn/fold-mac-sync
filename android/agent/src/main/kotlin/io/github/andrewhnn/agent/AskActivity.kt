package io.github.andrewhnn.agent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import io.github.andrewhnn.agent.ui.AgentTheme
import io.github.andrewhnn.agent.ui.BeVietnam

/** Listens to one request over the app the user is in. Android opens it for the side key once the user makes Agent the assistant app. */
class AskActivity : ComponentActivity() {
    private val presses = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AgentTheme(BeVietnam) { key(presses.intValue) { AskSheet(null, ::finish, ::finish) } } }
    }

    /** The side key was held again: start over. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        presses.intValue++
    }
}
