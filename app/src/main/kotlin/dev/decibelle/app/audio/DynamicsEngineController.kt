package dev.decibelle.app.audio

import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import dev.decibelle.core.dsp.DspEngineConstants
import dev.decibelle.core.dsp.math.BiquadCurveFitter
import dev.decibelle.core.dsp.math.ChannelBalanceMath
import dev.decibelle.core.dsp.math.Iso226Loudness
import dev.decibelle.core.dsp.math.LoudnessMatchCalculator
import dev.decibelle.core.dsp.model.DspProfile
import dev.decibelle.core.dsp.model.LimiterConfig
import dev.decibelle.core.dsp.model.MbcBandConfig
import kotlin.math.abs

/**
 * Owns one [DynamicsProcessing] instance per audio session (plus the optional Global Mix
 * session `0`) and renders a [DspProfile] onto it:
 *
 * `inputGain (pre-gain) → 32-band Pre-EQ → 4-band MBC → 32-band Post-EQ (ISO 226) → brickwall Limiter`
 *
 * Every instance is created with [DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION] and all
 * four stages *in use* so they can be toggled at runtime without re-creating the effect. The
 * limiter is always in use and always enabled while an effect is active.
 *
 * Not thread-safe: call exclusively from the main thread. Effect callbacks are re-posted to the
 * main thread before reaching [Listener].
 */
@MainThread
class DynamicsEngineController(private val listener: Listener) {

    interface Listener {
        /** Another app (often an OEM effect) took control of the effect on [sessionId]. */
        fun onControlLost(sessionId: Int)

        /** Control was handed back to Decibelle on [sessionId]; parameters were re-applied. */
        fun onControlRegained(sessionId: Int)

        /** The effect was disabled by someone else while Decibelle wanted it enabled. */
        fun onEffectDisabledExternally(sessionId: Int)

        /** Creating the effect for [sessionId] failed (unsupported, session gone, ...). */
        fun onAttachFailed(sessionId: Int, error: Throwable)

        /** The set of attached sessions changed. */
        fun onAttachedSessionsChanged(attachedSessionIds: Set<Int>, globalMixActive: Boolean)
    }

    /** Externally visible rendering inputs. */
    data class EngineState(
        val masterEnabled: Boolean,
        val abBypass: Boolean,
        val loudnessMatchedAb: Boolean,
        val profile: DspProfile,
    )

    private enum class Mode {
        /** Master off: no effect instances are held at all. */
        OFF,

        /** Full mastering chain. */
        PROCESSING,

        /** A/B bypass, loudness-matched: flat EQ/MBC, makeup input gain, limiter active. */
        MATCHED_BYPASS,

        /** A/B bypass, un-matched: effect instances kept but disabled (true dry signal). */
        DRY_BYPASS,
    }

    private class EffectEntry(val sessionId: Int, val effect: DynamicsProcessing) {
        var appliedGainVersion: Int = -1
        var appliedPreEqVersion: Int = -1
        var appliedMbcVersion: Int = -1
        var appliedPostEqVersion: Int = -1
        var appliedLimiterVersion: Int = -1
        var appliedEnabled: Boolean? = null
        var hasControl: Boolean = true
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Live effects, keyed by audio session id (`0` = Global Mix). */
    private val effects: MutableMap<Int, DynamicsProcessing> = LinkedHashMap()
    private val entries: MutableMap<Int, EffectEntry> = LinkedHashMap()

    private var requestedSessions: Set<Int> = emptySet()
    private var globalMixFallback: Boolean = false
    private var state: EngineState? = null
    private var preGainOverrideDb: Float? = null
    private var released = false

    // Rendered parameters (per-stage versions so Pre-Gain drags skip ~140 redundant binder IPCs).
    private var gainVersion = 0
    private var preEqVersion = 0
    private var mbcVersion = 0
    private var postEqVersion = 0
    private var limiterVersion = 0
    private var mode = Mode.OFF
    private val preEqGains = FloatArray(MAX_EQ_BANDS)
    private val postEqGains = FloatArray(MAX_EQ_BANDS)
    private var preEqEnabled = false
    private var postEqEnabled = false
    private var mbcEnabled = false
    private var mbcBands: List<MbcBandConfig> = DspProfile.defaultMbcBands()
    private var limiter: LimiterConfig = LimiterConfig()
    private var inputGainDb = 0f
    private var leftInputGainDb = 0f
    private var rightInputGainDb = 0f

