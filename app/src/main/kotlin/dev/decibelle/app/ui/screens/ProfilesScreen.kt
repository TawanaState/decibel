package dev.decibelle.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.decibelle.app.data.DecibelleUiState
import dev.decibelle.app.ui.theme.DecibelleTheme
import dev.decibelle.app.ui.theme.MonoMicroLabelStyle
import dev.decibelle.app.ui.theme.MonoReadoutStyle
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.autoeq.AutoEqImportResult
import dev.decibelle.core.dsp.autoeq.AutoEqParser
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.presets.BuiltInPresets
import dev.decibelle.core.dsp.safety.OutputDeviceMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_AUTOEQ_BYTES = 256 * 1024

@Composable
fun ProfilesScreen(
    state: DecibelleUiState,
    onApplyProfile: (DspProfile) -> Unit,
    onSaveCustomPreset: (String) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = DecibelleTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showSaveDialog by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }

    var showAutoEqDialog by remember { mutableStateOf(false) }
    var autoEqText by remember { mutableStateOf("") }
    var autoEqName by remember { mutableStateOf("AutoEq Profile") }
    var autoEqResult by remember { mutableStateOf<AutoEqImportResult?>(null) }
    var autoEqError by remember { mutableStateOf<String?>(null) }

    // Debounce AutoEq parsing off the main thread so GraphicEQ fitting never janks keystrokes.
    LaunchedEffect(showAutoEqDialog, autoEqText, autoEqName) {
        if (!showAutoEqDialog || autoEqText.isBlank()) {
            if (autoEqText.isBlank()) {
                autoEqResult = null
                autoEqError = null
            }
            return@LaunchedEffect
        }
        delay(200L)
        val parsed = withContext(Dispatchers.Default) {
            runCatching { AutoEqParser.parse(autoEqText, autoEqName) }
        }
        autoEqResult = parsed.getOrNull()
        autoEqError = parsed.exceptionOrNull()?.message
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val suggestedName = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringBeforeLast('.')
                ?.ifBlank { "AutoEq Profile" }
                ?: "AutoEq Profile"
            scope.launch {
                val readResult = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val buffer = ByteArray(MAX_AUTOEQ_BYTES + 1)
                            var offset = 0
                            while (offset < buffer.size) {
                                val read = stream.read(buffer, offset, buffer.size - offset)
                                if (read <= 0) break
                                offset += read
                            }
                            if (offset > MAX_AUTOEQ_BYTES) {
                                throw IllegalArgumentException("File exceeds 256 KB AutoEq limit.")
                            }
                            buffer.decodeToString(0, offset)
                        } ?: throw IllegalArgumentException("Could not open selected file.")
                    }
                }
                autoEqName = suggestedName
                readResult.onSuccess { content ->
                    autoEqError = null
                    autoEqText = content
                }.onFailure { err ->
                    autoEqText = ""
                    autoEqResult = null
                    autoEqError = err.message ?: "Failed to read file."
                }
                showAutoEqDialog = true
            }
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
            title = "PROFILES & PRESETS",
            subtitle = "Automatic per-output memory, ear-safety guard & AutoEq importer",
        )

        // Active Output Card
        val isHeadphone = OutputDeviceMatcher.isHighSensitivityRoute(state.activeDevice.routeType)
        SectionContainer(title = "ACTIVE OUTPUT") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = state.activeDevice.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "${state.activeDevice.routeType.name.replace('_', ' ')} · ${state.activeProfile.eqNodes.size} nodes",
                        style = MonoMicroLabelStyle,
                        color = palette.inkSecondary,
                    )
                }
                Text(
                    text = BiquadCurveFitter.formatDb(state.activeProfile.preGainDb),
                    style = MonoReadoutStyle,
                    color = if (state.activeProfile.preGainDb > 0f) palette.peakAlert else palette.accent,
                )
            }
            if (isHeadphone) {
                Text(
                    text = "Ear-safety active: unconfigured routes reset boosts to 0 dB; saved boosts are capped at +${DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB.toInt()} dB.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.safe,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineActionButton(
                    label = "SAVE AS PRESET",
                    onClick = {
                        presetNameInput = "${state.activeDevice.displayName} Tune"
                        showSaveDialog = true
                    },
                    modifier = Modifier.weight(1f),
                )
                OutlineActionButton(
                    label = "IMPORT AUTOEQ",
                    onClick = { openDocumentLauncher.launch(arrayOf("text/*", "*/*")) },
                    modifier = Modifier.weight(1f),
                    accent = true,
                )
            }
            OutlineActionButton(
                label = "PASTE PARAMETRICEQ.TXT / GRAPHICEQ.TXT",
                onClick = {
                    autoEqError = null
                    showAutoEqDialog = true
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Built-in Studio Presets
        SectionContainer(title = "STUDIO PRESETS") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BuiltInPresets.all.forEach { preset ->
                    PresetRow(
                        title = preset.name,
                        meta = "${BiquadCurveFitter.formatDb(preset.preGainDb)} · ${if (preset.iso226.enabled) "ISO 226" else "${preset.eqNodes.size} nodes"}${if (preset.mbcEnabled) " · MBC" else ""}",
                        actionLabel = "APPLY",
                        onAction = { onApplyProfile(preset) },
                    )
                }
            }
        }

        // Custom Presets
        if (state.customPresets.isNotEmpty()) {
            SectionContainer(title = "CUSTOM PRESETS") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.customPresets.forEach { preset ->
                        PresetRow(
                            title = preset.name,
                            meta = "${BiquadCurveFitter.formatDb(preset.preGainDb)} · ${preset.eqNodes.size} nodes",
                            actionLabel = "APPLY",
                            onAction = { onApplyProfile(preset) },
                            secondaryLabel = "DEL",
                            onSecondary = { onDeleteCustomPreset(preset.id) },
                        )
                    }
                }
            }
        }

        // Saved Device Profiles
        SectionContainer(title = "REMEMBERED DEVICES") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.knownDevices.forEach { device ->
                    val saved = state.deviceProfiles[device.id]
                    val active = device.id == state.activeDevice.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (active) palette.accentSoft else palette.canvas)
                            .border(1.dp, if (active) palette.accent else palette.hairline, RoundedCornerShape(4.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(
                                text = device.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (active) palette.accent else palette.inkPrimary,
                            )
                            Text(
                                text = device.routeType.name.replace('_', ' '),
                                style = MonoMicroLabelStyle,
                                color = palette.inkMuted,
                            )
                        }
                        Text(
                            text = saved?.let { BiquadCurveFitter.formatDb(it.preGainDb) } ?: "0.0 dB",
                            style = MonoReadoutStyle,
                            color = palette.inkSecondary,
                        )
                    }
                }
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = palette.surfaceElevated,
            title = { Text("Save Preset", color = palette.inkPrimary) },
            text = {
                OutlinedTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it },
                    label = { Text("Preset name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveCustomPreset(presetNameInput)
                        showSaveDialog = false
                    },
                ) {
                    Text("Save", color = palette.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
        )
    }

    if (showAutoEqDialog) {
        AlertDialog(
            onDismissRequest = { showAutoEqDialog = false },
            containerColor = palette.surfaceElevated,
            title = { Text("AutoEq Importer", color = palette.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = autoEqName,
                        onValueChange = { autoEqName = it },
                        label = { Text("Profile name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = autoEqText,
                        onValueChange = { autoEqText = it },
                        label = { Text("ParametricEQ.txt or GraphicEQ.txt") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 200.dp),
                    )
                    autoEqResult?.let { result ->
                        Text(
                            text = "${result.format} · Preamp ${BiquadCurveFitter.formatDb(result.preampDb)} · ${result.nodes.size} nodes",
                            style = MonoMicroLabelStyle,
                            color = palette.safe,
                        )
                        if (result.warnings.isNotEmpty()) {
                            Text(
                                text = result.warnings.take(2).joinToString(" "),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.peakAlert,
                            )
                        }
                    }
                    autoEqError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.peakAlert,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = autoEqResult != null,
                    onClick = {
                        autoEqResult?.let { result ->
                            onApplyProfile(result.toProfile(id = "autoeq:${result.name}"))
                        }
                        showAutoEqDialog = false
                    },
                ) {
                    Text("Apply", color = if (autoEqResult != null) palette.accent else palette.inkMuted)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAutoEqDialog = false }) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun PresetRow(
    title: String,
    meta: String,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val palette = DecibelleTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(palette.canvas)
            .border(1.dp, palette.hairline, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = palette.inkPrimary)
            Text(text = meta, style = MonoMicroLabelStyle, color = palette.inkMuted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (secondaryLabel != null && onSecondary != null) {
                Text(
                    text = secondaryLabel,
                    style = MonoMicroLabelStyle,
                    color = palette.peakAlert,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .border(1.dp, palette.peakAlert.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                        .clickable(onClick = onSecondary)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
            Text(
                text = actionLabel,
                style = MonoMicroLabelStyle,
                color = palette.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, palette.accent.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
internal fun OutlineActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
) {
    val palette = DecibelleTheme.palette
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (accent) palette.accentSoft else palette.canvas)
            .border(1.dp, if (accent) palette.accent else palette.hairline, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MonoMicroLabelStyle,
            color = if (accent) palette.accent else palette.inkPrimary,
        )
    }
}
