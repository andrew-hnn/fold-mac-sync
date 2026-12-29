package io.github.andrewhnn.agent.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

/** Something to do with a detail on a page, such as "Copy VN8KQ2". */
data class Use(val label: String, val text: String, val kind: Kind) { enum class Kind { COPY, CALL, OPEN } }

/** One earlier page or screenshot in the list. [line] is what fits the search. */
data class Found(
    val id: Long, val title: String, val line: String, val from: String, val lines: List<String> = emptyList(), val uses: List<Use> = emptyList(),
    val picture: ImageBitmap? = null, val screenshot: Boolean = false, /** The app, when it can be left out. */ val app: String = "",
)

data class Recall(
    val on: Boolean = false,
    /** Why nothing is kept at the moment, or empty. */
    val news: String = "",
    val screenshots: Boolean = false,
    /** How many pages and screenshots there are. */
    val size: Int = 0,
    val asked: String = "",
    /** Null while it searches. */
    val found: List<Found>? = null,
    /** The apps that the user left out: package and name. */
    val leftOut: List<Pair<String, String>> = emptyList(),
    /** The other apps, while the user chooses one to leave out. */
    val apps: List<Pair<String, String>>? = null,
)

interface RecallActions {
    fun turn(on: Boolean)
    fun screenshots(on: Boolean)
    fun choose(open: Boolean)
    fun search(text: String)
    fun open(found: Found)
    fun use(use: Use)
    fun forget(found: Found)
    fun leaveOut(app: String, out: Boolean)
    fun forgetAll()
}

/** What was on the screen before, and the user's screenshots, to search in. */
@Composable
fun RecallPage(recall: Recall, on: RecallActions, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    Column(modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp)) {
        PageTitle("Memory", onBack)
        Spacer(Modifier.height(8.dp))
        Field(recall.asked, on::search, "Search what you saw", Modifier.fillMaxWidth(), look.glass)
        LazyColumn(Modifier.weight(1f).fading(), contentPadding = PaddingValues(vertical = EDGE), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val found = recall.found
            if (recall.asked.isBlank()) item("settings") { Settings(recall, on, Modifier.animateItem().padding(bottom = 24.dp)) }
            if (found != null && found.isEmpty() && recall.apps == null && (recall.asked.isNotBlank() || recall.on || recall.screenshots)) item("none") {
                Line(if (recall.asked.isBlank()) "Nothing here yet" else "Nothing found", if (recall.asked.isBlank()) "Pages appear after you’ve used an app for a moment" else "Try fewer words")
            }
            val apps = recall.apps.takeIf { recall.asked.isBlank() }
            if (apps != null) return@LazyColumn items(apps, key = { it.first }) { (app, name) -> Line(name) { Pill("Leave out", { on.leaveOut(app, true) }, kind = Kind.SOFT) } }
            itemsIndexed(found.orEmpty(), key = { _, f -> f.id }) { i, f ->
                val top = if (i == 0) 24.dp else 4.dp
                val bottom = if (i == found.orEmpty().lastIndex) 24.dp else 4.dp
                Entry(f, opened == f.id, on, Modifier.animateItem().clip(RoundedCornerShape(top, top, bottom, bottom))) { opened = if (opened == f.id) null else f.id }
            }
        }
    }
}

@Composable
private fun Settings(recall: Recall, on: RecallActions, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(16.dp)) {
    Group {
        Line("Remember what I see", recall.news.ifEmpty { "Keeps the text of the apps you use for 30 days, chats too, and shows what fits later. Only on this phone." }) { Toggle(recall.on, on::turn) }
        Line("Screenshots", if (recall.screenshots) "The text in them can be searched" else "Makes the text in them searchable, on this phone") {
            Toggle(recall.screenshots, on::screenshots)
        }
        Line("Always left out", "Banks, wallets, password apps, private tabs, and every page that blocks screenshots")
        Line("Leave an app out", "Nothing of it is kept, and what was kept is forgotten") { Pill(if (recall.apps == null) "Choose" else "Done", { on.choose(recall.apps == null) }, kind = Kind.SOFT) }
        for ((app, name) in recall.leftOut) Line(name, "Left out by you") { Pill("Take in", { on.leaveOut(app, false) }, kind = Kind.SOFT) }
        if (recall.size > 0) {
            var sure by remember { mutableStateOf(false) }
            Line(if (sure) "Forget everything?" else "Forget everything", if (sure) "Your pictures stay. This can’t be undone." else if (recall.size == 1) "1 page or screenshot" else "${recall.size} pages and screenshots") {
                if (sure) Pill("Keep", { sure = false }, kind = Kind.PLAIN)
                Pill("Forget", { if (sure) on.forgetAll(); sure = !sure }, kind = Kind.SOFT)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Entry(found: Found, open: Boolean, on: RecallActions, modifier: Modifier, onClick: () -> Unit) {
    val look = LocalLook.current
    val motion = MaterialTheme.motionScheme
    Column(modifier.fillMaxWidth().background(look.glass).clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                Words(found.title, Type.strong, maxLines = 2)
                if (found.line.isNotEmpty() && found.line != found.title) Words(found.line, maxLines = 2)
                Words(found.from, Type.small, look.soft)
            }
            found.picture?.let { Image(it, null, Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop) }
        }
        AnimatedVisibility(open, enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()), exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.fastEffectsSpec())) { Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
            Words(found.lines.joinToString("\n"), Type.small, look.soft, maxLines = 40)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (use in found.uses) Pill(use.label, { on.use(use) }, kind = Kind.SOFT)
                Pill(if (found.screenshot) "Open screenshot" else "Open app", { on.open(found) }, kind = Kind.PLAIN)
                Pill("Forget", { on.forget(found) }, kind = Kind.PLAIN)
                if (found.app.isNotEmpty()) Pill("Leave this app out", { on.leaveOut(found.app, true) }, kind = Kind.PLAIN)
            }
        } }
    }
}