    // Caches for the expensive curve fit.
    private var fittedProfileKey: Pair<Any, Any>? = null
    private val fittedPreEq = FloatArray(MAX_EQ_BANDS)

    /** Session ids currently holding a live effect instance. */
    val attachedSessionIds: Set<Int> get() = effects.keys.toSet()

    /** True when the Global Mix (session 0) instance is live. */
    val isGlobalMixActive: Boolean get() = effects.containsKey(GLOBAL_MIX_SESSION)

    /** True when at least one live effect has lost control to another app. */
    val hasControlLoss: Boolean get() = entries.values.any { !it.hasControl }

    /** Number of live per-app (non-global) effect instances. */
    val activeSessionCount: Int get() = effects.keys.count { it != GLOBAL_MIX_SESSION }

    /**
     * Sets which sessions should be processed. Global Mix (session 0) is used only as a fallback,
     * i.e. when [globalMixFallback] is on and no per-app session is known, so audio is never
     * processed twice.
     */
    fun setTargetSessions(sessionIds: Set<Int>, globalMixFallback: Boolean) {
        val filtered = sessionIds.filterTo(LinkedHashSet()) { it > 0 }
        if (filtered == requestedSessions && globalMixFallback == this.globalMixFallback) return
        requestedSessions = filtered
        this.globalMixFallback = globalMixFallback
        reconcile()
    }

    /** Updates rendering inputs and re-applies them to every live effect if anything changed. */
    fun applyState(newState: EngineState) {
        if (newState == state) return
        state = newState
        renderParams()
        reconcile()
    }

    /**
     * Overrides the profile pre-gain (used for click-free [dev.decibelle.core.dsp.math.GainRampMath]
     * ramps). Only the input gain is touched, so this is cheap enough to call every 10–20 ms.
     * Pass `null` to return to the profile's own pre-gain (triggers a full re-render so ISO 226
     * compensation catches up with the final level).
     */
    fun applyPreGainOverride(preGainDb: Float?) {
        val sanitized = preGainDb?.takeIf { it.isFinite() }
            ?.coerceIn(DspEngineConstants.MIN_PRE_GAIN_DB, DspEngineConstants.MAX_PRE_GAIN_DB)
        if (sanitized == preGainOverrideDb) return
        preGainOverrideDb = sanitized
        if (state == null) return
        if (sanitized == null) {
            renderParams()
            reconcile()
            return
        }
        val sCurrent = state ?: return
        val newInput = computeInputGain(sCurrent)
        val stereo = if (mode == Mode.PROCESSING) {
            ChannelBalanceMath.computeStereoInputGains(newInput, sCurrent.profile.channelBalanceDb)
        } else {
            ChannelBalanceMath.computeStereoInputGains(newInput, 0f)
        }
        if (newInput == inputGainDb && stereo.leftDb == leftInputGainDb && stereo.rightDb == rightInputGainDb) return
        inputGainDb = newInput
        leftInputGainDb = stereo.leftDb
        rightInputGainDb = stereo.rightDb
        if (mode != Mode.PROCESSING && mode != Mode.MATCHED_BYPASS) return
        for (entry in entries.values) {
            try {
                entry.effect.setInputGainbyChannel(0, leftInputGainDb)
                entry.effect.setInputGainbyChannel(1, rightInputGainDb)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Input gain update failed on session ${entry.sessionId}", e)
            }
        }
    }

    /** Convenience for `applyPreGainOverride(null)`. */
    fun clearPreGainOverride() = applyPreGainOverride(null)

    /**
     * Releases and re-creates every effect so Decibelle regains control after an OEM effect or
     * another equalizer app grabbed it. Returns the number of sessions that hold control afterwards.
     */
    fun reclaimAll(): Int {
        if (released) return 0
        releaseAllEffects(notify = false)
        reconcile(forceNotify = true)
        return entries.values.count { it.hasControl }
    }

    /** Releases every effect instance. The controller may be reused afterwards. */
    fun releaseAll() {
        releaseAllEffects(notify = true)
    }

    /** Final teardown; the controller must not be used afterwards. */
    fun release() {
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        releaseAllEffects(notify = false)
        requestedSessions = emptySet()
        state = null
    }

    // ---------------------------------------------------------------------------------------
    // Reconciliation
    // ---------------------------------------------------------------------------------------

