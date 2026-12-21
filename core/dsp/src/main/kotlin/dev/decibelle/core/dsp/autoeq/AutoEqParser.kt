package dev.decibelle.core.dsp.autoeq

import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_BANDS
import dev.decibelle.core.dsp.DspEngineConstants.MAX_EQ_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MAX_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MAX_PRE_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_EQ_GAIN_DB
import dev.decibelle.core.dsp.DspEngineConstants.MIN_FREQ_HZ
import dev.decibelle.core.dsp.DspEngineConstants.MIN_PRE_GAIN_DB
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.EqNode
import dev.decibelle.core.dsp.model.FilterType
import dev.decibelle.core.dsp.model.TiltConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

data class AutoEqImportResult(
    val name: String,
    val preampDb: Float,
    val nodes: List<EqNode>,
    val band32GainsDb: FloatArray,
    val format: String,
    val warnings: List<String> = emptyList(),
) {
    /** Builds a ready-to-save profile; tilt is disabled so the imported curve is applied verbatim. */
    fun toProfile(id: String, updatedAtEpochMs: Long = 0L): DspProfile = DspProfile(
        id = id,
        name = name,
        preGainDb = preampDb,
        eqNodes = nodes,
        tilt = TiltConfig(enabled = false),
        updatedAtEpochMs = updatedAtEpochMs,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AutoEqImportResult) return false
        return name == other.name &&
            preampDb == other.preampDb &&
            nodes == other.nodes &&
            band32GainsDb.contentEquals(other.band32GainsDb) &&
            format == other.format &&
            warnings == other.warnings
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + preampDb.hashCode()
        result = 31 * result + nodes.hashCode()
        result = 31 * result + band32GainsDb.contentHashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + warnings.hashCode()
        return result
    }
}

/**
 * Parses AutoEq / EqualizerAPO exports:
 * - `ParametricEQ.txt`: `Preamp: -6.2 dB` + `Filter N: ON PK Fc 105 Hz Gain -3.1 dB Q 0.71`
 * - `GraphicEQ.txt`: `GraphicEQ: 20 -2.1; 25 -1.8; ...`
 *
 * Malformed lines become warnings; only input with zero usable filters/points throws
 * [IllegalArgumentException].
 */
object AutoEqParser {
    const val FORMAT_PARAMETRIC = "ParametricEQ"
    const val FORMAT_GRAPHIC = "GraphicEQ"

    private const val MAX_GRAPHIC_NODES = 10
    private const val FIT_TARGET_RMS_DB = 0.35
    private const val FIT_WARN_RMS_DB = 1.5
    private const val DEFAULT_SHELF_Q = 0.71f
    private const val DEFAULT_PASS_Q = 0.71f
    private const val DEFAULT_PEAK_Q = 1.0f
    private const val MIN_Q = 0.1f
    private const val MAX_Q = 20f

    private val number = """[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?"""
    private val preampRegex = Regex("""^\s*Preamp\s*:\s*($number)\s*(?:dB)?\s*$""", RegexOption.IGNORE_CASE)
    private val filterRegex = Regex("""^\s*Filter\s*\d*\s*:\s*(ON|OFF)\s+([A-Za-z]+)\b(.*)$""", RegexOption.IGNORE_CASE)
    private val fcRegex = Regex("""\bFc\s+($number)\s*(kHz|Hz)?""", RegexOption.IGNORE_CASE)
    private val gainRegex = Regex("""\bGain\s+($number)\s*(?:dB)?""", RegexOption.IGNORE_CASE)
    private val qRegex = Regex("""\bQ\s+($number)""", RegexOption.IGNORE_CASE)
    private val graphicPrefix = Regex("""^\s*GraphicEQ\s*:""", RegexOption.IGNORE_CASE)
    private val whitespace = Regex("""\s+""")
    private val BYTE_ORDER_MARK: String = Char(0xFEFF).toString()

