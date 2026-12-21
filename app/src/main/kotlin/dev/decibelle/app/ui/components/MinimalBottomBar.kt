package dev.decibelle.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

private val DockShape = RoundedCornerShape(28.dp)
private val ActivePillShape = RoundedCornerShape(20.dp)
private const val PILL_FADE_MS = 160

/**
 * Floating hairline capsule dock: a flat `surfaceElevated` capsule with a `1dp` hairline
 * border, grounded on the canvas above the navigation bar. The active tab sits inside a
 * soft accent pill whose fill/border cross-fade via [animateColorAsState] only — no
 * elevation, no shadow, no blur, no gradient, no layout animation.
 */
@Composable
fun MinimalBottomBar(
    selectedTab: DecibelleTab,
    onSelectTab: (DecibelleTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .clip(DockShape)
                .background(palette.surfaceElevated, DockShape)
                .border(1.dp, palette.hairline, DockShape)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DecibelleTab.entries.forEach { tab ->
                DockTab(
                    tab = tab,
                    selected = tab == selectedTab,
                    onClick = { onSelectTab(tab) },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun DockTab(
    tab: DecibelleTab,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val pillFill by animateColorAsState(
        targetValue = if (selected) palette.accentSoft else Color.Transparent,
        animationSpec = tween(PILL_FADE_MS),
        label = "dockPillFill",
    )
    val pillBorder by animateColorAsState(
        targetValue = if (selected) palette.accent.copy(alpha = 0.35f) else Color.Transparent,
        animationSpec = tween(PILL_FADE_MS),
        label = "dockPillBorder",
    )
    val glyphTint = if (selected) palette.accent else palette.inkMuted
    val labelTint = if (selected) palette.inkPrimary else palette.inkMuted

    Box(
        modifier = modifier
            .clip(ActivePillShape)
            .background(pillFill, ActivePillShape)
            .border(1.dp, pillBorder, ActivePillShape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PrecisionGlyphIcon(
                glyph = tab.glyph(),
                color = glyphTint,
                size = 20.dp,
                strokeWidth = if (selected) 1.9.dp else 1.5.dp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = tab.label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = labelTint,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}