    private fun desiredSessions(): Set<Int> {
        if (released || mode == Mode.OFF) return emptySet()
        val out = LinkedHashSet<Int>()
        for (id in requestedSessions) {
            if (out.size >= MAX_SESSIONS) break
            out += id
        }
        if (out.isEmpty() && globalMixFallback) out += GLOBAL_MIX_SESSION
        return out
    }

    private fun reconcile(forceNotify: Boolean = false) {
        val desired = desiredSessions()
        var changed = forceNotify

        val stale = effects.keys.filter { it !in desired }
        for (id in stale) {
            releaseEffect(id)
            changed = true
        }

        for (id in desired) {
            if (!effects.containsKey(id)) {
                if (createEffect(id)) changed = true
            }
        }

        for (entry in entries.values) {
            if (isEntryDirty(entry)) applyTo(entry)
        }

        if (changed) {
            listener.onAttachedSessionsChanged(effects.keys.toSet(), isGlobalMixActive)
        }
    }

    private fun createEffect(sessionId: Int): Boolean {
        val effect = try {
            DynamicsProcessing(EFFECT_PRIORITY, sessionId, buildConfig())
        } catch (e: RuntimeException) {
            Log.w(TAG, "DynamicsProcessing attach failed on session $sessionId", e)
            listener.onAttachFailed(sessionId, e)
            return false
        }
        val entry = EffectEntry(sessionId, effect)
        try {
            effect.setControlStatusListener { _, controlGranted ->
                mainHandler.post { handleControlStatus(sessionId, effect, controlGranted) }
            }
            effect.setEnableStatusListener { _, enabled ->
                mainHandler.post { handleEnableStatus(sessionId, effect, enabled) }
            }
            entry.hasControl = effect.hasControl()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Listener setup failed on session $sessionId", e)
        }
        effects[sessionId] = effect
        entries[sessionId] = entry
        // The config already carries the current parameters; only the enable state is left.
        markEntrySynced(entry)
        setEnabledSafely(entry, shouldEnableEffect())
        if (!entry.hasControl) listener.onControlLost(sessionId)
        return true
    }

    private fun releaseEffect(sessionId: Int) {
        val effect = effects.remove(sessionId) ?: return
        entries.remove(sessionId)
        try {
            effect.setControlStatusListener(null)
            effect.setEnableStatusListener(null)
        } catch (e: RuntimeException) {
            // Ignore: effect may already be dead.
        }
        try {
            effect.setEnabled(false)
        } catch (e: RuntimeException) {
            // Ignore.
        }
        try {
            effect.release()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Release failed on session $sessionId", e)
        }
    }

    private fun releaseAllEffects(notify: Boolean) {
        val hadEffects = effects.isNotEmpty()
        for (id in effects.keys.toList()) releaseEffect(id)
        if (notify && hadEffects) listener.onAttachedSessionsChanged(emptySet(), false)
    }

    private fun handleControlStatus(sessionId: Int, effect: DynamicsProcessing, controlGranted: Boolean) {
        val entry = entries[sessionId] ?: return
        if (entry.effect !== effect) return
        entry.hasControl = controlGranted
        if (controlGranted) {
            entry.appliedGainVersion = -1
            entry.appliedPreEqVersion = -1
            entry.appliedMbcVersion = -1
            entry.appliedPostEqVersion = -1
            entry.appliedLimiterVersion = -1
            entry.appliedEnabled = null
            applyTo(entry)
            listener.onControlRegained(sessionId)
        } else {
            listener.onControlLost(sessionId)
        }
    }

    private fun handleEnableStatus(sessionId: Int, effect: DynamicsProcessing, enabled: Boolean) {
        val entry = entries[sessionId] ?: return
        if (entry.effect !== effect) return
        if (!enabled && shouldEnableEffect()) listener.onEffectDisabledExternally(sessionId)
    }

    // ---------------------------------------------------------------------------------------
    // Parameter rendering
    // ---------------------------------------------------------------------------------------

    private fun shouldEnableEffect(): Boolean = mode == Mode.PROCESSING || mode == Mode.MATCHED_BYPASS

    private fun effectivePreGain(profile: DspProfile): Float =
        sanitize(preGainOverrideDb ?: profile.preGainDb, 0f)
            .coerceIn(DspEngineConstants.MIN_PRE_GAIN_DB, DspEngineConstants.MAX_PRE_GAIN_DB)

