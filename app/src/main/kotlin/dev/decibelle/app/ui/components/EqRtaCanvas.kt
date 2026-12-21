package dev.decibelle.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.model.TiltConfig
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Display constants
// ---------------------------------------------------------------------------------------------

/** Number of pre-sampled points on the static EQ curve (re-evaluated only when nodes/tilt change). */
private const val CURVE_RESOLUTION = 128

/** EQ curve display window: -18 dB .. +18 dB. */
private const val DISPLAY_DB_RANGE = 18f

/** RTA display floor; spectrum is mapped from [RTA_FLOOR_DB] .. 0 dB. */
private const val RTA_FLOOR_DB = -72f

/** Lowest peak dBFS readout that gets its own cached text layout. */
private const val PEAK_LABEL_FLOOR_DB = 96

private val DB_GRID = floatArrayOf(12f, 6f, 0f, -6f, -12f)
private val DB_GRID_LABELS = arrayOf("+12", "+6", "0", "-6", "-12")
private val FREQ_GRID = floatArrayOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)
private val FREQ_GRID_LABELS = arrayOf("50", "100", "200", "500", "1k", "2k", "5k", "10k")

private val LN_MIN_FREQ: Float = ln(DspEngineConstants.MIN_FREQ_HZ)
private val LN_FREQ_SPAN: Float = ln(DspEngineConstants.MAX_FREQ_HZ / DspEngineConstants.MIN_FREQ_HZ)

private val FreqLabelStrip = 16.dp
private val NodeTouchRadius = 22.dp // 44dp touch target

// ---------------------------------------------------------------------------------------------
// Cached draw resources
// ---------------------------------------------------------------------------------------------

/** Pixel metrics, strokes and the dash effect; rebuilt only when [Density] changes. */
private class EqCanvasMetrics(
    val hairline: Float,
    val labelStrip: Float,
    val labelPad: Float,
    val nodeRadius: Float,
    val selectedNodeRadius: Float,
    val selectionRingRadius: Float,
    val centerPinRadius: Float,
    val peakTickWidth: Float,
    val ledRadius: Float,
    val readoutGap: Float,
    val readoutPadH: Float,
    val readoutPadV: Float,
    val readoutCorner: CornerRadius,
    val legendDashWidth: Float,
    val dashEffect: PathEffect,
    val rtaStroke: Stroke,
    val baseStroke: Stroke,
    val eqStroke: Stroke,
    val nodeRingStroke: Stroke,
    val hairlineStroke: Stroke,
)

private fun Density.eqCanvasMetrics(): EqCanvasMetrics {
    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f)
    val hairline = 1.dp.toPx()
    return EqCanvasMetrics(
        hairline = hairline,
        labelStrip = FreqLabelStrip.toPx(),
        labelPad = 6.dp.toPx(),
        nodeRadius = 5.5.dp.toPx(),
        selectedNodeRadius = 6.5.dp.toPx(),
        selectionRingRadius = 12.dp.toPx(),
        centerPinRadius = 2.dp.toPx(),
        peakTickWidth = 1.5.dp.toPx(),
        ledRadius = 3.dp.toPx(),
        readoutGap = 16.dp.toPx(),
        readoutPadH = 6.dp.toPx(),
        readoutPadV = 3.dp.toPx(),
        readoutCorner = CornerRadius(3.dp.toPx()),
        legendDashWidth = 14.dp.toPx(),
        dashEffect = dash,
        rtaStroke = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        baseStroke = Stroke(
            width = 1.4.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = dash,
        ),
        eqStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        nodeRingStroke = Stroke(width = 1.6.dp.toPx()),
        hairlineStroke = Stroke(width = hairline),
    )
}

/** Pre-measured static labels; rebuilt only when palette / density / measurer change. */
private class EqStaticLabels(
    val freq: Array<TextLayoutResult>,
    val db: Array<TextLayoutResult>,
    val legend: TextLayoutResult,
    val limiter: TextLayoutResult,
)

