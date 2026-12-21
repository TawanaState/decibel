package dev.decibelle.core.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DspSmokeTest {
    @Test
    fun constantsSatisfyGuardrails() {
        assertEquals(32, DspEngineConstants.MAX_EQ_BANDS)
        assertTrue(DspEngineConstants.MIN_PRE_GAIN_DB == -30.0f)
        assertTrue(DspEngineConstants.MAX_PRE_GAIN_DB == 14.0f)
    }
}