    private fun computeInputGain(s: EngineState): Float {
        val preGain = effectivePreGain(s.profile)
        val gain = if (s.abBypass && s.loudnessMatchedAb) {
            LoudnessMatchCalculator.computeBypassMakeupGainDb(s.profile.copy(preGainDb = preGain))
        } else {
            preGain
        }
        return sanitize(gain, 0f).coerceIn(DspEngineConstants.MIN_PRE_GAIN_DB, DspEngineConstants.MAX_PRE_GAIN_DB)
    }

    private fun renderParams() {
        val s = state
        val prevMode = mode
        val prevLeftGain = leftInputGainDb
        val prevRightGain = rightInputGainDb
        val prevPreEqEnabled = preEqEnabled
        val prevPreEq = preEqGains.copyOf()
        val prevMbcEnabled = mbcEnabled
        val prevMbcBands = mbcBands
        val prevPostEqEnabled = postEqEnabled
        val prevPostEq = postEqGains.copyOf()
        val prevLimiter = limiter

        mode = when {
            s == null || !s.masterEnabled -> Mode.OFF
            s.abBypass && s.loudnessMatchedAb -> Mode.MATCHED_BYPASS
            s.abBypass -> Mode.DRY_BYPASS
            else -> Mode.PROCESSING
        }
        if (s == null) return

        limiter = s.profile.limiter
        mbcBands = normalizeMbcBands(s.profile.mbcBands)
        inputGainDb = computeInputGain(s)
        val stereo = if (mode == Mode.PROCESSING) {
            ChannelBalanceMath.computeStereoInputGains(inputGainDb, s.profile.channelBalanceDb)
        } else {
            ChannelBalanceMath.computeStereoInputGains(inputGainDb, 0f)
        }
        leftInputGainDb = stereo.leftDb
        rightInputGainDb = stereo.rightDb

        if (mode == Mode.PROCESSING) {
            val profile = s.profile
            val key: Pair<Any, Any> = profile.eqNodes to profile.tilt
            if (key != fittedProfileKey) {
                val fitted = BiquadCurveFitter.fitTo32Bands(profile.eqNodes, profile.tilt)
                for (i in 0 until MAX_EQ_BANDS) fittedPreEq[i] = clampEqGain(fitted.getOrElse(i) { 0f })
                fittedProfileKey = key
            }
            fittedPreEq.copyInto(preEqGains)
            preEqEnabled = preEqGains.any { abs(it) > FLAT_EPSILON_DB }
            mbcEnabled = profile.mbcEnabled

            val preGain = effectivePreGain(profile)
            if (Iso226Loudness.isActive(profile.iso226, preGain)) {
                val iso = Iso226Loudness.compute32BandPostEq(profile.iso226, preGain)
                for (i in 0 until MAX_EQ_BANDS) postEqGains[i] = clampEqGain(iso.getOrElse(i) { 0f })
                postEqEnabled = true
            } else {
                postEqGains.fill(0f)
                postEqEnabled = false
            }
        } else {
            // Flat chain: matched bypass keeps only makeup gain + limiter.
            preEqGains.fill(0f)
            postEqGains.fill(0f)
            preEqEnabled = false
            postEqEnabled = false
            mbcEnabled = false
        }

        val modeChanged = prevMode != mode
        if (modeChanged || leftInputGainDb != prevLeftGain || rightInputGainDb != prevRightGain) gainVersion++
        if (modeChanged || preEqEnabled != prevPreEqEnabled || !preEqGains.contentEquals(prevPreEq)) preEqVersion++
        if (modeChanged || mbcEnabled != prevMbcEnabled || mbcBands != prevMbcBands) mbcVersion++
        if (modeChanged || postEqEnabled != prevPostEqEnabled || !postEqGains.contentEquals(prevPostEq)) postEqVersion++
        if (modeChanged || limiter != prevLimiter) limiterVersion++
    }

    private fun isEntryDirty(entry: EffectEntry): Boolean =
        entry.appliedGainVersion != gainVersion ||
            entry.appliedPreEqVersion != preEqVersion ||
            entry.appliedMbcVersion != mbcVersion ||
            entry.appliedPostEqVersion != postEqVersion ||
            entry.appliedLimiterVersion != limiterVersion ||
            entry.appliedEnabled != shouldEnableEffect()

