package com.homelab.syncnest.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Theme chooser: "Follow system", then dark and light themes as live previews. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemePicker(selected: String, onSelect: (String) -> Unit, systemDark: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Swatch(Themes.resolve(null, systemDark), "Follow system", selected == Themes.SYSTEM, Themes.SYSTEM) { onSelect(Themes.SYSTEM) }
        }
        Text("Dark", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Themes.dark.forEach { p -> Swatch(p, p.name, selected == p.id, p.id) { onSelect(p.id) } }
        }
        Text("Light", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Themes.light.forEach { p -> Swatch(p, p.name, selected == p.id, p.id) { onSelect(p.id) } }
        }
    }
}

@Composable
private fun Swatch(p: Palette, label: String, chosen: Boolean, tag: String, onClick: () -> Unit) {
    val ring by animateColorAsState(if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent, label = "ring")
    val width by animateDpAsState(if (chosen) 3.dp else 0.dp, label = "ringWidth")
    val grow by animateFloatAsState(if (chosen) 1.04f else 1f, spring(0.5f), label = "grow")
    Column(
        Modifier.testTag("theme-$tag").width(120.dp).scale(grow).clip(RoundedCornerShape(16.dp))
            .border(width, ring, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .background(p.background)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // A miniature screen: a card with a bar, plus the accent colours.
        Box(Modifier.fillMaxWidth().height(34.dp).clip(RoundedCornerShape(8.dp)).background(p.surface).padding(6.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(CircleShape).background(p.text.copy(alpha = 0.8f)))
                Box(Modifier.fillMaxWidth(0.45f).height(5.dp).clip(CircleShape).background(p.primary))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(p.primary, p.secondary, p.tertiary, p.error).forEach {
                Box(Modifier.size(14.dp).clip(CircleShape).background(it))
            }
            Spacer(Modifier.weight(1f))
        }
        Text(label, color = p.text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
