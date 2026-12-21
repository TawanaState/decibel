package dev.decibelle.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.MonoReadoutLargeStyle
import dev.decibelle.app.ui.theme.MonoReadoutStyle
import dev.decibelle.core.dsp.harmony.HarmonySnapshot
import dev.decibelle.core.dsp.harmony.HarmonySourceMode

private val CapsuleShape = RoundedCornerShape(50)
private const val PROGRESSION_SEPARATOR = "  →  "
private const val PROGRESSION_MAX_VISIBLE = 8

/**
 * Compact precision-hardware harmony strip framed by `1dp` top/bottom hairlines.
 *
 * - Left: KEY capsule. Tap toggles the key lock; long-press (or the explicit `›` button,
 *   shown only while locked) cycles the locked key.
 * - Center: tabular Nashville number, muted chord symbol, and an honest source badge
 *   (`BASS <note>` from Bass Ear capture, or `EST · FFT` for visualizer estimates).
 * - Right: BASS EAR toggle pill (disabled with an `API 29+` tag when unsupported).
 * - Optional micro-line: recent progression trail, shown only when history exists.
 *
 * Flat fills and hairline borders only: no shadow, blur, gradient, or elevation.
 */
@Composable
fun NashvilleHarmonyBar(
    snapshot: HarmonySnapshot,
    isBassEarRunning: Boolean,
    bassEarSupported: Boolean,
    onToggleKeyLock: () -> Unit,
    onCycleLockedKey: () -> Unit,
    onToggleBassEar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .drawBehind {
                val stroke = 1.dp.toPx()
                val half = stroke / 2f
                drawLine(
                    color = palette.hairline,
                    start = Offset(0f, half),
                    end = Offset(size.width, half),
                    strokeWidth = stroke,
                )
                drawLine(
                    color = palette.hairline,
                    start = Offset(0f, size.height - half),
                    end = Offset(size.width, size.height - half),
                    strokeWidth = stroke,
                )
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyLockCapsule(
                keyLabel = snapshot.activeKey?.displayLabel() ?: "KEY —",
                locked = snapshot.lockedKey != null,
                onToggleKeyLock = onToggleKeyLock,
                onCycleLockedKey = onCycleLockedKey,
            )

            ChordReadout(
                snapshot = snapshot,
                isBassEarRunning = isBassEarRunning,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )

            BassEarPill(
                running = isBassEarRunning,
                supported = bassEarSupported,
                onToggle = onToggleBassEar,
            )
        }

        if (snapshot.progressionHistory.isNotEmpty()) {
            val trail = snapshot.progressionHistory
                .takeLast(PROGRESSION_MAX_VISIBLE)
                .joinToString(separator = PROGRESSION_SEPARATOR)
            Text(
                text = trail,
                style = MonoMicroLabelStyle,
                color = palette.inkSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 7.dp)
                    .semantics { contentDescription = "Recent progression: $trail" },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeyLockCapsule(
    keyLabel: String,
    locked: Boolean,
    onToggleKeyLock: () -> Unit,
    onCycleLockedKey: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .height(30.dp)
                .clip(CapsuleShape)
                .background(if (locked) palette.accentSoft else palette.surface, CapsuleShape)
                .border(1.dp, if (locked) palette.accent else palette.hairline, CapsuleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = if (locked) "Unlock key" else "Lock key",
                    onLongClickLabel = if (locked) "Cycle locked key" else null,
                    onLongClick = if (locked) onCycleLockedKey else null,
                    onClick = onToggleKeyLock,
                )
                .semantics { stateDescription = if (locked) "Key locked" else "Key auto" }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = keyLabel,
                style = MonoReadoutStyle,
                color = if (locked) palette.accent else palette.inkPrimary,
                maxLines = 1,
            )
            if (locked) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .background(palette.accent, CircleShape),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "LOCK",
                    style = MonoMicroLabelStyle,
                    color = palette.accent,
                    maxLines = 1,
                )
            }
        }
        if (locked) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(palette.surface, CircleShape)
                    .border(1.dp, palette.hairline, CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Cycle locked key",
                        onClick = onCycleLockedKey,
                    )
                    .semantics { contentDescription = "Next key" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "›",
                    style = MonoReadoutLargeStyle,
                    color = palette.inkSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ChordReadout(
    snapshot: HarmonySnapshot,
    isBassEarRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val chord = snapshot.currentChord
    val bassNoteName = chord?.bassNoteName.orEmpty()
    val badge: Pair<String, Color>? = when {
        isBassEarRunning && bassNoteName.isNotBlank() -> "BASS $bassNoteName" to palette.safe
        snapshot.sourceMode == HarmonySourceMode.VISUALIZER_EST -> "EST · FFT" to palette.inkMuted
        else -> null
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = chord?.number ?: "—",
                style = MonoReadoutLargeStyle,
                color = if (chord != null) palette.accent else palette.inkMuted,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            val symbol = chord?.symbol ?: ""
            if (symbol.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = symbol,
                    style = MonoReadoutStyle,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        // Always reserve the badge line so the bar height never jumps as sources change.
        Text(
            text = badge?.first ?: " ",
            style = MonoMicroLabelStyle,
            color = badge?.second ?: Color.Transparent,
            maxLines = 1,
        )
    }
}

@Composable
private fun BassEarPill(
    running: Boolean,
    supported: Boolean,
    onToggle: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    val active = supported && running
    val interaction = if (supported) {
        Modifier.toggleable(
            value = running,
            role = Role.Switch,
            onValueChange = { onToggle() },
        )
    } else {
        Modifier.semantics { contentDescription = "Bass Ear requires Android 10 (API 29) or newer" }
    }
    Row(
        modifier = Modifier
            .height(30.dp)
            .clip(CapsuleShape)
            .background(if (active) palette.accentSoft else palette.surface, CapsuleShape)
            .border(1.dp, if (active) palette.accent else palette.hairline, CapsuleShape)
            .then(interaction)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (supported) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .then(
                        if (active) {
                            Modifier.background(palette.accent, CircleShape)
                        } else {
                            Modifier.border(1.dp, palette.inkMuted, CircleShape)
                        },
                    ),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "BASS EAR",
                style = MonoMicroLabelStyle,
                color = if (active) palette.accent else palette.inkSecondary,
                maxLines = 1,
            )
        } else {
            Text(
                text = "API 29+",
                style = MonoMicroLabelStyle,
                color = palette.inkMuted,
                maxLines = 1,
            )
        }
    }
}