    fun parse(text: String, profileName: String = "Imported AutoEq"): AutoEqImportResult {
        val name = profileName.trim().ifEmpty { "Imported AutoEq" }
        val clean = text.removePrefix(BYTE_ORDER_MARK)
        require(clean.isNotBlank()) { "AutoEq input is empty." }
        val lines = clean.lines()
        return if (lines.any { graphicPrefix.containsMatchIn(it) }) {
            parseGraphic(lines, name)
        } else {
            parseParametric(lines, name)
        }
    }

    // ------------------------------------------------------------------ ParametricEQ

    private fun parseParametric(lines: List<String>, name: String): AutoEqImportResult {
        val warnings = mutableListOf<String>()
        val nodes = mutableListOf<EqNode>()
        var preamp: Float? = null

        lines.forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed

            preampRegex.matchEntire(line)?.let { m ->
                val value = m.groupValues[1].toFloatOrNull()
                if (value == null || !value.isFinite()) {
                    warnings += "Line $lineNo: invalid preamp value ignored."
                } else {
                    if (preamp != null) warnings += "Line $lineNo: multiple Preamp lines; values summed."
                    preamp = (preamp ?: 0f) + value
                }
                return@forEachIndexed
            }

            val m = filterRegex.matchEntire(line)
            if (m == null) {
                warnings += "Line $lineNo: unrecognized line ignored (\"${line.take(48)}\")."
                return@forEachIndexed
            }
            val enabled = m.groupValues[1].equals("ON", ignoreCase = true)
            val typeToken = m.groupValues[2].uppercase(Locale.US)
            val params = m.groupValues[3]
            val type = mapFilterType(typeToken)
            if (type == null) {
                if (typeToken != "NONE") warnings += "Line $lineNo: unsupported filter type '$typeToken' ignored."
                return@forEachIndexed
            }

            val fcMatch = fcRegex.find(params)
            var fc = fcMatch?.groupValues?.get(1)?.toFloatOrNull()
            if (fc != null && fcMatch!!.groupValues[2].equals("kHz", ignoreCase = true)) fc *= 1000f
            if (fc == null || !fc.isFinite() || fc <= 0f) {
                warnings += "Line $lineNo: missing or invalid Fc; filter ignored."
                return@forEachIndexed
            }
            if (fc < MIN_FREQ_HZ || fc > MAX_FREQ_HZ) {
                warnings += "Line $lineNo: Fc ${fc}Hz clamped to ${MIN_FREQ_HZ.toInt()}–${MAX_FREQ_HZ.toInt()} Hz."
                fc = fc.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
            }

            val needsGain = type != FilterType.LOW_PASS && type != FilterType.HIGH_PASS
            var gain = gainRegex.find(params)?.groupValues?.get(1)?.toFloatOrNull()
            if (gain == null || !gain.isFinite()) {
                if (needsGain) {
                    warnings += "Line $lineNo: missing or invalid Gain; filter ignored."
                    return@forEachIndexed
                }
                gain = 0f
            }
            if (gain < MIN_EQ_GAIN_DB || gain > MAX_EQ_GAIN_DB) {
                warnings += "Line $lineNo: Gain $gain dB clamped to ±${MAX_EQ_GAIN_DB.toInt()} dB."
                gain = gain.coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB)
            }

            var q = qRegex.find(params)?.groupValues?.get(1)?.toFloatOrNull()
            if (q == null || !q.isFinite() || q <= 0f) {
                q = when (type) {
                    FilterType.PEAKING -> {
                        warnings += "Line $lineNo: missing Q; defaulted to $DEFAULT_PEAK_Q."
                        DEFAULT_PEAK_Q
                    }
                    FilterType.LOW_SHELF, FilterType.HIGH_SHELF -> DEFAULT_SHELF_Q
                    FilterType.LOW_PASS, FilterType.HIGH_PASS -> DEFAULT_PASS_Q
                }
            }
            q = q.coerceIn(MIN_Q, MAX_Q)

