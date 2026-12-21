package dev.decibelle.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.decibelle.app.data.DecibelleUiState
import dev.decibelle.app.ui.components.EqRtaCanvas
import dev.decibelle.app.ui.components.NashvilleHarmonyBar
import dev.decibelle.app.ui.components.PrecisionHeader
import dev.decibelle.app.ui.components.TactileFader
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.MonoReadoutStyle
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.harmony.HarmonySnapshot
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.math.ChannelBalanceMath
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.RtaFrame
import dev.decibelle.core.dsp.safety.OutputDeviceMatcher
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

@Composable
fun ConsoleScreen(
    state: DecibelleUiState,
    rtaFrameState: State<RtaFrame>,
    harmonySnapshot: HarmonySnapshot,
    isBassEarRunning: Boolean,
    bassEarSupported: Boolean,
    onDevicePillClick: () -> Unit,
    onToggleAbBypass: () -> Unit,
    onToggleMaster: (Boolean) -> Unit,
    onUpdateProfile: ((DspProfile) -> DspProfile) -> Unit,
    onRequestRtaPermission: () -> Unit,
    onToggleKeyLock: () -> Unit,
    onCycleLockedKey: () -> Unit,
    onToggleBassEar: () -> Unit,
    onDismissSafetyBanner: () -> Unit,
    onReclaimEffects: () -> Unit,
    onOpenDynamics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val profile = state.activeProfile
    var selectedNodeId by remember(profile.id) {
        mutableStateOf(profile.eqNodes.getOrNull(profile.eqNodes.size / 2)?.id)
    }
    val selectedNode = profile.eqNodes.find { it.id == selectedNodeId }

    val hasSafetyClamp = state.safetyBanner != null ||
        (OutputDeviceMatcher.isHighSensitivityRoute(state.activeDevice.routeType) &&
            profile.preGainDb >= DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        PrecisionHeader(
            activeDevice = state.activeDevice,
            isMasterEnabled = state.isMasterEnabled,
            isAbBypassActive = state.isAbBypassActive,
            loudnessMatchedAb = state.loudnessMatchedAb,
            hasSafetyClamp = hasSafetyClamp,
            onDevicePillClick = onDevicePillClick,
            onToggleAbBypass = onToggleAbBypass,
            onToggleMaster = onToggleMaster,
        )

        // Contextual alert strip (only visible when ear-safety clamp or OEM reclamation fired)
        state.safetyBanner?.let { banner ->
            StatusBanner(
                text = banner.message,
                actionLabel = "OK",
                isAlert = true,
                onAction = onDismissSafetyBanner,
            )
        }
        if (state.diagnostics.controlLost && state.isMasterEnabled) {
            StatusBanner(
                text = "System audio manager reclaimed DSP control.",
                actionLabel = "RECLAIM",
                isAlert = true,
                onAction = onReclaimEffects,
            )
        }

        // Hero Interactive EQ + Live RTA + Estimated Base Canvas
        EqRtaCanvas(
            nodes = profile.eqNodes,
            tilt = profile.tilt,
            selectedNodeId = selectedNodeId,
            rtaFrameState = rtaFrameState,
            showEstimatedBase = state.showEstimatedBase,
            showPeakHold = state.showPeakHold,
            rtaPermissionGranted = state.rtaPermissionGranted,
            isMasterEnabled = state.isMasterEnabled && !state.isAbBypassActive,
            onSelectNode = { selectedNodeId = it },
            onUpdateNode = { updated ->
                onUpdateProfile { current ->
                    current.copy(
                        eqNodes = current.eqNodes.map { if (it.id == updated.id) updated else it },
                    )
                }
            },
            onResetNodeGain = { nodeId ->
                onUpdateProfile { current ->
                    current.copy(
                        eqNodes = current.eqNodes.map {
                            if (it.id == nodeId) it.copy(gainDb = 0f) else it
                        },
                    )
                }
            },
            onRequestRtaPermission = onRequestRtaPermission,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )

        // Optional Nashville Number System Harmony Strip
        if (state.harmonyEnabled) {
            NashvilleHarmonyBar(
                snapshot = harmonySnapshot,
                isBassEarRunning = isBassEarRunning,
                bassEarSupported = bassEarSupported,
                onToggleKeyLock = onToggleKeyLock,
                onCycleLockedKey = onCycleLockedKey,
                onToggleBassEar = onToggleBassEar,
            )
        }

        // Slim Node Inspector Strip
        NodeInspectorStrip(
            selectedNode = selectedNode,
            canAdd = profile.eqNodes.size < DspEngineConstants.MAX_EQ_BANDS,
            canRemove = profile.eqNodes.size > 1,
            onCycleType = {
                selectedNode?.let { node ->
                    val values = FilterType.entries
                    val next = values[(node.type.ordinal + 1) % values.size]
                    onUpdateProfile { current ->
                        current.copy(eqNodes = current.eqNodes.map { if (it.id == node.id) it.copy(type = next) else it })
                    }
                }
            },
            onStepQ = { delta ->
                selectedNode?.let { node ->
                    val nextQ = (node.q + delta).coerceIn(0.25f, 10f)
                    onUpdateProfile { current ->
                        current.copy(eqNodes = current.eqNodes.map { if (it.id == node.id) it.copy(q = nextQ) else it })
                    }
                }
            },
            onAddNode = {
                if (profile.eqNodes.size < DspEngineConstants.MAX_EQ_BANDS) {
                    val sorted = profile.eqNodes.sortedBy { it.frequencyHz }
                    val newFreq = findLargestLogGapFrequency(sorted)
                    val newId = "node-${UUID.randomUUID().toString().take(6)}"
                    val newNode = EqNode(
                        id = newId,
                        frequencyHz = newFreq,
                        gainDb = 0f,
                        q = 1.0f,
                        type = FilterType.PEAKING,
                    )
                    selectedNodeId = newId
                    onUpdateProfile { current -> current.copy(eqNodes = (current.eqNodes + newNode).sortedBy { it.frequencyHz }) }
                }
            },
            onRemoveSelected = {
                selectedNode?.let { target ->
                    if (profile.eqNodes.size > 1) {
                        val remaining = profile.eqNodes.filterNot { it.id == target.id }
                        selectedNodeId = remaining.firstOrNull()?.id
                        onUpdateProfile { current -> current.copy(eqNodes = remaining) }
                    }
                }
            },
            onFlattenAll = {
                onUpdateProfile { current ->
                    current.copy(
                        eqNodes = current.eqNodes.map { it.copy(gainDb = 0f) },
                        tilt = current.tilt.copy(tiltDbPerOct = 0f, bassBoostDb = 0f),
                    )
                }
            },
        )

        // Core Strip (Pre-Gain + Tilt + Bass + Limiter Status)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val preGainBadge = when {
                profile.preGainDb <= -10f -> "NIGHT"
                profile.preGainDb > 0.05f -> "LIMITER"
                else -> null
            }
            TactileFader(
                label = "Pre-Gain",
                value = profile.preGainDb,
                valueRange = DspEngineConstants.MIN_PRE_GAIN_DB..DspEngineConstants.MAX_PRE_GAIN_DB,
                valueFormatter = { BiquadCurveFitter.formatDb(it, showPlus = true) },
                onValueChange = { next ->
                    onUpdateProfile { it.copy(preGainDb = next) }
                },
                detentValue = 0f,
                dangerThreshold = 0.05f,
                badgeText = preGainBadge,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TactileFader(
                    label = "Tilt",
                    value = profile.tilt.tiltDbPerOct,
                    valueRange = -6f..6f,
                    valueFormatter = { String.format(Locale.US, "%+.1f dB/oct", it) },
                    onValueChange = { next ->
                        onUpdateProfile { it.copy(tilt = it.tilt.copy(enabled = true, tiltDbPerOct = next)) }
                    },
                    detentValue = 0f,
                    modifier = Modifier.weight(1f),
                )
                val bassBadge = when {
                    profile.tilt.bassBoostDb > 12f -> "HEADROOM"
                    profile.tilt.bassBoostDb > 0.5f && profile.tilt.cleanBassPunch -> "PUNCH"
                    profile.tilt.bassBoostDb > 0.5f -> "RAW"
                    else -> null
                }
                TactileFader(
                    label = "Bass",
                    value = profile.tilt.bassBoostDb,
                    valueRange = -6f..24f,
                    valueFormatter = { BiquadCurveFitter.formatDb(it, showPlus = true) },
                    onValueChange = { next ->
                        onUpdateProfile { it.copy(tilt = it.tilt.copy(enabled = true, bassBoostDb = next)) }
                    },
                    detentValue = 0f,
                    dangerThreshold = 12f,
                    badgeText = bassBadge,
                    modifier = Modifier.weight(1f),
                )
            }

            // Minimal telemetry readout line
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryChip(
                    label = "LIM ${String.format(Locale.US, "%.1f", profile.limiter.thresholdDb)} dBFS",
                    active = profile.limiter.enabled && state.isMasterEnabled,
                    onClick = onOpenDynamics,
                )
                TelemetryChip(
                    label = ChannelBalanceMath.formatBalanceCompact(profile.channelBalanceDb),
                    active = abs(profile.channelBalanceDb) >= 0.05f,
                    onClick = onOpenDynamics,
                )
                TelemetryChip(
                    label = if (profile.mbcEnabled) "MBC ON" else "MBC OFF",
                    active = profile.mbcEnabled,
                    onClick = onOpenDynamics,
                )
                TelemetryChip(
                    label = if (profile.iso226.enabled) "ISO 226 ON" else "ISO 226 OFF",
                    active = profile.iso226.enabled,
                    onClick = null,
                )
            }
        }
    }
}

