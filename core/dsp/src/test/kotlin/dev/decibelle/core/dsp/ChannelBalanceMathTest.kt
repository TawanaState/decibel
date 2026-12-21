package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.math.ChannelBalanceMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelBalanceMathTest {

    @Test
    fun centerLeavesBothChannelsEqual() {
        val gains = ChannelBalanceMath.computeStereoInputGains(baseGainDb = 4.0f, balanceDb = 0.0f)
        assertEquals(4.0f, gains.leftDb, 0.0001f)
        assertEquals(4.0f, gains.rightDb, 0.0001f)
    }

    @Test
    fun negativeBalanceFavorsLeftByAttenuatingRightOnly() {
        val gains = ChannelBalanceMath.computeStereoInputGains(baseGainDb = 3.0f, balanceDb = -4.5f)
        assertEquals(3.0f, gains.leftDb, 0.0001f)
        assertEquals(-1.5f, gains.rightDb, 0.0001f)
    }

    @Test
    fun positiveBalanceFavorsRightByAttenuatingLeftOnly() {
        val gains = ChannelBalanceMath.computeStereoInputGains(baseGainDb = 0.0f, balanceDb = 6.0f)
        assertEquals(-6.0f, gains.leftDb, 0.0001f)
        assertEquals(0.0f, gains.rightDb, 0.0001f)
    }

    @Test
    fun clampsRangeFloorAndNonFiniteInputsSafely() {
        val extremeRight = ChannelBalanceMath.computeStereoInputGains(baseGainDb = -25.0f, balanceDb = 99.0f)
        assertEquals(-30.0f, extremeRight.leftDb, 0.0001f)
        assertEquals(-25.0f, extremeRight.rightDb, 0.0001f)

        val nanInput = ChannelBalanceMath.computeStereoInputGains(baseGainDb = Float.NaN, balanceDb = Float.POSITIVE_INFINITY)
        assertTrue(nanInput.leftDb.isFinite() && nanInput.rightDb.isFinite())
        assertEquals(0.0f, nanInput.leftDb, 0.0001f)
        assertEquals(0.0f, nanInput.rightDb, 0.0001f)
    }

    @Test
    fun formattersReturnExpectedLabels() {
        assertEquals("CENTER", ChannelBalanceMath.formatBalance(0.0f))
        assertEquals("CENTER", ChannelBalanceMath.formatBalance(0.02f))
        assertEquals("L +3.0 dB", ChannelBalanceMath.formatBalance(-3.0f))
        assertEquals("R +2.5 dB", ChannelBalanceMath.formatBalance(2.5f))
        assertEquals("CENTER", ChannelBalanceMath.formatBalance(Float.NaN))

        assertEquals("BAL C", ChannelBalanceMath.formatBalanceCompact(0.0f))
        assertEquals("BAL L+3.0", ChannelBalanceMath.formatBalanceCompact(-3.0f))
        assertEquals("BAL R+2.5", ChannelBalanceMath.formatBalanceCompact(2.5f))
    }
}
