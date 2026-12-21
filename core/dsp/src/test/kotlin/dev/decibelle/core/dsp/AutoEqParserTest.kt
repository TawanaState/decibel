package dev.decibelle.core.dsp

import dev.decibelle.core.dsp.autoeq.AutoEqParser
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.TiltConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.test.assertFailsWith

class AutoEqParserTest {

    private val parametric = """
        # AutoEq export
        Preamp: -6.2 dB
        Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70
        Filter 2: ON PK Fc 180 Hz Gain -3.1 dB Q 0.71
        Filter 3: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
        Filter 4: OFF PK Fc 3000 Hz Gain 1.0 dB Q 2.00
        Filter 5: ON PK Fc 5000 Hz Gain -2.0 dB Q 3.00
    """.trimIndent()

    @Test
    fun parsesParametricEqWithPreampAndAllCoreTypes() {
        val result = AutoEqParser.parse(parametric, "HD 600")
        assertEquals("HD 600", result.name)
        assertEquals(AutoEqParser.FORMAT_PARAMETRIC, result.format)
        assertEquals(-6.2f, result.preampDb, 1e-4f)
        assertTrue("unexpected warnings ${result.warnings}", result.warnings.isEmpty())
        assertEquals(5, result.nodes.size)

        val (ls, pk, hs, off, pk2) = result.nodes
        assertEquals(FilterType.LOW_SHELF, ls.type)
        assertEquals(105f, ls.frequencyHz, 0f)
        assertEquals(5.5f, ls.gainDb, 0f)
        assertEquals(0.70f, ls.q, 1e-6f)
        assertEquals(FilterType.PEAKING, pk.type)
        assertEquals(-3.1f, pk.gainDb, 0f)
        assertEquals(FilterType.HIGH_SHELF, hs.type)
        assertEquals(10000f, hs.frequencyHz, 0f)
        assertFalse(off.enabled)
        assertTrue(ls.enabled && pk.enabled && hs.enabled && pk2.enabled)
        assertEquals(3f, pk2.q, 0f)
        assertEquals(result.nodes.map { it.id }.toSet().size, 5)

        assertEquals(32, result.band32GainsDb.size)
        assertTrue("sub band ${result.band32GainsDb[0]}", result.band32GainsDb[0] > 4f)
        val expected = BiquadCurveFitter.fitTo32Bands(result.nodes, TiltConfig(enabled = false))
        for (i in 0 until 32) assertEquals(expected[i], result.band32GainsDb[i], 0f)

        val profile = result.toProfile("imported-1")
        assertEquals(-6.2f, profile.preGainDb, 1e-4f)
        assertEquals(result.nodes, profile.eqNodes)
        assertFalse(profile.tilt.enabled)
    }

    @Test
    fun parsesShortShelfAndPassAliases() {
        val text = """
            Filter 1: ON LS Fc 80 Hz Gain 3 dB
            Filter 2: ON HS Fc 8000 Hz Gain -2 dB Q 0.9
            Filter 3: ON HP Fc 25 Hz Q 0.7
            Filter 4: ON LP Fc 18 kHz
        """.trimIndent()
        val r = AutoEqParser.parse(text)
        assertEquals(listOf(FilterType.LOW_SHELF, FilterType.HIGH_SHELF, FilterType.HIGH_PASS, FilterType.LOW_PASS), r.nodes.map { it.type })
        assertEquals(0.71f, r.nodes[0].q, 1e-6f)
        assertEquals(0.9f, r.nodes[1].q, 1e-6f)
        assertEquals(0f, r.nodes[2].gainDb, 0f)
        assertEquals(18000f, r.nodes[3].frequencyHz, 0f)
        assertEquals(0f, r.preampDb, 0f)
        assertEquals("Imported AutoEq", r.name)
    }

    @Test
    fun malformedLinesProduceWarningsNotCrashes() {
        val text = """
            Preamp: -3 dB
            Filter 1: ON PK Fc 1000 Hz Gain 2.0 dB Q 1.0
            Filter 2: ON PK Fc abc Hz Gain 1 dB Q 1
            this is garbage
            Filter 3: ON XYZ Fc 100 Hz Gain 1 dB Q 1
            Filter 4: ON PK Fc 2000 Hz Q 1
            Filter 5: ON PK Fc 50000 Hz Gain 40 dB Q 1
            Filter 6: ON PK Fc 4000 Hz Gain 1 dB
        """.trimIndent()
        val r = AutoEqParser.parse(text)
        assertEquals(3, r.nodes.size)
        assertEquals(20000f, r.nodes[1].frequencyHz, 0f)
        assertEquals(24f, r.nodes[1].gainDb, 0f)
        assertEquals(1.0f, r.nodes[2].q, 0f)
        assertTrue("warnings ${r.warnings}", r.warnings.size >= 6)
        assertTrue(r.warnings.any { it.startsWith("Line 3") })
        assertTrue(r.warnings.any { it.startsWith("Line 4") })
        assertTrue(r.warnings.any { it.startsWith("Line 5") && "XYZ" in it })
        assertTrue(r.warnings.any { it.startsWith("Line 6") })
        assertTrue(r.warnings.any { it.startsWith("Line 7") && "Fc" in it })
        assertTrue(r.warnings.any { it.startsWith("Line 8") })
        r.band32GainsDb.forEach { assertTrue(it.isFinite() && it in -24f..24f) }
    }

