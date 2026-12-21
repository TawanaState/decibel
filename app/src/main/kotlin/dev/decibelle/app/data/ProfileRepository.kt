package dev.decibelle.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.decibelle.app.ui.theme.ThemeMode
import dev.decibelle.core.dsp.model.AnalyzerPerformanceMode
import dev.decibelle.core.dsp.model.AnalyzerSlope
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.presets.BuiltInPresets
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

private val Context.decibelleDataStore: DataStore<Preferences> by preferencesDataStore(name = "decibelle_prefs")

@Serializable
data class PersistedPreferences(
    val isMasterEnabled: Boolean = false,
    val loudnessMatchedAb: Boolean = true,
    val globalMixFallback: Boolean = true,
    val themeMode: String = ThemeMode.SYSTEM.name,
    val analyzerSlope: String = AnalyzerSlope.SLOPED_3.name,
    val analyzerPerformanceMode: String? = null,
    val showEstimatedBase: Boolean = true,
    val showPeakHold: Boolean = true,
    val harmonyEnabled: Boolean = false,
    val nashvilleRelativeMajor: Boolean = true,
    val calibrationToneHz: Float = 1000f,
    val deviceProfiles: Map<String, DspProfile> = emptyMap(),
    val customPresets: List<DspProfile> = emptyList(),
)

/**
 * Serialization helper isolated from Android DataStore so pure-JVM tests verify round-trips.
 */
object ProfileJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun encodeDeviceProfiles(profiles: Map<String, DspProfile>): String =
        json.encodeToString(profiles)

    fun decodeDeviceProfiles(raw: String?): Map<String, DspProfile> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, DspProfile>>(raw) }
            .getOrElse {
                // Recover every valid entry individually so one corrupt profile never wipes all others.
                val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    ?: return emptyMap()
                buildMap {
                    for ((key, element) in root) {
                        runCatching { json.decodeFromJsonElement<DspProfile>(element) }
                            .getOrNull()
                            ?.let { put(key, it) }
                    }
                }
            }
    }

    fun encodePresets(presets: List<DspProfile>): String =
        json.encodeToString(presets)

    fun decodePresets(raw: String?): List<DspProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<DspProfile>>(raw) }
            .getOrElse {
                val root = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
                    ?: return emptyList()
                buildList {
                    for (element in root) {
                        runCatching { json.decodeFromJsonElement<DspProfile>(element) }
                            .getOrNull()
                            ?.let { add(it) }
                    }
                }
            }
    }

    fun defaultProfileForDevice(deviceId: String, displayName: String): DspProfile =
        BuiltInPresets.all.first().copy(
            id = "device:$deviceId",
            name = displayName,
            updatedAtEpochMs = 0L,
        )
}

interface ProfileStore {
    val preferencesFlow: Flow<PersistedPreferences>
    suspend fun saveMasterEnabled(enabled: Boolean)
    suspend fun saveLoudnessMatchedAb(enabled: Boolean)
    suspend fun saveGlobalMixFallback(enabled: Boolean)
    suspend fun saveThemeMode(mode: ThemeMode)
    suspend fun saveAnalyzerSlope(slope: AnalyzerSlope)
    suspend fun saveAnalyzerPerformanceMode(mode: AnalyzerPerformanceMode)
    suspend fun saveShowEstimatedBase(show: Boolean)
    suspend fun saveShowPeakHold(show: Boolean)
    suspend fun saveHarmonyEnabled(enabled: Boolean)
    suspend fun saveNashvilleRelativeMajor(relativeMajor: Boolean)
    suspend fun saveCalibrationToneHz(hz: Float)
    suspend fun saveDeviceProfiles(profiles: Map<String, DspProfile>)
    suspend fun saveCustomPresets(presets: List<DspProfile>)
}

class ProfileRepository(private val context: Context) : ProfileStore {
    private object Keys {
        val MASTER_ENABLED = booleanPreferencesKey("master_enabled")
        val LOUDNESS_MATCHED_AB = booleanPreferencesKey("loudness_matched_ab")
        val GLOBAL_MIX_FALLBACK = booleanPreferencesKey("global_mix_fallback")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ANALYZER_SLOPE = stringPreferencesKey("analyzer_slope")
        val ANALYZER_PERF_MODE = stringPreferencesKey("analyzer_perf_mode")
        val SHOW_EST_BASE = booleanPreferencesKey("show_est_base")
        val SHOW_PEAK_HOLD = booleanPreferencesKey("show_peak_hold")
        val HARMONY_ENABLED = booleanPreferencesKey("harmony_enabled")
        val NASHVILLE_RELATIVE_MAJOR = booleanPreferencesKey("nashville_relative_major")
        val CALIBRATION_TONE_HZ = floatPreferencesKey("calibration_tone_hz")
        val DEVICE_PROFILES_JSON = stringPreferencesKey("device_profiles_json")
        val CUSTOM_PRESETS_JSON = stringPreferencesKey("custom_presets_json")
    }