// ---------------------------------------------------------------------------------------------
// Composable
// ---------------------------------------------------------------------------------------------

/**
 * Hero EQ + RTA canvas.
 *
 * Performance contract (low-end Adreno 610 class GPUs):
 * - [rtaFrameState] is read **only inside the draw scope**, so live spectrum frames trigger
 *   redraws but zero recompositions.
 * - All [Path]s, [Stroke]s, the dash [PathEffect] and grid label layouts are remembered;
 *   the draw block performs no allocations in steady state.
 * - The EQ curve is pre-sampled into a [FloatArray] keyed on `(nodes, tilt, CURVE_RESOLUTION)`
 *   and never re-evaluated per RTA frame.
 */
@Composable
fun EqRtaCanvas(
    nodes: List<EqNode>,
    tilt: TiltConfig,
    selectedNodeId: String?,
    rtaFrameState: State<RtaFrame>,
    showEstimatedBase: Boolean,
    showPeakHold: Boolean,
    rtaPermissionGranted: Boolean,
    isMasterEnabled: Boolean,
    onSelectNode: (String?) -> Unit,
    onUpdateNode: (EqNode) -> Unit,
    onResetNodeGain: (String) -> Unit,
    onRequestRtaPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val textMeasurer = rememberTextMeasurer()

    // Always-fresh references for the long-lived pointerInput(Unit) coroutines.
    val latestNodes by rememberUpdatedState(nodes)
    val latestOnSelect by rememberUpdatedState(onSelectNode)
    val latestOnUpdate by rememberUpdatedState(onUpdateNode)
    val latestOnReset by rememberUpdatedState(onResetNodeGain)
    val latestHaptic by rememberUpdatedState(haptic)

    // Pre-allocated paths: rewound and rebuilt in place on every draw.
    val rtaStrokePath = remember { Path() }
    val rtaFillPath = remember { Path() }
    val basePath = remember { Path() }
    val eqCurvePath = remember { Path() }
    val eqFillPath = remember { Path() }

    val metrics = remember(density) { density.eqCanvasMetrics() }

    val staticLabels = remember(palette, density, textMeasurer) {
        val gridStyle = MonoMicroLabelStyle.copy(color = palette.inkMuted)
        EqStaticLabels(
            freq = Array(FREQ_GRID_LABELS.size) { textMeasurer.measure(FREQ_GRID_LABELS[it], gridStyle) },
            db = Array(DB_GRID_LABELS.size) { textMeasurer.measure(DB_GRID_LABELS[it], gridStyle) },
            legend = textMeasurer.measure("EST. BASE (PRE-EQ)", MonoMicroLabelStyle.copy(color = palette.inkSecondary)),
            limiter = textMeasurer.measure("LIM", MonoMicroLabelStyle.copy(color = palette.inkSecondary)),
        )
    }

    // Lazily filled per-integer-dBFS readout layouts: amortized zero allocation per frame.
    val peakLabelCache = remember(palette, density, textMeasurer) {
        arrayOfNulls<TextLayoutResult>(PEAK_LABEL_FLOOR_DB + 1)
    }
    val peakLabelStyle = remember(palette) { MonoMicroLabelStyle.copy(color = palette.inkSecondary) }

    // Static EQ curve, sampled once per node/tilt change (not per RTA frame).
    val curveDb = remember(nodes, tilt, CURVE_RESOLUTION) {
        FloatArray(CURVE_RESOLUTION) { i ->
            val freq = BiquadCurveFitter.logFrequencyAt(i / (CURVE_RESOLUTION - 1f))
            BiquadCurveFitter.evaluateCombinedDb(nodes, tilt, freq)
        }
    }

    // Selected-node readout is measured in composition (changes only with nodes/selection).
    val selectedNode = nodes.firstOrNull { it.id == selectedNodeId }
    val selectedReadout = remember(selectedNode, palette, density, textMeasurer) {
        selectedNode?.let { node ->
            textMeasurer.measure(nodeReadoutText(node), MonoMicroLabelStyle.copy(color = palette.inkPrimary))
        }
    }

    Box(modifier = modifier.fillMaxWidth().defaultMinSize(minHeight = 220.dp)) {
        Canvas(
            modifier = Modifier
                .matchParentSize()
                .clipToBounds()
                .semantics { contentDescription = "Parametric EQ curve with live spectrum analyzer" }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { pos ->
                            val plotW = size.width.toFloat().coerceAtLeast(1f)
                            val plotH = (size.height - FreqLabelStrip.toPx()).coerceAtLeast(1f)
                            latestOnSelect(hitTestNode(latestNodes, pos, plotW, plotH, NodeTouchRadius.toPx()))
                        },
                        onDoubleTap = { pos ->
                            val plotW = size.width.toFloat().coerceAtLeast(1f)
                            val plotH = (size.height - FreqLabelStrip.toPx()).coerceAtLeast(1f)
                            val id = hitTestNode(latestNodes, pos, plotW, plotH, NodeTouchRadius.toPx())
                            if (id != null) {
                                latestHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnSelect(id)
                                latestOnReset(id)
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        // Tap detector consumes the down, so don't require it unconsumed.
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val plotW = size.width.toFloat().coerceAtLeast(1f)
                        val plotH = (size.height - FreqLabelStrip.toPx()).coerceAtLeast(1f)
                        val nodeId = hitTestNode(latestNodes, down.position, plotW, plotH, NodeTouchRadius.toPx())
                            ?: return@awaitEachGesture // Not on a node: let parents scroll.
                        val startNode = latestNodes.firstOrNull { it.id == nodeId } ?: return@awaitEachGesture
                        val startNormX = freqToNorm(startNode.frequencyHz)
                        val startGain = startNode.gainDb
                        val pxPerDb = plotH / (2f * DISPLAY_DB_RANGE)

                        val slopChange = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                        } ?: return@awaitEachGesture

                        latestOnSelect(nodeId)
                        latestHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        draggedNode(
                            latest = latestNodes.firstOrNull { it.id == nodeId },
                            startNormX = startNormX,
                            startGain = startGain,
                            dx = slopChange.position.x - down.position.x,
                            dy = slopChange.position.y - down.position.y,
                            plotW = plotW,
                            pxPerDb = pxPerDb,
                        )?.let { latestOnUpdate(it) }

                        drag(down.id) { change ->
                            change.consume()
                            draggedNode(
                                latest = latestNodes.firstOrNull { it.id == nodeId },
                                startNormX = startNormX,
                                startGain = startGain,
                                dx = change.position.x - down.position.x,
                                dy = change.position.y - down.position.y,
                                plotW = plotW,
                                pxPerDb = pxPerDb,
                            )?.let { latestOnUpdate(it) }
                        }
                    }
                },
        ) {
            // Live analyzer state is read ONLY here: draw invalidation, zero recomposition.
            val frame = rtaFrameState.value

            val plotW = size.width
            val plotH = (size.height - metrics.labelStrip).coerceAtLeast(1f)
            val hairline = metrics.hairline

            // ---- Flat plot surface + grid ------------------------------------------------
            drawRect(color = palette.surface, size = Size(plotW, plotH))

            for (i in FREQ_GRID.indices) {
                val x = plotW * freqToNorm(FREQ_GRID[i])
                drawLine(
                    color = palette.gridLine,
                    start = Offset(x, 0f),
                    end = Offset(x, plotH),
                    strokeWidth = hairline,
                )
                val label = staticLabels.freq[i]
                val lx = (x - label.size.width / 2f).coerceIn(0f, max(0f, plotW - label.size.width))
                drawText(
                    textLayoutResult = label,
                    topLeft = Offset(lx, plotH + (metrics.labelStrip - label.size.height) / 2f),
                )
            }

            for (i in DB_GRID.indices) {
                val db = DB_GRID[i]
                val y = eqDbToY(db, plotH)
                val isDatum = db == 0f
                drawLine(
                    color = if (isDatum) palette.inkMuted.copy(alpha = 0.7f) else palette.gridLine,
                    start = Offset(0f, y),
                    end = Offset(plotW, y),
                    strokeWidth = hairline,
                )
                val label = staticLabels.db[i]
                drawText(
                    textLayoutResult = label,
                    topLeft = Offset(metrics.labelPad, y - label.size.height - hairline),
                )
            }

            drawLine(
                color = palette.hairline,
                start = Offset(0f, plotH - hairline / 2f),
                end = Offset(plotW, plotH - hairline / 2f),
                strokeWidth = hairline,
            )

            clipRect(left = 0f, top = 0f, right = plotW, bottom = plotH) {
                if (rtaPermissionGranted) {
                    val live = frame.liveDb
                    val freqs = frame.binFrequenciesHz
                    val n = live.size
                    val freqsValid = n >= 2 && freqs.size == n && freqs[n - 1] > freqs[0]

                    // ---- Layer 1: live RTA fill + stroke -----------------------------------
                    if (n >= 2) {
                        buildSmoothPath(
                            path = rtaStrokePath,
                            count = n,
                            xAt = { i -> binX(i, n, freqs, freqsValid, plotW) },
                            yAt = { i -> rtaDbToY(live[i], plotH) },
                        )
                        rtaFillPath.rewind()
                        rtaFillPath.addPath(rtaStrokePath)
                        rtaFillPath.lineTo(binX(n - 1, n, freqs, freqsValid, plotW), plotH)
                        rtaFillPath.lineTo(binX(0, n, freqs, freqsValid, plotW), plotH)
                        rtaFillPath.close()

                        val fillColor = if (isMasterEnabled) palette.rtaFill else palette.rtaFill.copy(alpha = palette.rtaFill.alpha * 0.5f)
                        val strokeColor = if (isMasterEnabled) palette.rtaStroke else palette.rtaStroke.copy(alpha = palette.rtaStroke.alpha * 0.55f)
                        drawPath(path = rtaFillPath, color = fillColor)
                        drawPath(path = rtaStrokePath, color = strokeColor, style = metrics.rtaStroke)
                    }

                    // ---- Layer 2: decaying peak-hold ticks ---------------------------------
                    if (showPeakHold && n >= 2) {
                        val peaks = frame.peakHoldDb
                        val count = min(n, peaks.size)
                        val halfWidth = max(metrics.hairline * 1.5f, plotW / n * 0.32f)
                        val tickColor = palette.inkSecondary.copy(alpha = if (isMasterEnabled) 0.75f else 0.4f)
                        for (i in 0 until count) {
                            val p = peaks[i]
                            if (!p.isFinite() || p <= RTA_FLOOR_DB) continue
                            val x = binX(i, n, freqs, freqsValid, plotW)
                            val y = rtaDbToY(p, plotH)
                            drawLine(
                                color = tickColor,
                                start = Offset(x - halfWidth, y),
                                end = Offset(x + halfWidth, y),
                                strokeWidth = metrics.peakTickWidth,
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    // ---- Layer 3: dashed estimated base (pre-EQ) ghost ---------------------
                    if (showEstimatedBase) {
                        val base = frame.estimatedBaseDb
                        val bn = base.size
                        if (bn >= 2) {
                            val baseFreqsValid = freqs.size == bn && freqs[bn - 1] > freqs[0]
                            buildSmoothPath(
                                path = basePath,
                                count = bn,
                                xAt = { i -> binX(i, bn, freqs, baseFreqsValid, plotW) },
                                yAt = { i -> rtaDbToY(base[i], plotH) },
                            )
                            drawPath(path = basePath, color = palette.ghostBase, style = metrics.baseStroke)
                        }
                    }
                }

                // ---- Layer 4: EQ curve + faint area tint from the 0 dB datum ---------------
                buildSmoothPath(
                    path = eqCurvePath,
                    count = CURVE_RESOLUTION,
                    xAt = { i -> plotW * i / (CURVE_RESOLUTION - 1f) },
                    yAt = { i -> eqDbToY(curveDb[i], plotH) },
                )
                val zeroY = eqDbToY(0f, plotH)
                eqFillPath.rewind()
                eqFillPath.addPath(eqCurvePath)
                eqFillPath.lineTo(plotW, zeroY)
                eqFillPath.lineTo(0f, zeroY)
                eqFillPath.close()
                drawPath(
                    path = eqFillPath,
                    color = if (isMasterEnabled) palette.accentSoft else palette.inkMuted.copy(alpha = 0.06f),
                )
                drawPath(
                    path = eqCurvePath,
                    color = if (isMasterEnabled) palette.accent else palette.inkMuted,
                    style = metrics.eqStroke,
                )
            }

            // ---- Layer 3b: legend, live peak readout and limiter LED ------------------------
            if (rtaPermissionGranted) {
                val top = metrics.labelPad
                if (showEstimatedBase) {
                    val legend = staticLabels.legend
                    val midY = top + legend.size.height / 2f
                    val lineStart = metrics.labelPad
                    drawLine(
                        color = palette.ghostBase,
                        start = Offset(lineStart, midY),
                        end = Offset(lineStart + metrics.legendDashWidth, midY),
                        strokeWidth = metrics.baseStroke.width,
                        pathEffect = metrics.dashEffect,
                    )
                    drawText(
                        textLayoutResult = legend,
                        topLeft = Offset(lineStart + metrics.legendDashWidth + metrics.labelPad, top),
                    )
                }

                val lim = staticLabels.limiter
                val ledCx = plotW - metrics.labelPad - metrics.ledRadius
                val ledCy = top + lim.size.height / 2f
                if (frame.isLimiterEngaging) {
                    drawCircle(color = palette.peakAlertSoft, radius = metrics.ledRadius * 2f, center = Offset(ledCx, ledCy))
                    drawCircle(color = palette.peakAlert, radius = metrics.ledRadius, center = Offset(ledCx, ledCy))
                } else {
                    drawCircle(
                        color = palette.inkMuted,
                        radius = metrics.ledRadius - metrics.hairline / 2f,
                        center = Offset(ledCx, ledCy),
                        style = metrics.hairlineStroke,
                    )
                }
                val limX = ledCx - metrics.ledRadius - metrics.labelPad * 0.6f - lim.size.width
                drawText(textLayoutResult = lim, topLeft = Offset(limX, top))

                val peakIndex = peakLabelIndex(frame.peakDbFs)
                val peakLayout = peakLabelCache[peakIndex]
                    ?: textMeasurer.measure(peakLabelText(peakIndex), peakLabelStyle).also {
                        peakLabelCache[peakIndex] = it
                    }
                drawText(
                    textLayoutResult = peakLayout,
                    topLeft = Offset(limX - metrics.labelPad - peakLayout.size.width, top),
                )
            }

            // ---- Layer 5: parametric nodes -------------------------------------------------
            var selX = 0f
            var selY = 0f
            for (i in nodes.indices) {
                val node = nodes[i]
                val cx = plotW * freqToNorm(node.frequencyHz)
                val cy = eqDbToY(displayGain(node), plotH)
                val nodeColor = if (isMasterEnabled && node.enabled) palette.accent else palette.inkMuted
                val center = Offset(cx, cy)
                if (node.id == selectedNodeId) {
                    selX = cx
                    selY = cy
                    drawCircle(color = nodeColor, radius = metrics.selectionRingRadius, center = center, style = metrics.hairlineStroke)
                    drawCircle(color = nodeColor, radius = metrics.selectedNodeRadius, center = center)
                    drawCircle(color = palette.surface, radius = metrics.centerPinRadius, center = center)
                } else {
                    drawCircle(color = palette.surface, radius = metrics.nodeRadius, center = center)
                    drawCircle(color = nodeColor, radius = metrics.nodeRadius, center = center, style = metrics.nodeRingStroke)
                }
            }

            // Selected node readout pill (layout pre-measured in composition).
            if (selectedReadout != null) {
                val pillW = selectedReadout.size.width + metrics.readoutPadH * 2f
                val pillH = selectedReadout.size.height + metrics.readoutPadV * 2f
                val edge = metrics.labelPad
                val px = (selX - pillW / 2f).coerceIn(edge, max(edge, plotW - pillW - edge))
                var py = selY - metrics.readoutGap - pillH
                if (py < edge) py = selY + metrics.readoutGap
                drawRoundRect(
                    color = palette.surfaceElevated,
                    topLeft = Offset(px, py),
                    size = Size(pillW, pillH),
                    cornerRadius = metrics.readoutCorner,
                )
                drawRoundRect(
                    color = palette.hairline,
                    topLeft = Offset(px, py),
                    size = Size(pillW, pillH),
                    cornerRadius = metrics.readoutCorner,
                    style = metrics.hairlineStroke,
                )
                drawText(
                    textLayoutResult = selectedReadout,
                    topLeft = Offset(px + metrics.readoutPadH, py + metrics.readoutPadV),
                )
            }
        }

        if (!rtaPermissionGranted) {
            val pillShape = RoundedCornerShape(50)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = FreqLabelStrip + 10.dp)
                    .clip(pillShape)
                    .background(palette.canvas)
                    .border(1.dp, palette.hairline, pillShape)
                    .clickable(role = Role.Button, onClick = onRequestRtaPermission)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrecisionGlyphIcon(
                    glyph = PrecisionGlyph.ANALYZER,
                    color = palette.inkSecondary,
                    size = 12.dp,
                    strokeWidth = 1.5.dp,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Enable Live RTA",
                    style = MonoMicroLabelStyle,
                    color = palette.inkSecondary,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Allocation-free mapping helpers
// ---------------------------------------------------------------------------------------------

private fun freqToNorm(freqHz: Float): Float {
    if (!freqHz.isFinite() || freqHz <= 0f) return 0f
    return ((ln(freqHz) - LN_MIN_FREQ) / LN_FREQ_SPAN).coerceIn(0f, 1f)
}

/** Maps EQ gain onto the -18..+18 dB display window (0 dB at vertical centre). */
private fun eqDbToY(db: Float, plotH: Float): Float {
    val d = if (db.isFinite()) db.coerceIn(-DISPLAY_DB_RANGE, DISPLAY_DB_RANGE) else 0f
    return plotH * (0.5f - d / (2f * DISPLAY_DB_RANGE))
}

/** Maps analyzer level onto -72..0 dB (0 dB at top). */
private fun rtaDbToY(db: Float, plotH: Float): Float {
    val d = if (db.isFinite()) db.coerceIn(RTA_FLOOR_DB, 0f) else RTA_FLOOR_DB
    return plotH * (d / RTA_FLOOR_DB)
}

private fun binX(index: Int, count: Int, freqs: FloatArray, freqsValid: Boolean, plotW: Float): Float =
    if (freqsValid) {
        plotW * freqToNorm(freqs[index])
    } else {
        plotW * index / (count - 1).coerceAtLeast(1).toFloat()
    }

private fun FilterType.isPassFilter(): Boolean = this == FilterType.LOW_PASS || this == FilterType.HIGH_PASS

/** Pass filters ignore gain, so their handle rides the 0 dB datum. */
private fun displayGain(node: EqNode): Float = if (node.type.isPassFilter()) 0f else node.gainDb

/**
 * Midpoint quadratic smoothing through `count` points. Inline so the coordinate lambdas
 * compile away: no closures, no allocations.
 */
private inline fun buildSmoothPath(
    path: Path,
    count: Int,
    xAt: (Int) -> Float,
    yAt: (Int) -> Float,
) {
    path.rewind()
    if (count <= 0) return
    var px = xAt(0)
    var py = yAt(0)
    path.moveTo(px, py)
    for (i in 1 until count) {
        val x = xAt(i)
        val y = yAt(i)
        path.quadraticTo(px, py, (px + x) / 2f, (py + y) / 2f)
        px = x
        py = y
    }
    path.lineTo(px, py)
}

private fun peakLabelIndex(peakDbFs: Float): Int {
    if (!peakDbFs.isFinite()) return PEAK_LABEL_FLOOR_DB
    return (-peakDbFs).roundToInt().coerceIn(0, PEAK_LABEL_FLOOR_DB)
}

private fun peakLabelText(index: Int): String = if (index == 0) "PK 0 dBFS" else "PK -$index dBFS"

// ---------------------------------------------------------------------------------------------
// Gesture helpers
// ---------------------------------------------------------------------------------------------

/** Nearest node whose handle lies within [radiusPx] of [pos], or `null`. */
private fun hitTestNode(
    nodes: List<EqNode>,
    pos: Offset,
    plotW: Float,
    plotH: Float,
    radiusPx: Float,
): String? {
    var bestId: String? = null
    var bestDistSq = radiusPx * radiusPx
    for (i in nodes.indices) {
        val node = nodes[i]
        val dx = plotW * freqToNorm(node.frequencyHz) - pos.x
        val dy = eqDbToY(displayGain(node), plotH) - pos.y
        val distSq = dx * dx + dy * dy
        if (distSq <= bestDistSq) {
            bestDistSq = distSq
            bestId = node.id
        }
    }
    return bestId
}

/**
 * Applies a drag offset (measured from the initial touch) to the freshest copy of the node.
 * X maps to log frequency over 20 Hz..20 kHz; Y maps to gain over -24..+24 dB.
 * Returns `null` when nothing changed.
 */
private fun draggedNode(
    latest: EqNode?,
    startNormX: Float,
    startGain: Float,
    dx: Float,
    dy: Float,
    plotW: Float,
    pxPerDb: Float,
): EqNode? {
    if (latest == null) return null
    val normX = (startNormX + dx / plotW).coerceIn(0f, 1f)
    val rawFreq = BiquadCurveFitter.logFrequencyAt(normX)
    val freq = (if (rawFreq < 1000f) rawFreq.roundToInt().toFloat() else (rawFreq / 10f).roundToInt() * 10f)
        .coerceIn(DspEngineConstants.MIN_FREQ_HZ, DspEngineConstants.MAX_FREQ_HZ)
    val gain = if (latest.type.isPassFilter()) {
        latest.gainDb
    } else {
        val raw = (startGain - dy / pxPerDb)
            .coerceIn(DspEngineConstants.MIN_EQ_GAIN_DB, DspEngineConstants.MAX_EQ_GAIN_DB)
        (raw * 10f).roundToInt() / 10f
    }
    if (freq == latest.frequencyHz && gain == latest.gainDb) return null
    return latest.copy(frequencyHz = freq, gainDb = gain)
}

private fun filterTag(type: FilterType): String = when (type) {
    FilterType.PEAKING -> "PK"
    FilterType.LOW_SHELF -> "LS"
    FilterType.HIGH_SHELF -> "HS"
    FilterType.LOW_PASS -> "LP"
    FilterType.HIGH_PASS -> "HP"
}

private fun nodeReadoutText(node: EqNode): String {
    val freq = BiquadCurveFitter.formatFrequency(node.frequencyHz)
    val value = if (node.type.isPassFilter()) {
        "Q " + String.format(Locale.US, "%.2f", node.q)
    } else {
        BiquadCurveFitter.formatDb(node.gainDb)
    }
    return filterTag(node.type) + "  " + freq + "  " + value
}