@Composable
private fun NodeInspectorStrip(
    selectedNode: EqNode?,
    canAdd: Boolean,
    canRemove: Boolean,
    onCycleType: () -> Unit,
    onStepQ: (Float) -> Unit,
    onAddNode: () -> Unit,
    onRemoveSelected: () -> Unit,
    onFlattenAll: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    Column(modifier = Modifier.fillMaxWidth().background(palette.canvas)) {
        HorizontalDivider(thickness = 1.dp, color = palette.hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectedNode != null) {
                TinyChip(
                    text = shortFilterLabel(selectedNode.type),
                    active = true,
                    onClick = onCycleType,
                )
                Text(
                    text = BiquadCurveFitter.formatFrequency(selectedNode.frequencyHz),
                    style = MonoReadoutStyle,
                    color = palette.inkPrimary,
                )
                Text(
                    text = BiquadCurveFitter.formatDb(selectedNode.gainDb),
                    style = MonoReadoutStyle,
                    color = palette.accent,
                )
                TinyChip(text = "Q−", onClick = { onStepQ(-0.25f) })
                Text(
                    text = String.format(Locale.US, "Q %.2f", selectedNode.q),
                    style = MonoMicroLabelStyle,
                    color = palette.inkSecondary,
                )
                TinyChip(text = "Q+", onClick = { onStepQ(0.25f) })
            } else {
                Text(
                    text = "Tap a curve node to edit",
                    style = MonoMicroLabelStyle,
                    color = palette.inkMuted,
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            if (canAdd) TinyChip(text = "+NODE", onClick = onAddNode)
            if (canRemove && selectedNode != null) TinyChip(text = "−", onClick = onRemoveSelected)
            TinyChip(text = "FLAT", onClick = onFlattenAll)
        }
        HorizontalDivider(thickness = 1.dp, color = palette.hairline)
    }
}

@Composable
private fun StatusBanner(
    text: String,
    actionLabel: String,
    isAlert: Boolean,
    onAction: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    val bg = if (isAlert) palette.peakAlertSoft else palette.accentSoft
    val fg = if (isAlert) palette.peakAlert else palette.accent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = fg,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        Text(
            text = actionLabel,
            style = MonoMicroLabelStyle,
            color = fg,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .border(1.dp, fg.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                .clickable(onClick = onAction)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun TinyChip(
    text: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val palette = DecibelleTheme.palette
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (active) palette.accentSoft else palette.surface)
            .border(1.dp, if (active) palette.accent else palette.hairline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MonoMicroLabelStyle,
            color = if (active) palette.accent else palette.inkSecondary,
        )
    }
}

@Composable
private fun TelemetryChip(
    label: String,
    active: Boolean,
    onClick: (() -> Unit)?,
) {
    val palette = DecibelleTheme.palette
    Text(
        text = label,
        style = MonoMicroLabelStyle,
        color = if (active) palette.accent else palette.inkMuted,
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

private fun shortFilterLabel(type: FilterType): String = when (type) {
    FilterType.PEAKING -> "PK"
    FilterType.LOW_SHELF -> "LS"
    FilterType.HIGH_SHELF -> "HS"
    FilterType.LOW_PASS -> "LP"
    FilterType.HIGH_PASS -> "HP"
}

private fun findLargestLogGapFrequency(sortedNodes: List<EqNode>): Float {
    if (sortedNodes.isEmpty()) return 1000f
    var bestStartX = 0f
    var bestEndX = BiquadCurveFitter.normalizedXForFrequency(sortedNodes.first().frequencyHz)
    var bestGap = bestEndX - bestStartX

    for (i in 0 until sortedNodes.lastIndex) {
        val x0 = BiquadCurveFitter.normalizedXForFrequency(sortedNodes[i].frequencyHz)
        val x1 = BiquadCurveFitter.normalizedXForFrequency(sortedNodes[i + 1].frequencyHz)
        val gap = x1 - x0
        if (gap > bestGap) {
            bestGap = gap
            bestStartX = x0
            bestEndX = x1
        }
    }

    val lastX = BiquadCurveFitter.normalizedXForFrequency(sortedNodes.last().frequencyHz)
    if (1f - lastX > bestGap) {
        bestStartX = lastX
        bestEndX = 1f
    }

    return BiquadCurveFitter.logFrequencyAt(((bestStartX + bestEndX) * 0.5f).coerceIn(0.03f, 0.97f))
}
