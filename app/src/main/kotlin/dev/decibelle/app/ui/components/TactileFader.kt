package dev.decibelle.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.MonoReadoutStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Magnetic capture window around the detent, as a fraction of the full range. */
private const val DETENT_SNAP_FRACTION = 0.018f

/** Number of graduation intervals drawn along the track; every 4th tick is a major tick. */
private const val GRADUATION_INTERVALS = 24
private const val MAJOR_TICK_EVERY = 4

private val ThumbWidth = 12.dp
private val ThumbHeight = 22.dp
private val TrackCanvasHeight = 40.dp

/** Non-state gesture bookkeeping; mutated only from pointer handlers, never read in composition. */
private class FaderGestureTracker {
    var snapped: Boolean = false
    var dragRaw: Float = 0f
}

/**
 * Flat precision horizontal fader: calibrated graduation ticks, a prominent detent tick with
 * a light magnetic snap, a rectangular hairline thumb with a centre needle, and an optional
 * danger zone (e.g. positive pre-gain driving the limiter) tinted with `palette.peakAlert`.
 */
@Composable
fun TactileFader(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueFormatter: (Float) -> String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    detentValue: Float? = 0f,
    dangerThreshold: Float? = null,
    badgeText: String? = null,
    enabled: Boolean = true,
) {
    val palette = DecibelleTheme.palette
    val haptic = LocalHapticFeedback.current

    val rangeStart = valueRange.start
    val rangeEnd = valueRange.endInclusive
    val detent = detentValue?.takeIf { it in valueRange }
    val danger = dangerThreshold?.takeIf { it >= rangeStart && it < rangeEnd }
    val shownValue = value.coerceIn(rangeStart, rangeEnd)
    val inDanger = danger != null && shownValue > danger
    val formatted = valueFormatter(value)

    val tracker = remember { FaderGestureTracker() }
    val latestValue by rememberUpdatedState(shownValue)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestRange by rememberUpdatedState(valueRange)
    val latestDetent by rememberUpdatedState(detent)
    val latestResetValue by rememberUpdatedState((detentValue ?: rangeStart).coerceIn(rangeStart, rangeEnd))
    val latestHaptic by rememberUpdatedState(haptic)

    Column(modifier = modifier.alpha(if (enabled) 1f else 0.42f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                color = palette.inkSecondary,
                maxLines = 1,
            )
            if (badgeText != null) {
                Spacer(Modifier.width(8.dp))
                val badgeColor = if (inDanger) palette.peakAlert else palette.inkSecondary
                Text(
                    text = badgeText.uppercase(),
                    style = MonoMicroLabelStyle.copy(fontSize = 9.sp, lineHeight = 11.sp, letterSpacing = 0.8.sp),
                    color = badgeColor,
                    maxLines = 1,
                    modifier = Modifier
                        .border(1.dp, badgeColor, RoundedCornerShape(50))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = formatted,
                style = MonoReadoutStyle,
                color = if (inDanger) palette.peakAlert else palette.inkPrimary,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(TrackCanvasHeight)
                .semantics {
                    contentDescription = label
                    stateDescription = formatted
                    progressBarRangeInfo = ProgressBarRangeInfo(shownValue, valueRange)
                    if (enabled) {
                        setProgress { target ->
                            onValueChange(target.coerceIn(rangeStart, rangeEnd))
                            true
                        }
                    } else {
                        disabled()
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { offset ->
                            if (!latestEnabled) return@detectTapGestures
                            val pad = ThumbWidth.toPx() / 2f
                            val raw = xToValue(offset.x, pad, size.width - pad, latestRange)
                            tracker.snapped = false
                            latestOnChange(applyDetent(raw, latestRange, latestDetent, tracker, latestHaptic))
                        },
                        onDoubleTap = {
                            if (!latestEnabled) return@detectTapGestures
                            tracker.snapped = true
                            latestHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestOnChange(latestResetValue)
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            tracker.dragRaw = latestValue
                            tracker.snapped = latestDetent != null && latestValue == latestDetent
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (!latestEnabled) return@detectHorizontalDragGestures
                            change.consume()
                            val range = latestRange
                            val pad = ThumbWidth.toPx() / 2f
                            val trackWidth = (size.width - 2f * pad).coerceAtLeast(1f)
                            val span = range.endInclusive - range.start
                            tracker.dragRaw = (tracker.dragRaw + dragAmount / trackWidth * span)
                                .coerceIn(range.start, range.endInclusive)
                            val next = applyDetent(tracker.dragRaw, range, latestDetent, tracker, latestHaptic)
                            if (next != latestValue) latestOnChange(next)
                        },
                    )
                },
        ) {
            val hairline = 1.dp.toPx()
            val pad = ThumbWidth.toPx() / 2f
            val trackStart = pad
            val trackEnd = size.width - pad
            val trackWidth = (trackEnd - trackStart).coerceAtLeast(1f)
            val centerY = size.height / 2f
            val span = (rangeEnd - rangeStart).takeIf { it > 0f } ?: 1f
            fun xOf(v: Float): Float = trackStart + (v - rangeStart) / span * trackWidth

            // Danger zone band behind the track.
            if (danger != null) {
                val zoneStart = xOf(danger)
                drawRect(
                    color = palette.peakAlertSoft,
                    topLeft = Offset(zoneStart, centerY - 4.dp.toPx()),
                    size = Size(trackEnd - zoneStart, 8.dp.toPx()),
                )
            }

            // Calibrated graduation ticks along the bottom edge.
            val tickBottom = size.height - hairline
            val minorTop = tickBottom - 3.dp.toPx()
            val majorTop = tickBottom - 6.dp.toPx()
            for (i in 0..GRADUATION_INTERVALS) {
                val x = trackStart + trackWidth * i / GRADUATION_INTERVALS
                val major = i % MAJOR_TICK_EVERY == 0
                val tickValue = rangeStart + span * i / GRADUATION_INTERVALS
                val tickColor = when {
                    danger != null && tickValue > danger -> palette.peakAlert.copy(alpha = 0.55f)
                    major -> palette.inkMuted
                    else -> palette.hairline
                }
                drawLine(
                    color = tickColor,
                    start = Offset(x, if (major) majorTop else minorTop),
                    end = Offset(x, tickBottom),
                    strokeWidth = hairline,
                )
            }

            // Base track hairline.
            drawLine(
                color = palette.hairline,
                start = Offset(trackStart, centerY),
                end = Offset(trackEnd, centerY),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // Prominent detent tick.
            if (detent != null) {
                val dx = xOf(detent)
                drawLine(
                    color = palette.inkSecondary,
                    start = Offset(dx, 2.dp.toPx()),
                    end = Offset(dx, tickBottom),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }

            // Active fill from origin (detent or range start) to the value, split at the danger line.
            val origin = detent ?: rangeStart
            val a = min(origin, shownValue)
            val b = max(origin, shownValue)
            val fillWidth = 3.dp.toPx()
            val activeColor = if (enabled) palette.accent else palette.inkMuted
            if (b > a) {
                val safeEnd = if (danger != null) min(b, danger) else b
                if (safeEnd > a) {
                    drawLine(
                        color = activeColor,
                        start = Offset(xOf(a), centerY),
                        end = Offset(xOf(safeEnd), centerY),
                        strokeWidth = fillWidth,
                    )
                }
                if (danger != null && b > danger) {
                    drawLine(
                        color = palette.peakAlert,
                        start = Offset(xOf(max(a, danger)), centerY),
                        end = Offset(xOf(b), centerY),
                        strokeWidth = fillWidth,
                    )
                }
            }

            // Rectangular hairline thumb with centre needle.
            val thumbW = ThumbWidth.toPx()
            val thumbH = ThumbHeight.toPx()
            val thumbX = xOf(shownValue)
            val thumbTop = centerY - thumbH / 2f
            val corner = CornerRadius(2.dp.toPx())
            drawRoundRect(
                color = palette.surfaceElevated,
                topLeft = Offset(thumbX - thumbW / 2f, thumbTop),
                size = Size(thumbW, thumbH),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = if (inDanger) palette.peakAlert else palette.inkPrimary,
                topLeft = Offset(thumbX - thumbW / 2f + hairline / 2f, thumbTop + hairline / 2f),
                size = Size(thumbW - hairline, thumbH - hairline),
                cornerRadius = corner,
                style = Stroke(width = hairline),
            )
            drawLine(
                color = if (inDanger) palette.peakAlert else activeColor,
                start = Offset(thumbX, thumbTop + 4.dp.toPx()),
                end = Offset(thumbX, thumbTop + thumbH - 4.dp.toPx()),
                strokeWidth = 1.5.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun xToValue(
    x: Float,
    trackStart: Float,
    trackEnd: Float,
    range: ClosedFloatingPointRange<Float>,
): Float {
    val width = (trackEnd - trackStart).coerceAtLeast(1f)
    val fraction = ((x - trackStart) / width).coerceIn(0f, 1f)
    return range.start + fraction * (range.endInclusive - range.start)
}

/** Clamps [raw] into [range] and magnetically captures it onto [detent], ticking once on entry. */
private fun applyDetent(
    raw: Float,
    range: ClosedFloatingPointRange<Float>,
    detent: Float?,
    tracker: FaderGestureTracker,
    haptic: HapticFeedback,
): Float {
    val clamped = raw.coerceIn(range.start, range.endInclusive)
    if (detent == null) {
        tracker.snapped = false
        return clamped
    }
    val window = (range.endInclusive - range.start) * DETENT_SNAP_FRACTION
    val captured = abs(clamped - detent) <= window
    if (captured && !tracker.snapped) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    tracker.snapped = captured
    return if (captured) detent else clamped
}
