package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.model.OutputDeviceKey
import dev.decibelle.core.dsp.model.OutputRouteType
import dev.decibelle.core.dsp.safety.EarSafetyGuard
import dev.decibelle.core.dsp.safety.EarSafetyGuard.NO_SAVED_GAIN
import dev.decibelle.core.dsp.safety.OutputDeviceMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarSafetyGuardTest {

    @Test
    fun speakerPlus12ToWiredHeadphonesIsClamped() {
        val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 12f, OutputRouteType.WIRED_HEADPHONES, NO_SAVED_GAIN)
        assertEquals(12f, plan.originalPreGainDb, 0f)
        assertEquals(0f, plan.targetPreGainDb, 0f)
        assertTrue(plan.wasClamped)
        assertNotNull(plan.reason)
        assertTrue(plan.reason!!.contains("Speaker boost"))
        assertEquals(30, plan.rampDurationMs)
    }

    @Test
    fun savedHeadphoneBoostIsCappedAtEarSafetyLimit() {
        val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 12f, OutputRouteType.WIRED_HEADPHONES, 12f)
        assertEquals(DspEngineConstants.EAR_SAFETY_BOOST_LIMIT_DB, plan.targetPreGainDb, 0f)
        assertTrue(plan.wasClamped)
        assertNotNull(plan.reason)

        val modest = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 12f, OutputRouteType.USB_DAC, 2f)
        assertEquals(2f, modest.targetPreGainDb, 0f)
        assertFalse(modest.wasClamped)
        assertNull(modest.reason)
    }

    @Test
    fun speakerPlus10ToBluetoothEarbudsIsClamped() {
        for (route in listOf(OutputRouteType.BLUETOOTH_A2DP, OutputRouteType.BLUETOOTH_LE, OutputRouteType.USB_DAC)) {
            val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 10f, route, NO_SAVED_GAIN, rampDurationMs = 300)
            assertEquals(0f, plan.targetPreGainDb, 0f)
            assertTrue(plan.wasClamped)
            assertEquals(30, plan.rampDurationMs)
        }
    }

    @Test
    fun speakerToSpeakerPreservesGain() {
        val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 10f, OutputRouteType.SPEAKER, NO_SAVED_GAIN)
        assertEquals(10f, plan.targetPreGainDb, 0f)
        assertFalse(plan.wasClamped)
        assertNull(plan.reason)
        assertEquals(0, plan.rampDurationMs)

        val saved = EarSafetyGuard.evaluateTransition(OutputRouteType.WIRED_HEADPHONES, 0f, OutputRouteType.SPEAKER, 12f)
        assertEquals(12f, saved.targetPreGainDb, 0f)
        assertFalse(saved.wasClamped)
    }

    @Test
    fun negativeQuietFloorIsPreserved() {
        for (route in OutputRouteType.entries) {
            val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, -18f, route, NO_SAVED_GAIN)
            assertEquals(-18f, plan.targetPreGainDb, 0f)
            assertFalse(plan.wasClamped)
            assertEquals(0, plan.rampDurationMs)
        }
        val savedQuiet = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 10f, OutputRouteType.WIRED_HEADPHONES, -6f)
        assertEquals(-6f, savedQuiet.targetPreGainDb, 0f)
        assertFalse(savedQuiet.wasClamped)
    }

    @Test
    fun nanAndInfinityAreSanitized() {
        val plan = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, Float.NaN, OutputRouteType.WIRED_HEADPHONES, NO_SAVED_GAIN)
        assertEquals(0f, plan.originalPreGainDb, 0f)
        assertEquals(0f, plan.targetPreGainDb, 0f)
        assertTrue(plan.targetPreGainDb.isFinite())
        assertTrue(plan.reason!!.contains("sanitized"))

        val infTarget = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 5f, OutputRouteType.SPEAKER, Float.POSITIVE_INFINITY)
        assertEquals(5f, infTarget.targetPreGainDb, 0f)

        assertEquals(0f, EarSafetyGuard.sanitizePreGain(Float.NaN, OutputRouteType.SPEAKER), 0f)
        assertEquals(0f, EarSafetyGuard.sanitizePreGain(Float.POSITIVE_INFINITY, OutputRouteType.WIRED_HEADPHONES), 0f)
        assertEquals(3f, EarSafetyGuard.sanitizePreGain(10f, OutputRouteType.WIRED_HEADPHONES), 0f)
        assertEquals(10f, EarSafetyGuard.sanitizePreGain(10f, OutputRouteType.SPEAKER), 0f)
        assertEquals(-30f, EarSafetyGuard.sanitizePreGain(-50f, OutputRouteType.SPEAKER), 0f)
        assertEquals(14f, EarSafetyGuard.sanitizePreGain(20f, OutputRouteType.OTHER), 0f)
    }

    @Test
    fun highSensitivityTargetsNeverExceedLimit() {
        val gains = floatArrayOf(Float.NaN, -40f, -30f, -6f, 0f, 2.9f, 3f, 3.1f, 6f, 14f, 99f, Float.POSITIVE_INFINITY)
        for (from in OutputRouteType.entries) for (to in OutputRouteType.entries) for (g in gains) for (saved in gains) {
            val plan = EarSafetyGuard.evaluateTransition(from, g, to, saved)
            assertTrue(plan.targetPreGainDb.isFinite())
            assertTrue(plan.targetPreGainDb in -30f..14f)
            assertTrue(plan.rampDurationMs in 0..2000)
            if (OutputDeviceMatcher.isHighSensitivityRoute(to)) {
                assertTrue("$from $g -> $to saved=$saved => ${plan.targetPreGainDb}", plan.targetPreGainDb <= 3f)
                if (!saved.isFinite()) assertTrue(plan.targetPreGainDb <= 0f)
            }
        }
    }

    @Test
    fun raisingGainRampsSlowerThanLowering() {
        val up = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, -20f, OutputRouteType.SPEAKER, 0f)
        val down = EarSafetyGuard.evaluateTransition(OutputRouteType.SPEAKER, 0f, OutputRouteType.SPEAKER, -20f)
        assertEquals(1060, up.rampDurationMs)
        assertEquals(260, down.rampDurationMs)
        assertTrue(up.rampDurationMs > down.rampDurationMs)
    }

    @Test
    fun highSensitivityDownwardClampRampsWithin40ms() {
        val plan = EarSafetyGuard.evaluateTransition(
            fromRoute = OutputRouteType.SPEAKER,
            fromPreGainDb = 12f,
            toRoute = OutputRouteType.WIRED_HEADPHONES,
            savedTargetPreGainDb = EarSafetyGuard.NO_SAVED_GAIN,
        )
        assertTrue(plan.wasClamped)
        assertEquals(0f, plan.targetPreGainDb, 0.001f)
        assertTrue("Expected fast safety drop <= 40ms, got ${plan.rampDurationMs}ms", plan.rampDurationMs <= 40)
    }

    @Test
    fun routeClassificationAndKeyNormalization() {
        assertFalse(OutputDeviceMatcher.isHighSensitivityRoute(OutputRouteType.SPEAKER))
        assertFalse(OutputDeviceMatcher.isHighSensitivityRoute(OutputRouteType.OTHER))
        for (r in listOf(OutputRouteType.WIRED_HEADPHONES, OutputRouteType.USB_DAC, OutputRouteType.BLUETOOTH_A2DP, OutputRouteType.BLUETOOTH_LE)) {
            assertTrue(OutputDeviceMatcher.isHighSensitivityRoute(r))
        }
        val key = OutputDeviceMatcher.normalizeDeviceKey(
            OutputDeviceKey("  BT:AA-BB  ", "  Pixel   Buds  ", OutputRouteType.BLUETOOTH_A2DP, "  ABCDEF "),
        )
        assertEquals("bt:aa-bb", key.id)
        assertEquals("Pixel Buds", key.displayName)
        assertEquals("abcdef", key.addressHash)
        val blank = OutputDeviceMatcher.normalizeDeviceKey(OutputDeviceKey(" ", "", OutputRouteType.USB_DAC, "   "))
        assertEquals("usb_dac", blank.id)
        assertEquals("USB DAC", blank.displayName)
        assertNull(blank.addressHash)
        assertEquals(key, OutputDeviceMatcher.normalizeDeviceKey(key))
    }
}
