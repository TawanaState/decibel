package dev.decibelle.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.decibelle.app.audio.ShizukuDumpHelper
import dev.decibelle.app.data.CalibrationMode
import dev.decibelle.app.data.DecibelleUiState
import dev.decibelle.app.ui.components.TactileFader
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.ThemeMode
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.AnalyzerPerformanceMode
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.DspProfile
import java.util.Locale

@Composable
fun LabScreen(
    state: DecibelleUiState,
    isBassEarRunning: Boolean,
    bassEarSupported: Boolean,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAnalyzerSlope: (AnalyzerSlope) -> Unit,
    onSetAnalyzerPerformanceMode: (AnalyzerPerformanceMode) -> Unit,
    onSetShowEstimatedBase: (Boolean) -> Unit,
    onSetShowPeakHold: (Boolean) -> Unit,
    onSetLoudnessMatchedAb: (Boolean) -> Unit,
    onSetGlobalMixFallback: (Boolean) -> Unit,
    onSetHarmonyEnabled: (Boolean) -> Unit,
    onSetNashvilleRelativeMajor: (Boolean) -> Unit,
    onToggleBassEar: () -> Unit,
    onSetCalibrationMode: (CalibrationMode) -> Unit,
    onSetCalibrationToneHz: (Float) -> Unit,
    onUpdateProfile: ((DspProfile) -> DspProfile) -> Unit,
    onReclaimEffects: () -> Unit,
    onRequestRtaPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val context = LocalContext.current
    val adbCommand = ShizukuDumpHelper.adbGrantCommand(context.packageName)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        ScreenTitle(
            title = "LAB & SETTINGS",
            subtitle = "Theme, analyzer tuning, ISO 226, calibration & session discovery",
        )

        // Theme
        SectionContainer(title = "APPEARANCE") {
            SegmentedSelector(
                options = ThemeMode.entries,
                selected = state.themeMode,
                labelOf = { it.label },
                onSelect = onSetThemeMode,
            )
        }

        // Analyzer Tuning
        SectionContainer(title = "SPECTRUM ANALYZER (RTA)") {
            SegmentedSelector(
                options = AnalyzerSlope.entries,
                selected = state.analyzerSlope,
                labelOf = { it.label },
                onSelect = onSetAnalyzerSlope,
            )
            SegmentedSelector(
                options = AnalyzerPerformanceMode.entries,
                selected = state.analyzerPerformanceMode,
                labelOf = { it.label.substringBefore(' ') },
                onSelect = onSetAnalyzerPerformanceMode,
            )
            Text(
                text = "Eco 20 Hz minimizes CPU/GPU load on mid-tier phones (e.g., Galaxy A05s). Visualizer pauses automatically whenever the screen leaves the foreground.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
            )
            ToggleRow(
                label = "Estimated Base (Pre-EQ) trace",
                subtitle = "Mathematically subtracts active EQ from live FFT",
                checked = state.showEstimatedBase,
                onCheckedChange = onSetShowEstimatedBase,
            )
            ToggleRow(
                label = "Peak-hold ticks",
                subtitle = "Shows decaying bin maximums above live trace",
                checked = state.showPeakHold,
                onCheckedChange = onSetShowPeakHold,
            )
            if (!state.rtaPermissionGranted) {
                OutlineActionButton(
                    label = "ENABLE LIVE RTA (RECORD_AUDIO)",
                    onClick = onRequestRtaPermission,
                    modifier = Modifier.fillMaxWidth(),
                    accent = true,
                )
            }
        }

        // Mastering Extras
        SectionContainer(title = "MASTERING EXTRAS") {
            ToggleRow(
                label = "Clean Bass Punch",
                subtitle = "Tighter 95 Hz shelf + 250 Hz mud carve + 850 Hz growl for high boosts (up to +24 dB). Turn off for raw 120 Hz shelf.",
                checked = state.activeProfile.tilt.cleanBassPunch,
                onCheckedChange = { enabled ->
                    onUpdateProfile { it.copy(tilt = it.tilt.copy(cleanBassPunch = enabled)) }
                },
            )
            ToggleRow(
                label = "Dynamic Loudness (ISO 226)",
                subtitle = "Subtle Post-EQ bass/air lift below 0 dB Pre-Gain",
                checked = state.activeProfile.iso226.enabled,
                onCheckedChange = { enabled ->
                    onUpdateProfile { it.copy(iso226 = it.iso226.copy(enabled = enabled)) }
                },
            )
            if (state.activeProfile.iso226.enabled) {
                TactileFader(
                    label = "ISO 226 Intensity",
                    value = state.activeProfile.iso226.intensity,
                    valueRange = 0f..1f,
                    valueFormatter = { String.format(Locale.US, "%d%%", (it * 100).toInt()) },
                    onValueChange = { next ->
                        onUpdateProfile { it.copy(iso226 = it.iso226.copy(intensity = next)) }
                    },
                    detentValue = 0.6f,
                )
            }
            ToggleRow(
                label = "Loudness-Matched A/B Bypass",
                subtitle = "Compensates volume delta during bypass checks",
                checked = state.loudnessMatchedAb,
                onCheckedChange = onSetLoudnessMatchedAb,
            )
        }

        // Nashville Number System Harmony Engine
        SectionContainer(title = "NASHVILLE HARMONY (KEY & CHORDS)") {
            ToggleRow(
                label = "Show Harmony Strip on Console",
                subtitle = "Live key, chord degree & progression trail",
                checked = state.harmonyEnabled,
                onCheckedChange = onSetHarmonyEnabled,
            )
            SegmentedSelector(
                options = listOf(true, false),
                selected = state.nashvilleRelativeMajor,
                labelOf = { if (it) "Relative Maj (6m)" else "Minor Tonic (1m)" },
                onSelect = onSetNashvilleRelativeMajor,
            )
            Text(
                text = "Tier 1 (passive) estimates key & chords from the Visualizer FFT (no extra prompt). Tier 2 (Bass Ear, API 29+) uses Android AudioPlaybackCapture for exact low-register bass root notes (B0–G3) and slash chords (e.g. 5/7).",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
            )
            OutlineActionButton(
                label = when {
                    !bassEarSupported -> "BASS EAR REQUIRES ANDROID 10+"
                    isBassEarRunning -> "STOP BASS EAR CAPTURE"
                    else -> "START BASS EAR CAPTURE"
                },
                onClick = {
                    if (bassEarSupported) {
                        onToggleBassEar()
                    } else {
                        Toast.makeText(context, "Bass Ear requires Android 10 (API 29)+", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                accent = bassEarSupported,
            )
        }

        // Calibration Generator
        SectionContainer(title = "CALIBRATION GENERATOR (−12 dBFS CEILING)") {
            SegmentedSelector(
                options = CalibrationMode.entries,
                selected = state.calibrationMode,
                labelOf = { mode ->
                    when (mode) {
                        CalibrationMode.OFF -> "Off"
                        CalibrationMode.PINK_NOISE -> "Pink"
                        CalibrationMode.LOG_SWEEP -> "Sweep"
                        CalibrationMode.REFERENCE_TONE -> "Sine"
                    }
                },
                onSelect = onSetCalibrationMode,
            )
            if (state.calibrationMode == CalibrationMode.REFERENCE_TONE) {
                val normalized = BiquadCurveFitter.normalizedXForFrequency(state.calibrationToneHz)
                TactileFader(
                    label = "Reference Tone",
                    value = normalized,
                    valueRange = 0f..1f,
                    valueFormatter = { BiquadCurveFitter.formatFrequency(BiquadCurveFitter.logFrequencyAt(it)) },
                    onValueChange = { next ->
                        onSetCalibrationToneHz(
                            BiquadCurveFitter.logFrequencyAt(next).coerceIn(
                                DspEngineConstants.MIN_FREQ_HZ,
                                DspEngineConstants.MAX_FREQ_HZ,
                            ),
                        )
                    },
                    detentValue = BiquadCurveFitter.normalizedXForFrequency(1000f),
                )
            }
        }

        // Engine & Session Discovery
        SectionContainer(title = "ENGINE & SESSION COVERAGE") {
            val diag = state.diagnostics
            Text(
                text = "Sessions: ${diag.activeSessions} · Global Mix: ${if (diag.globalMixActive) "ON" else "OFF"} · Status: ${diag.lastStatusMessage}",
                style = MonoMicroLabelStyle,
                color = if (diag.controlLost) palette.peakAlert else palette.inkSecondary,
            )
            if (diag.attachedPackages.isNotEmpty()) {
                Text(
                    text = diag.attachedPackages.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                )
            }
            ToggleRow(
                label = "Global Mix Fallback (Session 0)",
                subtitle = "Disable if your OEM HAL glitches on session 0",
                checked = state.globalMixFallback,
                onCheckedChange = onSetGlobalMixFallback,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineActionButton(
                    label = "RECLAIM ENGINE",
                    onClick = onReclaimEffects,
                    modifier = Modifier.weight(1f),
                    accent = diag.controlLost,
                )
                OutlineActionButton(
                    label = if (diag.notificationListenerConnected) "LISTENER OK" else "MEDIA LISTENER",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "Optional DUMP permission discovers players that omit session broadcasts (run once via ADB; Shizuku authorization is checked via public 13.x APIs only):",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Text(
                text = adbCommand,
                style = MonoMicroLabelStyle,
                color = palette.inkPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.canvas)
                    .border(1.dp, palette.hairline, RoundedCornerShape(4.dp))
                    .padding(8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineActionButton(
                    label = "COPY ADB CMD",
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("Decibelle ADB command", adbCommand))
                        Toast.makeText(context, "Copied ADB command", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                )
                OutlineActionButton(
                    label = when {
                        diag.dumpPermissionGranted -> "DUMP GRANTED"
                        diag.shizukuAuthorized -> "SHIZUKU AUTH OK"
                        diag.shizukuAvailable -> "AUTH SHIZUKU"
                        else -> "SHIZUKU OFF"
                    },
                    onClick = {
                        if (ShizukuDumpHelper.isShizukuAvailable() && !ShizukuDumpHelper.isShizukuAuthorized()) {
                            ShizukuDumpHelper.requestShizukuPermission()
                        } else if (!ShizukuDumpHelper.isShizukuAvailable()) {
                            Toast.makeText(context, "Copy and run the ADB command once to grant DUMP.", Toast.LENGTH_SHORT).show()
                        } else if (!ShizukuDumpHelper.isDumpPermissionGranted(context)) {
                            Toast.makeText(context, "Shizuku connected; run the ADB command once to grant DUMP.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                    accent = diag.shizukuAvailable && !diag.dumpPermissionGranted,
                )
            }
        }

        // About & Developer Credits
        SectionContainer(title = "ABOUT & CREDITS") {
            Text(
                text = "Tawananyasha Mukoriwo",
                style = MaterialTheme.typography.titleMedium,
                color = palette.inkPrimary,
            )
            Text(
                text = "Decibelle is a hobby project by a drummer and bassist who loves making the low end punch and the whole mix come alive — built clean, fast, and musician-friendly.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Text(
                text = "github.com/TawanaState",
                style = MonoMicroLabelStyle,
                color = palette.accent,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineActionButton(
                    label = "GITHUB · @TawanaState",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/TawanaState")))
                        }
                    },
                    modifier = Modifier.weight(1f),
                    accent = true,
                )
                OutlineActionButton(
                    label = "SOURCE REPO",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/TawanaState/decibel")))
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun <T> SegmentedSelector(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val palette = DecibelleTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(palette.canvas)
            .border(1.dp, palette.hairline, RoundedCornerShape(4.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (isSelected) palette.accentSoft else palette.canvas)
                    .clickable { onSelect(option) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labelOf(option),
                    style = MonoMicroLabelStyle,
                    color = if (isSelected) palette.accent else palette.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = DecibelleTheme.palette
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = label, style = MaterialTheme.typography.titleSmall, color = palette.inkPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.canvas,
                checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.inkSecondary,
                uncheckedTrackColor = palette.canvas,
                uncheckedBorderColor = palette.hairline,
            ),
        )
    }
}