            if (nodes.size >= MAX_EQ_BANDS) {
                warnings += "Line $lineNo: more than $MAX_EQ_BANDS filters; extra filter ignored."
                return@forEachIndexed
            }
            nodes += EqNode(
                id = "autoeq-${nodes.size + 1}",
                frequencyHz = fc,
                gainDb = gain,
                q = q,
                type = type,
                enabled = enabled,
            )
        }

        require(nodes.isNotEmpty()) { "No valid ParametricEQ filters found in AutoEq input." }

        val rawPreamp = preamp ?: 0f
        val preampDb = rawPreamp.coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        if (preampDb != rawPreamp) warnings += "Preamp $rawPreamp dB clamped to $preampDb dB."

        return AutoEqImportResult(
            name = name,
            preampDb = preampDb,
            nodes = nodes.toList(),
            band32GainsDb = BiquadCurveFitter.fitTo32Bands(nodes, TiltConfig(enabled = false)),
            format = FORMAT_PARAMETRIC,
            warnings = warnings.toList(),
        )
    }

    private fun mapFilterType(token: String): FilterType? = when (token) {
        "PK", "PEQ", "MODAL" -> FilterType.PEAKING
        "LSC", "LS", "LSQ", "LSCQ" -> FilterType.LOW_SHELF
        "HSC", "HS", "HSQ", "HSCQ" -> FilterType.HIGH_SHELF
        "LP", "LPQ" -> FilterType.LOW_PASS
        "HP", "HPQ" -> FilterType.HIGH_PASS
        else -> null
    }

    // ------------------------------------------------------------------ GraphicEQ

    private fun parseGraphic(lines: List<String>, name: String): AutoEqImportResult {
        val warnings = mutableListOf<String>()
        val points = mutableListOf<Pair<Float, Float>>()
        var preamp: Float? = null

        lines.forEachIndexed { index, rawLine ->
            val lineNo = index + 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
            preampRegex.matchEntire(line)?.let { m ->
                val v = m.groupValues[1].toFloatOrNull()
                if (v != null && v.isFinite()) preamp = (preamp ?: 0f) + v else warnings += "Line $lineNo: invalid preamp ignored."
                return@forEachIndexed
            }
            if (!graphicPrefix.containsMatchIn(line)) {
                warnings += "Line $lineNo: unrecognized line ignored (\"${line.take(48)}\")."
                return@forEachIndexed
            }
            val body = line.substringAfter(':')
            body.split(';').forEachIndexed { pairIndex, token ->
                val t = token.trim()
                if (t.isEmpty()) return@forEachIndexed
                val parts = t.split(whitespace)
                val f = parts.getOrNull(0)?.toFloatOrNull()
                val g = parts.getOrNull(1)?.toFloatOrNull()
                if (parts.size != 2 || f == null || g == null || !f.isFinite() || !g.isFinite() || f <= 0f) {
                    warnings += "Line $lineNo: malformed GraphicEQ point #${pairIndex + 1} (\"${t.take(24)}\") ignored."
                } else {
                    points += f to g.coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB)
                }
            }
        }

        require(points.isNotEmpty()) { "No valid GraphicEQ points found in AutoEq input." }
        points.sortBy { it.first }
        if (points.size == 1) warnings += "Only one GraphicEQ point; curve is flat at ${points[0].second} dB."

        val centers = BiquadCurveFitter.bandCentersHz
        val target = FloatArray(MAX_EQ_BANDS) { i -> interpolateLog(points, centers[i]).coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB) }

        val nodes = fitParametricNodes(target)
        val rms = rmsError(target, nodes)
        if (rms > FIT_WARN_RMS_DB) {
            warnings += String.format(Locale.US, "Editable parametric approximation deviates by %.1f dB RMS.", rms)
        }

        // Without an explicit preamp, reserve headroom equal to the largest boost.
        val maxBoost = (target.maxOrNull() ?: 0f).coerceAtLeast(0f)
        val rawPreamp = preamp ?: (0f - maxBoost)
        val preampDb = rawPreamp.coerceIn(MIN_PRE_GAIN_DB, MAX_PRE_GAIN_DB)
        if (preampDb != rawPreamp) warnings += "Preamp $rawPreamp dB clamped to $preampDb dB."

        return AutoEqImportResult(
            name = name,
            preampDb = preampDb,
            nodes = nodes,
            band32GainsDb = target,
            format = FORMAT_GRAPHIC,
            warnings = warnings.toList(),
        )
    }

    private fun interpolateLog(points: List<Pair<Float, Float>>, freqHz: Float): Float {
        if (freqHz <= points.first().first) return points.first().second
        if (freqHz >= points.last().first) return points.last().second
        val lnF = ln(freqHz)
        for (i in 0 until points.lastIndex) {
            val (f0, g0) = points[i]
            val (f1, g1) = points[i + 1]
            if (freqHz in f0..f1) {
                if (f1 <= f0) return g1
                val t = (lnF - ln(f0)) / (ln(f1) - ln(f0))
                return g0 + (g1 - g0) * t
            }
        }
        return points.last().second
    }

    /**
     * Greedy + refinement fit: each step tries a peaking node at the largest residual (Q from
     * its half-height width) and low/high shelves at a few corners, picks the candidate that
     * minimizes squared error, then re-optimizes all gains by coordinate descent.
     */
    private fun fitParametricNodes(target: FloatArray): List<EqNode> {
        val centers = BiquadCurveFitter.bandCentersHz
        val nodes = mutableListOf<EqNode>()
        val current = FloatArray(MAX_EQ_BANDS)
        var bestErr = sse(target, current)

        while (nodes.size < MAX_GRAPHIC_NODES && sqrt(bestErr / MAX_EQ_BANDS) > FIT_TARGET_RMS_DB) {
            val residual = FloatArray(MAX_EQ_BANDS) { target[it] - current[it] }
            var argMax = 0
            for (i in residual.indices) if (abs(residual[i]) > abs(residual[argMax])) argMax = i

            val candidates = mutableListOf<EqNode>()
            candidates += EqNode("tmp", centers[argMax], 1f, estimateQ(residual, argMax), FilterType.PEAKING)
            for (corner in LOW_SHELF_CORNERS) candidates += EqNode("tmp", corner, 1f, DEFAULT_SHELF_Q, FilterType.LOW_SHELF)
            for (corner in HIGH_SHELF_CORNERS) candidates += EqNode("tmp", corner, 1f, DEFAULT_SHELF_Q, FilterType.HIGH_SHELF)

            var chosen: EqNode? = null
            var chosenResponse: FloatArray? = null
            var chosenErr = bestErr
            for (candidate in candidates) {
                val gain = leastSquaresGain(candidate, residual)
                if (abs(gain) < 0.1f) continue
                val node = candidate.copy(gainDb = gain)
                val response = responseOf(node)
                var err = 0.0
                for (i in 0 until MAX_EQ_BANDS) {
                    val d = (residual[i] - response[i]).toDouble()
                    err += d * d
                }
                if (err < chosenErr - 1e-3) {
                    chosenErr = err
                    chosen = node
                    chosenResponse = response
                }
            }
            if (chosen == null || chosenResponse == null) break
            nodes += chosen
            for (i in 0 until MAX_EQ_BANDS) current[i] += chosenResponse[i]
            bestErr = chosenErr
        }

        // Coordinate-descent gain refinement.
        repeat(REFINE_PASSES) {
            for (n in nodes.indices) {
                val others = FloatArray(MAX_EQ_BANDS) { i ->
                    var sum = 0f
                    for (m in nodes.indices) if (m != n) sum += BiquadCurveFitter.evaluateFilterDb(nodes[m], centers[i])
                    sum
                }
                val residual = FloatArray(MAX_EQ_BANDS) { target[it] - others[it] }
                nodes[n] = nodes[n].copy(gainDb = leastSquaresGain(nodes[n].copy(gainDb = 1f), residual))
            }
        }

        val sorted = nodes
            .filter { abs(it.gainDb) >= 0.05f }
            .sortedBy { it.frequencyHz }
            .mapIndexed { i, node -> node.copy(id = "graphic-${i + 1}", gainDb = roundTenth(node.gainDb), q = roundHundredth(node.q)) }
        if (sorted.isNotEmpty()) return sorted
        // Flat (or near flat) curve: keep one neutral editable node.
        return listOf(EqNode(id = "graphic-1", frequencyHz = 1000f, gainDb = 0f, q = DEFAULT_PEAK_Q, type = FilterType.PEAKING))
    }

    /** Linearized LS gain: response(g) ≈ g · response(6 dB)/6. */
    private fun leastSquaresGain(unitNode: EqNode, residual: FloatArray): Float {
        val probe = unitNode.copy(gainDb = 6f)
        val centers = BiquadCurveFitter.bandCentersHz
        var num = 0.0
        var den = 0.0
        for (i in 0 until MAX_EQ_BANDS) {
            val h = BiquadCurveFitter.evaluateFilterDb(probe, centers[i]) / 6.0
            num += h * residual[i]
            den += h * h
        }
        if (den < 1e-9) return 0f
        val g = (num / den).toFloat()
        return if (g.isFinite()) g.coerceIn(MIN_EQ_GAIN_DB, MAX_EQ_GAIN_DB) else 0f
    }

    private fun estimateQ(residual: FloatArray, peak: Int): Float {
        val half = residual[peak] / 2f
        val sign = if (residual[peak] >= 0f) 1f else -1f
        var lo = peak
        while (lo > 0 && residual[lo - 1] * sign > half * sign) lo--
        var hi = peak
        while (hi < MAX_EQ_BANDS - 1 && residual[hi + 1] * sign > half * sign) hi++
        val bandOct = log2(BiquadCurveFitter.bandCentersHz[1] / BiquadCurveFitter.bandCentersHz[0].toDouble())
        val bwOct = ((hi - lo + 1) * bandOct).coerceAtLeast(bandOct)
        val r = 2.0.pow(bwOct)
        val q = sqrt(r) / (r - 1.0)
        return q.toFloat().coerceIn(0.4f, 6f)
    }

    private fun responseOf(node: EqNode): FloatArray {
        val centers = BiquadCurveFitter.bandCentersHz
        return FloatArray(MAX_EQ_BANDS) { BiquadCurveFitter.evaluateFilterDb(node, centers[it]) }
    }

    private fun sse(target: FloatArray, current: FloatArray): Double {
        var e = 0.0
        for (i in target.indices) {
            val d = (target[i] - current[i]).toDouble()
            e += d * d
        }
        return e
    }

    private fun rmsError(target: FloatArray, nodes: List<EqNode>): Double {
        val centers = BiquadCurveFitter.bandCentersHz
        val fit = FloatArray(MAX_EQ_BANDS) { i -> nodes.sumOf { BiquadCurveFitter.evaluateFilterDb(it, centers[i]).toDouble() }.toFloat() }
        return sqrt(sse(target, fit) / MAX_EQ_BANDS)
    }

    private fun roundTenth(v: Float): Float = Math.round(v * 10f) / 10f
    private fun roundHundredth(v: Float): Float = Math.round(v * 100f) / 100f

    private val LOW_SHELF_CORNERS = floatArrayOf(60f, 105f, 200f, 400f)
    private val HIGH_SHELF_CORNERS = floatArrayOf(2500f, 5000f, 8000f, 12000f)
    private const val REFINE_PASSES = 6
}
