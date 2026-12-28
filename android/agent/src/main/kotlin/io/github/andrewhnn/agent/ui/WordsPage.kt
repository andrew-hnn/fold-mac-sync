package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One of the phone's settings, and the user's own names for it. */
data class OwnWords(val id: String, val label: String, val names: List<String>)

/** Where the user adds names for the phone's settings, next to those that Agent knows. [onSave] gets the setting's id and all its names. */
@Composable
fun WordsPage(settings: List<OwnWords>, onSave: (String, List<String>) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf("") }
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle("Your words", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
            Words("Agent knows the usual English and Vietnamese names. Add your own for a setting, and “turn on” or “bật” works with them too.", color = LocalLook.current.soft, modifier = Modifier.padding(horizontal = 8.dp))
            Group("Phone settings") {
                for (s in settings) {
                    Line(s.label, s.names.joinToString(", "), onClick = { open = if (open == s.id) "" else s.id })
                    if (open == s.id) Names(s) { onSave(s.id, it); open = "" }
                }
            }
        }
    }
}

@Composable
private fun Names(setting: OwnWords, onSave: (List<String>) -> Unit) = Card {
    var text by rememberSaveable(setting.id) { mutableStateOf(setting.names.joinToString(", ")) }
    Words("Your names for ${setting.label}", Type.strong)
    Field(text, { text = it }, "For example: eco mode, chế độ đi học", Modifier.fillMaxWidth(), lines = 2)
    Pill("Save", { onSave(text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()) }, Modifier.fillMaxWidth(), Kind.SOFT)
}
