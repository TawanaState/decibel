package dev.decibelle.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.decibelle.core.dsp.model.OutputRouteType
import kotlin.math.min

/**
 * Lightweight line-art glyph set drawn on a 24-unit grid. Replaces any dependency on
 * `material-icons-extended`: every glyph is a single stroked [Path] built once per size
 * via [drawWithCache], so redraws never allocate.
 */
internal enum class PrecisionGlyph {
    SPEAKER,
    HEADPHONES,
    USB,
    BLUETOOTH,
    OTHER_OUTPUT,
    CONSOLE,
    DYNAMICS,
    PROFILES,
    LAB,
    SHIELD,
    CHEVRON_DOWN,
    ANALYZER,
}

internal fun OutputRouteType.toGlyph(): PrecisionGlyph = when (this) {
    OutputRouteType.SPEAKER -> PrecisionGlyph.SPEAKER
    OutputRouteType.WIRED_HEADPHONES -> PrecisionGlyph.HEADPHONES
    OutputRouteType.USB_DAC -> PrecisionGlyph.USB
    OutputRouteType.BLUETOOTH_A2DP -> PrecisionGlyph.BLUETOOTH
    OutputRouteType.BLUETOOTH_LE -> PrecisionGlyph.BLUETOOTH
    OutputRouteType.OTHER -> PrecisionGlyph.OTHER_OUTPUT
}

