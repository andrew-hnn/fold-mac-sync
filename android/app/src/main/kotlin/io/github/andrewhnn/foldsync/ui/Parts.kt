@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package io.github.andrewhnn.foldsync.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** What the page is about: a picture of it with its battery around it, its name and how it is doing. */
@Composable
fun Hero(
    icon: ImageVector, title: String, status: String, tone: Tone,
    battery: Int? = null, charging: Boolean = false, busy: Boolean = false, below: @Composable () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val on = tone == Tone.GOOD
    val back by animateColorAsState(if (on) c.primaryContainer else c.surfaceContainerHighest, motion.defaultEffectsSpec())
    val front by animateColorAsState(if (on) c.onPrimaryContainer else c.onSurfaceVariant, motion.defaultEffectsSpec())
    val size by animateFloatAsState(if (on) 1f else .9f, motion.slowSpatialSpec())
    Column(
        Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(204.dp), Alignment.Center) {
            if (battery != null) {
                val level by animateFloatAsState(battery / 100f, motion.slowEffectsSpec())
                CircularWavyProgressIndicator(
                    progress = { level }, modifier = Modifier.fillMaxSize(),
                    color = if (battery <= 15 && !charging) c.error else c.primary, trackColor = c.secondaryContainer,
                    // It only moves while it charges.
                    amplitude = { if (charging) 1f else 0f },
                )
            }
            Box(
                Modifier.size(164.dp).graphicsLayer { scaleX = size; scaleY = size }
                    .clip((if (on) MaterialShapes.Cookie12Sided else MaterialShapes.Circle).toShape()).background(back),
                Alignment.Center,
            ) {
                if (busy) LoadingIndicator(Modifier.size(72.dp), front) else Icon(icon, null, Modifier.size(68.dp), front)
            }
        }
        Text(
            title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center,
        )
        Text(status, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        below()
    }
}

/** Rows that belong together, with a title above. Rows come one under the other with a hair between them. */
@Composable
fun Group(title: String? = null, note: String? = null, rows: List<@Composable () -> Unit>) {
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(
            title, Modifier.padding(start = 16.dp, top = 8.dp).semantics { heading() }, color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmallEmphasized,
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
            Arrangement.spacedBy(2.dp),
        ) { for (row in rows) row() }
        if (note != null) Text(
            note, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun RowBody(icon: ImageVector?, title: String, text: String?, modifier: Modifier, tone: Tone? = null, enabled: Boolean = true, end: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(c.surfaceContainerHigh).then(modifier)
            .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp).alpha(if (enabled) 1f else .5f),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) {
            val (back, front) = when (tone) {
                Tone.GOOD -> c.primaryContainer to c.onPrimaryContainer
                Tone.WAITING -> c.tertiaryContainer to c.onTertiaryContainer
                Tone.OFF -> c.surfaceContainerHighest to c.onSurfaceVariant
                null -> c.secondaryContainer to c.onSecondaryContainer
            }
            Dot(icon, back, front)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!text.isNullOrEmpty()) Text(text, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        end()
    }
}

@Composable
private fun Dot(icon: ImageVector, back: Color, front: Color) =
    Box(Modifier.size(40.dp).clip(CircleShape).background(back), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), front) }

/** Says something, and opens or does something when it has an [onClick]. */
@Composable
fun InfoRow(icon: ImageVector?, title: String, text: String? = null, tone: Tone? = null, enabled: Boolean = true, onClick: (() -> Unit)? = null) = RowBody(
    icon, title, text, if (onClick != null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick) else Modifier, tone, enabled,
) { if (onClick != null) Icon(Icons.Next, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant) }

/** The whole row is the switch. */
@Composable
fun SwitchRow(icon: ImageVector?, title: String, text: String? = null, on: Boolean, enabled: Boolean = true, tone: Tone? = null, onChange: (Boolean) -> Unit) = RowBody(
    icon, title, text, Modifier.toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange), tone, enabled,
) {
    Switch(
        on, null, enabled = enabled,
        thumbContent = if (on) ({ Icon(Icons.Check, null, Modifier.size(16.dp)) }) else null,
    )
}
