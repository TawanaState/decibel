package dev.decibelle.app

import dev.decibelle.app.data.ProfileJsonCodec
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.Iso226Config
import dev.decibelle.core.dsp.model.LimiterConfig
import dev.decibelle.core.dsp.model.TiltConfig
import dev.decibelle.core.dsp.presets.BuiltInPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileSerializationTest {

    @Test
    fun deviceProfilesRoundTripPreservesAllFields() {
        val speakerProfile = DspProfile(
            id = "device:speaker",
            name = "Phone speaker",
            preGainDb = 6.5f,
            channelBalanceDb = -2.5f,
            eqNodes = listOf(
                EqNode("n1", 80f, -2.5f, 0.71f, FilterType.HIGH_PASS, true),
                EqNode("n2", 2400f, 3.0f, 1.4f, FilterType.PEAKING, true),
            ),
            mbcEnabled = true,
            limiter = LimiterConfig(enabled = true, thresholdDb = -0.8f, releaseTimeMs = 80f),
            tilt = TiltConfig(enabled = true, tiltDbPerOct = 1.5f, bassBoostDb = 2.0f),
            iso226 = Iso226Config(enabled = false, intensity = 0.4f),
            updatedAtEpochMs = 123456789L,
        )
        val map = mapOf(
            "speaker" to speakerProfile,
            "bt:buds" to BuiltInPresets.all.first(),
        )

        val encoded = ProfileJsonCodec.encodeDeviceProfiles(map)
        val decoded = ProfileJsonCodec.decodeDeviceProfiles(encoded)

        assertEquals(2, decoded.size)
        assertEquals(speakerProfile, decoded["speaker"])
        assertEquals(BuiltInPresets.all.first(), decoded["bt:buds"])
    }

    @Test
    fun customPresetsRoundTripAndMalformedFallback() {
        val presets = listOf(
            BuiltInPresets.all[1].copy(id = "custom:1", name = "Late Night"),
            BuiltInPresets.all[2].copy(id = "custom:2", name = "Desk Monitors"),
        )
        val encoded = ProfileJsonCodec.encodePresets(presets)
        val decoded = ProfileJsonCodec.decodePresets(encoded)
        assertEquals(presets, decoded)

        assertTrue(ProfileJsonCodec.decodeDeviceProfiles(null).isEmpty())
        assertTrue(ProfileJsonCodec.decodeDeviceProfiles("{broken json").isEmpty())
        assertTrue(ProfileJsonCodec.decodePresets("not-a-list").isEmpty())
    }

    @Test
    fun defaultProfileForDeviceUsesStudioFlatBaseline() {
        val profile = ProfileJsonCodec.defaultProfileForDevice("wired_1", "IEMs")
        assertEquals("device:wired_1", profile.id)
        assertEquals("IEMs", profile.name)
        assertEquals(0f, profile.preGainDb, 0.001f)
        assertTrue(profile.limiter.enabled)
    }

    @Test
    fun partiallyCorruptDeviceProfileMapRetainsValidEntries() {
        val validJson = ProfileJsonCodec.json.encodeToString(
            DspProfile.serializer(),
            BuiltInPresets.all.first().copy(id = "device:good", name = "Good Buds"),
        )
        val raw = """{"good":$validJson,"bad":{"preGainDb":"not-a-number"}}"""
        val decoded = ProfileJsonCodec.decodeDeviceProfiles(raw)
        assertEquals(1, decoded.size)
        assertEquals("Good Buds", decoded["good"]?.name)
    }
}