    @Test
    fun emptyOrGarbageInputThrowsCleanly() {
        for (bad in listOf("", "   \n\t  ", "hello world\nfoo bar", "Preamp: -3 dB", Char(0xFEFF).toString(), "GraphicEQ: foo; bar baz qux")) {
            val e = assertFailsWith<IllegalArgumentException> { AutoEqParser.parse(bad) }
            assertTrue(!e.message.isNullOrBlank())
        }
    }

    @Test
    fun graphicEqInterpolatesOntoLogBands() {
        val r = AutoEqParser.parse("GraphicEQ: 20 -2.0; 1000 0.0; 20000 4.0", "Graphic")
        assertEquals(AutoEqParser.FORMAT_GRAPHIC, r.format)
        val bands = r.band32GainsDb
        val centers = BiquadCurveFitter.bandCentersHz
        assertEquals(32, bands.size)
        assertEquals(-2f, bands[0], 1e-4f)
        assertEquals(4f, bands[31], 1e-4f)
        val expected10 = -2f + 2f * (ln(centers[10] / 20f) / ln(50f))
        assertEquals(expected10, bands[10], 1e-3f)
        val expected25 = 4f * (ln(centers[25] / 1000f) / ln(20f))
        assertEquals(expected25, bands[25], 1e-3f)
        for (i in 1 until 32) assertTrue(bands[i] >= bands[i - 1])
        // No explicit preamp: headroom equal to the largest boost.
        assertEquals(-4f, r.preampDb, 1e-4f)
    }

    @Test
    fun graphicEqFitsEditableParametricNodes() {
        val r = AutoEqParser.parse("GraphicEQ: 20 -2.0; 1000 0.0; 20000 4.0")
        assertTrue(r.nodes.isNotEmpty() && r.nodes.size <= 10)
        r.nodes.forEach {
            assertTrue(it.gainDb.isFinite() && it.gainDb in -24f..24f)
            assertTrue(it.frequencyHz in 20f..20000f)
            assertTrue(it.id.startsWith("graphic-"))
        }
        val centers = BiquadCurveFitter.bandCentersHz
        var sse = 0.0
        for (i in 0 until 32) {
            val fit = r.nodes.sumOf { BiquadCurveFitter.evaluateFilterDb(it, centers[i]).toDouble() }
            val d = fit - r.band32GainsDb[i]
            sse += d * d
        }
        val rms = sqrt(sse / 32)
        assertTrue("parametric approximation rms=$rms", rms < 2.0)
    }

    @Test
    fun graphicEqWithPeakFindsPeakingNode() {
        val r = AutoEqParser.parse("GraphicEQ: 20 0; 2000 0; 3000 6; 4500 0; 20000 0")
        val strongest = r.nodes.maxBy { kotlin.math.abs(it.gainDb) }
        assertTrue("strongest node ${strongest}", strongest.frequencyHz in 2000f..4500f && strongest.gainDb > 3f)
    }

    @Test
    fun graphicEqHandlesMalformedPointsAndExplicitPreamp() {
        val r = AutoEqParser.parse("Preamp: -3 dB\nGraphicEQ: 20 -2.0; abc; 1000 x; 2000 1.0; ;")
        assertEquals(-3f, r.preampDb, 0f)
        assertEquals(2, r.warnings.count { "malformed" in it })
        assertEquals(-2f, r.band32GainsDb[0], 1e-4f)
        assertEquals(1f, r.band32GainsDb[31], 1e-4f)

        val flat = AutoEqParser.parse("GraphicEQ: 20 0; 20000 0")
        assertEquals(1, flat.nodes.size)
        assertEquals(0f, flat.nodes[0].gainDb, 0f)
        flat.band32GainsDb.forEach { assertEquals(0f, it, 0f) }
        assertEquals(0f, flat.preampDb, 0f)

        val single = AutoEqParser.parse("GraphicEQ: 1000 -3")
        single.band32GainsDb.forEach { assertEquals(-3f, it, 0f) }
        assertTrue(single.warnings.any { "one GraphicEQ point" in it })
    }
}
