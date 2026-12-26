package io.github.andrewhnn.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** What the user wants Agent to know in every task. Only [max] characters fit in a small model's view. */
@Composable
fun AboutPage(saved: String, max: Int, onSave: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var text by rememberSaveable(saved) { mutableStateOf(saved) }
    Column(modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(16.dp)) {
        PageTitle("About you", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(16.dp)) {
            Words("Write what Agent should always know: places, people, what you like. One thing on each line. It’s used in every task.", color = look.soft, modifier = Modifier.padding(horizontal = 8.dp))
            Field(text, { text = it.take(max) }, "Trường: tên và cơ sở\nXe máy: loại thường, trừ khi trời mưa\nCà phê: sữa đá, bạc xỉu cũng được", Modifier.fillMaxWidth(), look.card, Type.about, lines = 8)
            if (text.length > max * 4 / 5) Words("${max - text.length} characters left", Type.small, look.soft, Modifier.padding(horizontal = 20.dp))
            Card {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(Icons.Cloud, null, Modifier.size(22.dp), tint = look.main)
                    Words("Kept on this phone. When Gemini does a task, Google can get lines of this page too, so leave out passwords and card numbers.", modifier = Modifier.weight(1f))
                }
            }
        }
        Pill("Save", { onSave(text) }, Modifier.fillMaxWidth(), enabled = text.trim() != saved)
    }
}
