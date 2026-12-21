package dev.decibelle.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.decibelle.app.data.DecibelleUiState
import dev.decibelle.app.ui.components.TactileFader
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.math.ChannelBalanceMath
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.MbcBandConfig
import java.util.Locale

@Composable
fun DynamicsScreen(
    state: DecibelleUiState,
    onUpdateProfile: ((DspProfile) -> DspProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val profile = state.activeProfile
    var selectedBandIndex by remember { mutableIntStateOf(0) }
    val bands = profile.mbcBands.ifEmpty { DspProfile.defaultMbcBands() }
    val safeIndex = selectedBandIndex.coerceIn(0, bands.lastIndex)
    val activeBand = bands[safeIndex]

    fun updateBand(transform: (MbcBandConfig) -> MbcBandConfig) {
        onUpdateProfile { current ->
            val currentBands = current.mbcBands.ifEmpty { DspProfile.defaultMbcBands() }
            current.copy(
                mbcBands = currentBands.mapIndexed { idx, band ->
                    if (idx == safeIndex) transform(band) else band
                },
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        ScreenTitle(
            title = "DYNAMICS RACK",
            subtitle = "Stereo L/R balance, brickwall limiter & 4-band compressor / gate",
        )

        // Per-Device Stereo L/R Balance (attenuate-only, zero clipping)
        SectionContainer(title = "STEREO BALANCE (PER DEVICE)") {
            val balanceBadge = when {
                profile.channelBalanceDb <= -0.05f -> "LEFT"
                profile.channelBalanceDb >= 0.05f -> "RIGHT"
                else -> null
            }
            TactileFader(
                label = "L / R Balance",
                value = profile.channelBalanceDb,
                valueRange = DspEngineConstants.MIN_BALANCE_DB..DspEngineConstants.MAX_BALANCE_DB,
                valueFormatter = ChannelBalanceMath::formatBalance,
                onValueChange = { next ->
                    onUpdateProfile { it.copy(channelBalanceDb = next) }
                },
                detentValue = 0f,
                badgeText = balanceBadge,
            )
            Text(
                text = "Attenuates the opposite channel (zero clipping) · saved per output device. Double-tap to center.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
            )
        }

        // Brickwall Limiter Section
        SectionContainer(title = "BRICKWALL LIMITER (ALWAYS ARMED)") {
            TactileFader(
                label = "Ceiling Threshold",
                value = profile.limiter.thresholdDb,
                valueRange = DspEngineConstants.MIN_LIMITER_THRESHOLD_DB..DspEngineConstants.MAX_LIMITER_THRESHOLD_DB,
                valueFormatter = { String.format(Locale.US, "%.1f dBFS", it) },
                onValueChange = { next ->
                    onUpdateProfile { it.copy(limiter = it.limiter.copy(enabled = true, thresholdDb = next)) }
                },
                detentValue = DspEngineConstants.DEFAULT_LIMITER_THRESHOLD_DB,
                dangerThreshold = -0.3f,
                badgeText = "SAFETY",
            )
            TactileFader(
                label = "Release",
                value = profile.limiter.releaseTimeMs,
                valueRange = 10f..250f,
                valueFormatter = { String.format(Locale.US, "%.0f ms", it) },
                onValueChange = { next ->
                    onUpdateProfile { it.copy(limiter = it.limiter.copy(releaseTimeMs = next)) }
                },
                detentValue = 60f,
            )
            TactileFader(
                label = "Ratio",
                value = profile.limiter.ratio,
                valueRange = 4f..20f,
                valueFormatter = { String.format(Locale.US, "%.1f : 1", it) },
                onValueChange = { next ->
                    onUpdateProfile { it.copy(limiter = it.limiter.copy(ratio = next)) }
                },
                detentValue = 10f,
            )
        }

        // 4-Band MBC & Noise Gate
        SectionContainer(
            title = "4-BAND COMPRESSOR & GATE",
            trailing = {
                Switch(
                    checked = profile.mbcEnabled,
                    onCheckedChange = { enabled -> onUpdateProfile { it.copy(mbcEnabled = enabled) } },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.canvas,
                        checkedTrackColor = palette.accent,
                        uncheckedThumbColor = palette.inkSecondary,
                        uncheckedTrackColor = palette.surface,
                        uncheckedBorderColor = palette.hairline,
                    ),
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                bands.forEachIndexed { index, band ->
                    val selected = index == safeIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) palette.accentSoft else palette.canvas)
                            .border(1.dp, if (selected) palette.accent else palette.hairline, RoundedCornerShape(4.dp))
                            .clickable { selectedBandIndex = index }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = band.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) palette.accent else palette.inkPrimary,
                            )
                            Text(
                                text = "< ${BiquadCurveFitter.formatFrequency(band.cutoffFrequencyHz)}",
                                style = MonoMicroLabelStyle,
                                color = palette.inkMuted,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = palette.hairline)

            TactileFader(
                label = "Threshold",
                value = activeBand.thresholdDb,
                valueRange = -48f..0f,
                valueFormatter = { BiquadCurveFitter.formatDb(it, showPlus = false) },
                onValueChange = { next -> updateBand { it.copy(thresholdDb = next) } },
                detentValue = -18f,
                enabled = profile.mbcEnabled,
            )
            TactileFader(
                label = "Ratio",
                value = activeBand.ratio,
                valueRange = 1f..10f,
                valueFormatter = { String.format(Locale.US, "%.1f : 1", it) },
                onValueChange = { next -> updateBand { it.copy(ratio = next) } },
                detentValue = 2f,
                enabled = profile.mbcEnabled,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TactileFader(
                    label = "Attack",
                    value = activeBand.attackTimeMs,
                    valueRange = 1f..100f,
                    valueFormatter = { String.format(Locale.US, "%.0f ms", it) },
                    onValueChange = { next -> updateBand { it.copy(attackTimeMs = next) } },
                    detentValue = 10f,
                    enabled = profile.mbcEnabled,
                    modifier = Modifier.weight(1f),
                )
                TactileFader(
                    label = "Release",
                    value = activeBand.releaseTimeMs,
                    valueRange = 20f..400f,
                    valueFormatter = { String.format(Locale.US, "%.0f ms", it) },
                    onValueChange = { next -> updateBand { it.copy(releaseTimeMs = next) } },
                    detentValue = 100f,
                    enabled = profile.mbcEnabled,
                    modifier = Modifier.weight(1f),
                )
            }
            TactileFader(
                label = "Noise Gate Floor",
                value = activeBand.noiseGateThresholdDb,
                valueRange = -96f..-30f,
                valueFormatter = { BiquadCurveFitter.formatDb(it, showPlus = false) },
                onValueChange = { next -> updateBand { it.copy(noiseGateThresholdDb = next) } },
                detentValue = -90f,
                enabled = profile.mbcEnabled,
            )
            TactileFader(
                label = "Band Post-Gain",
                value = activeBand.postGainDb,
                valueRange = -12f..12f,
                valueFormatter = { BiquadCurveFitter.formatDb(it, showPlus = true) },
                onValueChange = { next -> updateBand { it.copy(postGainDb = next) } },
                detentValue = 0f,
                enabled = profile.mbcEnabled,
            )
        }
    }
}

@Composable
internal fun ScreenTitle(title: String, subtitle: String) {
    val palette = DecibelleTheme.palette
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
    }
}

@Composable
internal fun SectionContainer(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val palette = DecibelleTheme.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(palette.surface)
            .border(1.dp, palette.hairline, RoundedCornerShape(6.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MonoMicroLabelStyle,
                color = palette.inkSecondary,
            )
            trailing?.invoke()
        }
        content()
    }
}