    override val preferencesFlow: Flow<PersistedPreferences> =
        context.decibelleDataStore.data.map { prefs ->
            PersistedPreferences(
                isMasterEnabled = prefs[Keys.MASTER_ENABLED] ?: false,
                loudnessMatchedAb = prefs[Keys.LOUDNESS_MATCHED_AB] ?: true,
                globalMixFallback = prefs[Keys.GLOBAL_MIX_FALLBACK] ?: true,
                themeMode = prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name,
                analyzerSlope = prefs[Keys.ANALYZER_SLOPE] ?: AnalyzerSlope.SLOPED_3.name,
                analyzerPerformanceMode = prefs[Keys.ANALYZER_PERF_MODE],
                showEstimatedBase = prefs[Keys.SHOW_EST_BASE] ?: true,
                showPeakHold = prefs[Keys.SHOW_PEAK_HOLD] ?: true,
                harmonyEnabled = prefs[Keys.HARMONY_ENABLED] ?: false,
                nashvilleRelativeMajor = prefs[Keys.NASHVILLE_RELATIVE_MAJOR] ?: true,
                calibrationToneHz = prefs[Keys.CALIBRATION_TONE_HZ] ?: 1000f,
                deviceProfiles = ProfileJsonCodec.decodeDeviceProfiles(prefs[Keys.DEVICE_PROFILES_JSON]),
                customPresets = ProfileJsonCodec.decodePresets(prefs[Keys.CUSTOM_PRESETS_JSON]),
            )
        }

    override suspend fun saveMasterEnabled(enabled: Boolean) {
        context.decibelleDataStore.edit { it[Keys.MASTER_ENABLED] = enabled }
    }

    override suspend fun saveLoudnessMatchedAb(enabled: Boolean) {
        context.decibelleDataStore.edit { it[Keys.LOUDNESS_MATCHED_AB] = enabled }
    }

    override suspend fun saveGlobalMixFallback(enabled: Boolean) {
        context.decibelleDataStore.edit { it[Keys.GLOBAL_MIX_FALLBACK] = enabled }
    }

    override suspend fun saveThemeMode(mode: ThemeMode) {
        context.decibelleDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun saveAnalyzerSlope(slope: AnalyzerSlope) {
        context.decibelleDataStore.edit { it[Keys.ANALYZER_SLOPE] = slope.name }
    }

    override suspend fun saveAnalyzerPerformanceMode(mode: AnalyzerPerformanceMode) {
        context.decibelleDataStore.edit { it[Keys.ANALYZER_PERF_MODE] = mode.name }
    }

    override suspend fun saveShowEstimatedBase(show: Boolean) {
        context.decibelleDataStore.edit { it[Keys.SHOW_EST_BASE] = show }
    }

    override suspend fun saveShowPeakHold(show: Boolean) {
        context.decibelleDataStore.edit { it[Keys.SHOW_PEAK_HOLD] = show }
    }

    override suspend fun saveHarmonyEnabled(enabled: Boolean) {
        context.decibelleDataStore.edit { it[Keys.HARMONY_ENABLED] = enabled }
    }

    override suspend fun saveNashvilleRelativeMajor(relativeMajor: Boolean) {
        context.decibelleDataStore.edit { it[Keys.NASHVILLE_RELATIVE_MAJOR] = relativeMajor }
    }

    override suspend fun saveCalibrationToneHz(hz: Float) {
        context.decibelleDataStore.edit { it[Keys.CALIBRATION_TONE_HZ] = hz }
    }

    override suspend fun saveDeviceProfiles(profiles: Map<String, DspProfile>) {
        val encoded = ProfileJsonCodec.encodeDeviceProfiles(profiles)
        context.decibelleDataStore.edit { it[Keys.DEVICE_PROFILES_JSON] = encoded }
    }

    override suspend fun saveCustomPresets(presets: List<DspProfile>) {
        val encoded = ProfileJsonCodec.encodePresets(presets)
        context.decibelleDataStore.edit { it[Keys.CUSTOM_PRESETS_JSON] = encoded }
    }
}
