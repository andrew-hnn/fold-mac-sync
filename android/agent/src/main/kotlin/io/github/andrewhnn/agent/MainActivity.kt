package io.github.andrewhnn.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { Home() } } }
    }
}

@Composable
private fun Home() {
    Column(Modifier.systemBarsPadding().padding(24.dp)) {
        Text("Agent", style = MaterialTheme.typography.headlineLarge)
        Text("Local agent probe goes here.", style = MaterialTheme.typography.bodyLarge)
    }
}