    private fun markEntrySynced(entry: EffectEntry) {
        entry.appliedGainVersion = gainVersion
        entry.appliedPreEqVersion = preEqVersion
        entry.appliedMbcVersion = mbcVersion
        entry.appliedPostEqVersion = postEqVersion
        entry.appliedLimiterVersion = limiterVersion
        entry.appliedEnabled = shouldEnableEffect()
    }

    private fun applyTo(entry: EffectEntry) {
        val effect = entry.effect
        try {
            if (shouldEnableEffect()) {
                if (entry.appliedGainVersion != gainVersion) {
                    effect.setInputGainbyChannel(0, leftInputGainDb)
                    effect.setInputGainbyChannel(1, rightInputGainDb)
                    entry.appliedGainVersion = gainVersion
                }
                if (entry.appliedPreEqVersion != preEqVersion) {
                    effect.setPreEqAllChannelsTo(buildEq(preEqEnabled, preEqGains))
                    entry.appliedPreEqVersion = preEqVersion
                }
                if (entry.appliedMbcVersion != mbcVersion) {
                    effect.setMbcAllChannelsTo(buildMbc())
                    entry.appliedMbcVersion = mbcVersion
                }
                if (entry.appliedPostEqVersion != postEqVersion) {
                    effect.setPostEqAllChannelsTo(buildEq(postEqEnabled, postEqGains))
                    entry.appliedPostEqVersion = postEqVersion
                }
                if (entry.appliedLimiterVersion != limiterVersion) {
                    effect.setLimiterAllChannelsTo(buildLimiter())
                    entry.appliedLimiterVersion = limiterVersion
                }
            } else {
                markEntrySynced(entry)
            }
        } catch (e: RuntimeException) {
            // Typically IllegalStateException when another app holds control; re-applied on regain.
            Log.w(TAG, "Parameter update failed on session ${entry.sessionId}", e)
        }
        val enabled = shouldEnableEffect()
        setEnabledSafely(entry, enabled)
        entry.appliedEnabled = enabled
    }

    private fun setEnabledSafely(entry: EffectEntry, enabled: Boolean) {
        try {
            if (entry.effect.enabled != enabled) entry.effect.setEnabled(enabled)
        } catch (e: RuntimeException) {
            Log.w(TAG, "setEnabled($enabled) failed on session ${entry.sessionId}", e)
        }
    }

    private fun buildConfig(): DynamicsProcessing.Config =
        DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            CHANNEL_COUNT,
            /* preEqInUse = */ true,
            /* preEqBandCount = */ MAX_EQ_BANDS,
            /* mbcInUse = */ true,
            /* mbcBandCount = */ MBC_BAND_COUNT,
            /* postEqInUse = */ true,
            /* postEqBandCount = */ MAX_EQ_BANDS,
            /* limiterInUse = */ true,
        )
            .setInputGainByChannelIndex(0, if (shouldEnableEffect()) leftInputGainDb else 0f)
            .setInputGainByChannelIndex(1, if (shouldEnableEffect()) rightInputGainDb else 0f)
            .setPreEqAllChannelsTo(buildEq(preEqEnabled, preEqGains))
            .setMbcAllChannelsTo(buildMbc())
            .setPostEqAllChannelsTo(buildEq(postEqEnabled, postEqGains))
            .setLimiterAllChannelsTo(buildLimiter())
            .build()

    private fun buildEq(enabled: Boolean, gains: FloatArray): DynamicsProcessing.Eq {
        val eq = DynamicsProcessing.Eq(true, enabled, MAX_EQ_BANDS)
        val cutoffs = BiquadCurveFitter.bandCutoffsHz
        for (i in 0 until MAX_EQ_BANDS) {
            val cutoff = cutoffs.getOrElse(i) { DspEngineConstants.MAX_FREQ_HZ }
            eq.setBand(i, DynamicsProcessing.EqBand(true, cutoff, gains[i]))
        }
        return eq
    }

