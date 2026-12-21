package dev.decibelle.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.MonoReadoutStyle
import dev.decibelle.core.dsp.model.OutputDeviceKey

/**
 * Single-row console header: output device pill on the left, A/B comparator and the master
 * bypass switch on the right, closed by a `1dp` bottom hairline.
 */
@Composable
fun PrecisionHeader(
    activeDevice: OutputDeviceKey,
    isMasterEnabled: Boolean,
    isAbBypassActive: Boolean,
    loudnessMatchedAb: Boolean,
    hasSafetyClamp: Boolean,
    onDevicePillClick: () -> Unit,
    onToggleAbBypass: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(palette.canvas)
            .drawBehind {
                val stroke = 1.dp.toPx()
                val y = size.height - stroke / 2f
                drawLine(
                    color = palette.hairline,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                )
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            DevicePill(
                device = activeDevice,
                hasSafetyClamp = hasSafetyClamp,
                onClick = onDevicePillClick,
            )
        }
        Spacer(Modifier.width(12.dp))
        AbToggle(
            active = isAbBypassActive,
            loudnessMatched = loudnessMatchedAb,
            onClick = onToggleAbBypass,
        )
        Spacer(Modifier.width(10.dp))
        MasterBypassSwitch(
            enabled = isMasterEnabled,
            onToggle = onToggleMaster,
        )
    }
}

@Composable
private fun DevicePill(
    device: OutputDeviceKey,
    hasSafetyClamp: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.hairline, shape)
            .clickable(role = Role.Button, onClickLabel = "Choose output device", onClick = onClick)
            .padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrecisionGlyphIcon(
            glyph = device.routeType.toGlyph(),
            color = palette.inkPrimary,
            size = 16.dp,
            strokeWidth = 1.5.dp,
            contentDescription = device.routeType.name.replace('_', ' ').lowercase(),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = device.displayName,
            style = MaterialTheme.typography.titleSmall,
            color = palette.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (hasSafetyClamp) {
            Spacer(Modifier.width(6.dp))
            PrecisionGlyphIcon(
                glyph = PrecisionGlyph.SHIELD,
                color = palette.safe,
                size = 12.dp,
                strokeWidth = 1.5.dp,
                contentDescription = "Ear-safety clamp active",
            )
        }
        Spacer(Modifier.width(4.dp))
        PrecisionGlyphIcon(
            glyph = PrecisionGlyph.CHEVRON_DOWN,
            color = palette.inkMuted,
            size = 14.dp,
            strokeWidth = 1.5.dp,
        )
    }
}

@Composable
private fun AbToggle(
    active: Boolean,
    loudnessMatched: Boolean,
    onClick: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    val shape = RoundedCornerShape(6.dp)
    val ink = if (active) palette.accent else palette.inkSecondary
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(shape)
            .background(if (active) palette.accentSoft else palette.canvas)
            .border(1.dp, if (active) palette.accent else palette.hairline, shape)
            .toggleable(value = active, role = Role.Switch, onValueChange = { onClick() })
            .semantics {
                contentDescription = "A/B bypass comparison"
                stateDescription = buildString {
                    append(if (active) "Listening to bypass" else "Listening to processed")
                    if (loudnessMatched) append(", loudness matched")
                }
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "A/B",
            style = MonoReadoutStyle.copy(fontWeight = FontWeight.SemiBold),
            color = ink,
        )
        if (loudnessMatched) {
            Spacer(Modifier.width(5.dp))
            Text(
                text = "LM",
                style = MonoMicroLabelStyle.copy(fontSize = 8.sp, lineHeight = 10.sp, letterSpacing = 0.6.sp),
                color = palette.safe,
                modifier = Modifier
                    .border(1.dp, palette.safe, RoundedCornerShape(2.dp))
                    .padding(horizontal = 2.dp),
            )
        }
    }
}

@Composable
private fun MasterBypassSwitch(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val palette = DecibelleTheme.palette
    val knobFraction by animateFloatAsState(
        targetValue = if (enabled) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
        label = "masterKnob",
    )
    val trackColor = if (enabled) palette.accent else palette.surface
    val borderColor = if (enabled) palette.accent else palette.hairline
    val knobColor = if (enabled) palette.canvas else palette.inkMuted
    val textColor = if (enabled) palette.canvas else palette.inkMuted

    Box(
        modifier = Modifier
            .size(width = 64.dp, height = 32.dp)
            .toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle)
            .semantics { contentDescription = "Master processing" }
            .drawBehind {
                val stroke = 1.dp.toPx()
                val radius = size.height / 2f
                drawRoundRect(
                    color = trackColor,
                    cornerRadius = CornerRadius(radius, radius),
                )
                drawRoundRect(
                    color = borderColor,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(radius - stroke / 2f, radius - stroke / 2f),
                    style = Stroke(width = stroke),
                )
                val inset = 4.dp.toPx()
                val knobRadius = radius - inset
                val minX = inset + knobRadius
                val maxX = size.width - inset - knobRadius
                drawCircle(
                    color = knobColor,
                    radius = knobRadius,
                    center = Offset(minX + (maxX - minX) * knobFraction, size.height / 2f),
                )
            },
        contentAlignment = if (enabled) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Text(
            text = if (enabled) "ON" else "OFF",
            style = MonoReadoutStyle.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
            color = textColor,
            modifier = Modifier.padding(horizontal = 9.dp),
        )
    }
}