/** Precision line-art icon. Stroke defaults to 1.6dp with rounded caps and joins. */
@Composable
internal fun PrecisionGlyphIcon(
    glyph: PrecisionGlyph,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    strokeWidth: Dp = 1.6.dp,
    contentDescription: String? = null,
) {
    val semanticsModifier = if (contentDescription != null) {
        val description: String = contentDescription
        Modifier.semantics { this.contentDescription = description }
    } else {
        Modifier
    }
    Spacer(
        modifier = modifier
            .size(size)
            .then(semanticsModifier)
            .drawWithCache {
                val path = Path()
                buildGlyphPath(glyph, path, this.size)
                val stroke = Stroke(
                    width = strokeWidth.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                onDrawBehind {
                    drawPath(path = path, color = color, style = stroke)
                }
            },
    )
}

/** Appends [glyph] into [path], fitted and centered inside [size] on a 24-unit grid. */
internal fun buildGlyphPath(glyph: PrecisionGlyph, path: Path, size: Size) {
    val unit = min(size.width, size.height) / 24f
    val ox = (size.width - 24f * unit) / 2f
    val oy = (size.height - 24f * unit) / 2f

    fun x(v: Float): Float = ox + v * unit
    fun y(v: Float): Float = oy + v * unit
    fun moveTo(a: Float, b: Float) = path.moveTo(x(a), y(b))
    fun lineTo(a: Float, b: Float) = path.lineTo(x(a), y(b))
    fun cubicTo(a1: Float, b1: Float, a2: Float, b2: Float, a3: Float, b3: Float) =
        path.cubicTo(x(a1), y(b1), x(a2), y(b2), x(a3), y(b3))
    fun rect(l: Float, t: Float, r: Float, b: Float): Rect = Rect(x(l), y(t), x(r), y(b))
    fun circle(cx: Float, cy: Float, r: Float) = path.addOval(Rect(Offset(x(cx), y(cy)), r * unit))
    fun roundRect(l: Float, t: Float, r: Float, b: Float, radius: Float) =
        path.addRoundRect(RoundRect(rect(l, t, r, b), CornerRadius(radius * unit)))

    when (glyph) {
        PrecisionGlyph.SPEAKER -> {
            roundRect(6f, 3f, 18f, 21f, 2.2f)
            circle(12f, 14.8f, 3.4f)
            circle(12f, 7.6f, 1.1f)
        }
        PrecisionGlyph.HEADPHONES, PrecisionGlyph.PROFILES -> {
            path.addArc(rect(4.5f, 4.5f, 19.5f, 19.5f), 180f, 180f)
            roundRect(3f, 12f, 8f, 20f, 1.6f)
            roundRect(16f, 12f, 21f, 20f, 1.6f)
        }
        PrecisionGlyph.USB -> {
            moveTo(12f, 18.4f)
            lineTo(12f, 3.5f)
            moveTo(9.6f, 5.9f)
            lineTo(12f, 3.5f)
            lineTo(14.4f, 5.9f)
            moveTo(12f, 14.2f)
            lineTo(7f, 11.4f)
            lineTo(7f, 9.4f)
            circle(7f, 8.1f, 1.3f)
            moveTo(12f, 16.4f)
            lineTo(17f, 13.6f)
            lineTo(17f, 11.6f)
            path.addRect(rect(15.8f, 9.2f, 18.2f, 11.6f))
            circle(12f, 20f, 1.6f)
        }
        PrecisionGlyph.BLUETOOTH -> {
            moveTo(7f, 7.5f)
            lineTo(17f, 16.5f)
            lineTo(12f, 21f)
            lineTo(12f, 3f)
            lineTo(17f, 7.5f)
            lineTo(7f, 16.5f)
        }
        PrecisionGlyph.OTHER_OUTPUT -> {
            moveTo(4f, 9.5f)
            lineTo(7.5f, 9.5f)
            lineTo(12f, 5.5f)
            lineTo(12f, 18.5f)
            lineTo(7.5f, 14.5f)
            lineTo(4f, 14.5f)
            path.close()
            path.addArc(rect(11f, 8.5f, 18f, 15.5f), -50f, 100f)
            path.addArc(rect(10f, 5f, 21f, 19f), -50f, 100f)
        }
        PrecisionGlyph.CONSOLE -> {
            moveTo(2.5f, 18f)
            cubicTo(8.5f, 18f, 8.8f, 5f, 12f, 5f)
            cubicTo(15.2f, 5f, 15.5f, 18f, 21.5f, 18f)
            moveTo(2.5f, 21f)
            lineTo(21.5f, 21f)
        }
        PrecisionGlyph.DYNAMICS -> {
            moveTo(3.5f, 3.5f)
            lineTo(3.5f, 20.5f)
            lineTo(20.5f, 20.5f)
            moveTo(3.5f, 20.5f)
            lineTo(11f, 13f)
            cubicTo(13f, 11f, 15f, 10f, 20.5f, 8.5f)
            moveTo(11f, 4f)
            lineTo(11f, 6f)
            moveTo(11f, 8.5f)
            lineTo(11f, 10.5f)
        }
        PrecisionGlyph.LAB -> {
            moveTo(6f, 3.5f)
            lineTo(6f, 12f)
            moveTo(6f, 16f)
            lineTo(6f, 20.5f)
            roundRect(4f, 12f, 8f, 16f, 1f)
            moveTo(12f, 3.5f)
            lineTo(12f, 6.5f)
            moveTo(12f, 10.5f)
            lineTo(12f, 20.5f)
            roundRect(10f, 6.5f, 14f, 10.5f, 1f)
            moveTo(18f, 3.5f)
            lineTo(18f, 10f)
            moveTo(18f, 14f)
            lineTo(18f, 20.5f)
            roundRect(16f, 10f, 20f, 14f, 1f)
        }
        PrecisionGlyph.SHIELD -> {
            moveTo(12f, 3f)
            lineTo(19f, 6f)
            lineTo(19f, 11f)
            cubicTo(19f, 15.8f, 15.8f, 19.4f, 12f, 21f)
            cubicTo(8.2f, 19.4f, 5f, 15.8f, 5f, 11f)
            lineTo(5f, 6f)
            path.close()
            moveTo(9f, 12f)
            lineTo(11.2f, 14.2f)
            lineTo(15f, 10f)
        }
        PrecisionGlyph.CHEVRON_DOWN -> {
            moveTo(7f, 10f)
            lineTo(12f, 15f)
            lineTo(17f, 10f)
        }
        PrecisionGlyph.ANALYZER -> {
            moveTo(4f, 20f)
            lineTo(4f, 14f)
            moveTo(8f, 20f)
            lineTo(8f, 8f)
            moveTo(12f, 20f)
            lineTo(12f, 4f)
            moveTo(16f, 20f)
            lineTo(16f, 10f)
            moveTo(20f, 20f)
            lineTo(20f, 15f)
        }
    }
}