    private fun buildMbc(): DynamicsProcessing.Mbc {
        val mbc = DynamicsProcessing.Mbc(true, mbcEnabled, MBC_BAND_COUNT)
        for (i in 0 until MBC_BAND_COUNT) {
            val b = mbcBands[i]
            mbc.setBand(
                i,
                DynamicsProcessing.MbcBand(
                    /* enabled = */ b.enabled,
                    /* cutoffFrequency = */ b.cutoffFrequencyHz,
                    /* attackTime = */ sanitize(b.attackTimeMs, 10f).coerceIn(0.1f, 500f),
                    /* releaseTime = */ sanitize(b.releaseTimeMs, 100f).coerceIn(1f, 5000f),
                    /* ratio = */ sanitize(b.ratio, 2f).coerceIn(1f, 50f),
                    /* threshold = */ sanitize(b.thresholdDb, -18f).coerceIn(-90f, 0f),
                    /* kneeWidth = */ sanitize(b.kneeWidthDb, 4f).coerceIn(0f, 24f),
                    /* noiseGateThreshold = */ sanitize(b.noiseGateThresholdDb, -90f).coerceIn(-120f, 0f),
                    /* expanderRatio = */ sanitize(b.expanderRatio, 1f).coerceIn(1f, 50f),
                    /* preGain = */ sanitize(b.preGainDb, 0f).coerceIn(-24f, 24f),
                    /* postGain = */ sanitize(b.postGainDb, 0f).coerceIn(-24f, 24f),
                ),
            )
        }
        return mbc
    }

    private fun buildLimiter(): DynamicsProcessing.Limiter {
        val l = limiter
        val limiterStage = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ true,
            /* linkGroup = */ 0,
            /* attackTime = */ sanitize(l.attackTimeMs, 1f).coerceIn(0.01f, 50f),
            /* releaseTime = */ sanitize(l.releaseTimeMs, 60f).coerceIn(1f, 2000f),
            /* ratio = */ sanitize(l.ratio, 10f).coerceIn(4f, 50f),
            /* threshold = */ sanitize(l.thresholdDb, DspEngineConstants.DEFAULT_LIMITER_THRESHOLD_DB)
                .coerceIn(DspEngineConstants.MIN_LIMITER_THRESHOLD_DB, DspEngineConstants.MAX_LIMITER_THRESHOLD_DB),
            /* postGain = */ sanitize(l.postGainDb, 0f).coerceIn(-24f, 0f),
        )
        // Guardrail: the brickwall limiter is never switched off while the engine is active.
        limiterStage.isEnabled = true
        return limiterStage
    }

    private fun normalizeMbcBands(source: List<MbcBandConfig>): List<MbcBandConfig> {
        val defaults = DspProfile.defaultMbcBands()
        val bands = ArrayList<MbcBandConfig>(MBC_BAND_COUNT)
        for (i in 0 until MBC_BAND_COUNT) {
            bands += source.getOrNull(i) ?: defaults[i.coerceAtMost(defaults.lastIndex)]
        }
        // Enforce strictly increasing cutoffs inside the audible range; last band ends at 20 kHz.
        var previous = DspEngineConstants.MIN_FREQ_HZ
        for (i in 0 until MBC_BAND_COUNT) {
            val isLast = i == MBC_BAND_COUNT - 1
            val raw = sanitize(bands[i].cutoffFrequencyHz, defaults[i].cutoffFrequencyHz)
            val cutoff = if (isLast) {
                DspEngineConstants.MAX_FREQ_HZ
            } else {
                val hi = DspEngineConstants.MAX_FREQ_HZ / 1.05f
                val lo = minOf(previous * 1.05f, hi)
                raw.coerceIn(lo, hi)
            }
            bands[i] = bands[i].copy(cutoffFrequencyHz = cutoff)
            previous = cutoff
        }
        return bands
    }

    private fun clampEqGain(db: Float): Float =
        sanitize(db, 0f).coerceIn(DspEngineConstants.MIN_EQ_GAIN_DB, DspEngineConstants.MAX_EQ_GAIN_DB)

    private fun sanitize(value: Float, fallback: Float): Float = if (value.isFinite()) value else fallback

    companion object {
        private const val TAG = "DynamicsEngine"

        /** Audio session id of the deprecated-but-functional Global Mix (output mix) attachment. */
        const val GLOBAL_MIX_SESSION: Int = 0

        /** Hard cap on Pre-/Post-EQ bands. */
        const val MAX_EQ_BANDS: Int = DspEngineConstants.MAX_EQ_BANDS

        const val MBC_BAND_COUNT: Int = 4
        private const val CHANNEL_COUNT = 2

        /** High priority so a fresh instance wins control back from competing effects. */
        private const val EFFECT_PRIORITY = Int.MAX_VALUE

        /** Upper bound of concurrently attached sessions (effect engines are a finite resource). */
        private const val MAX_SESSIONS = 24

        private const val FLAT_EPSILON_DB = 0.01f
    }
}
