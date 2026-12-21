package dev.decibelle.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.decibelle.app.ui.theme.DecibelleTheme

enum class DecibelleTab(val label: String) {
    CONSOLE("Console"),
    DYNAMICS("Dynamics"),
    PROFILES("Profiles"),
    LAB("Lab"),
}

private fun DecibelleTab.glyph(): PrecisionGlyph = when (this) {
    DecibelleTab.CONSOLE -> PrecisionGlyph.CONSOLE
    DecibelleTab.DYNAMICS -> PrecisionGlyph.DYNAMICS
    DecibelleTab.PROFILES -> PrecisionGlyph.PROFILES
    DecibelleTab.LAB -> PrecisionGlyph.LAB
}

/**
 * Flat four-tab navigation bar: `1dp` top hairline, custom line-art glyphs, and a `2dp`
 * accent indicator bar at the top edge of the active tab. No elevation, no tonal overlay.
 */
@Composable
fun MinimalBottomBar(
    selectedTab: DecibelleTab,
    onSelectTab: (DecibelleTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .drawBehind {
                val stroke = 1.dp.toPx()
                drawLine(
                    color = palette.hairline,
                    start = Offset(0f, stroke / 2f),
                    end = Offset(size.width, stroke / 2f),
                    strokeWidth = stroke,
                )
            }
            .navigationBarsPadding()
            .height(58.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DecibelleTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val tint = if (selected) palette.inkPrimary else palette.inkMuted
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .selectable(
                        selected = selected,
                        role = Role.Tab,
                        onClick = { onSelectTab(tab) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .width(28.dp)
                            .height(2.dp)
                            .background(palette.accent),
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PrecisionGlyphIcon(
                        glyph = tab.glyph(),
                        color = if (selected) palette.accent else tint,
                        size = 18.dp,
                        strokeWidth = if (selected) 1.8.dp else 1.5.dp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = tint,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
