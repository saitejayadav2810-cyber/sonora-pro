package com.sonora.audio.data

import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure DSP + Phase 6/7 logic — no Android imports, fully unit-tested.
 *
 * Contains: RBJ peaking biquad coefficients and a stateful filter chain,
 * auto-preamp, soft clipping, ReplayGain gain computation with peak
 * limiting, AutoEq parametric-profile parsing, LRC synced-lyrics
 * parsing, ReplayGain tag parsers (FLAC Vorbis comments, ID3v2 TXXX,
 * Ogg Vorbis comments), short-folder detection and cache eligibility.
 */
object DspLogic {

    val BAND_FREQS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    const val BAND_Q = 1.41
    const val MIN_GAIN_DB = -12f
    const val MAX_GAIN_DB = 12f

    // ---------- biquad (RBJ Audio EQ Cookbook, peaking filter) ----------

    data class BiquadCoeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    /** Normalized peaking coefficients. Gain 0 dB returns an identity filter. */
    fun peakingCoeffs(freqHz: Int, gainDb: Double, q: Double, sampleRate: Int): BiquadCoeffs {
        if (gainDb == 0.0 || sampleRate <= 0 || freqHz <= 0 || freqHz >= sampleRate * 0.495) {
            return BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * freqHz / sampleRate
        val alpha = sin(w0) / (2.0 * q)
        val cosW = cos(w0)
        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW
        val a2 = 1.0 - alpha / a
        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /** Magnitude response of a biquad at [freqHz], in dB. */
    fun magnitudeDb(c: BiquadCoeffs, freqHz: Double, sampleRate: Int): Double {
        val w = 2.0 * Math.PI * freqHz / sampleRate
        val cw = cos(w); val cw2 = cos(2 * w)
        val sw = sin(w); val sw2 = sin(2 * w)
        val numR = c.b0 + c.b1 * cw + c.b2 * cw2
        val numI = -(c.b1 * sw + c.b2 * sw2)
        val denR = 1.0 + c.a1 * cw + c.a2 * cw2
        val denI = -(c.a1 * sw + c.a2 * sw2)
        val mag = sqrt((numR * numR + numI * numI) / (denR * denR + denI * denI).coerceAtLeast(1e-12))
        return 20.0 * log10(mag.coerceAtLeast(1e-9))
    }

    /** Stateful single biquad (Direct Form II transposed). */
    class Biquad(var coeffs: BiquadCoeffs) {
        private var z1 = 0.0
        private var z2 = 0.0
        fun process(x: Double): Double {
            val y = coeffs.b0 * x + z1
            z1 = coeffs.b1 * x - coeffs.a1 * y + z2
            z2 = coeffs.b2 * x - coeffs.a2 * y
            return y
        }
        fun reset() { z1 = 0.0; z2 = 0.0 }
    }

    /**
     * Threshold soft clipper: exact identity below ±0.85, then a tanh
     * knee saturating towards ±1.0. Normal-level audio passes through
     * bit-transparent; only overshoot is rounded off.
     */
    fun softClip(x: Double): Double {
        val t = 0.85
        val ax = kotlin.math.abs(x)
        if (ax <= t) return x
        val y = t + (1.0 - t) * kotlin.math.tanh((ax - t) / (1.0 - t))
        val capped = minOf(y, 0.9995)
        return if (x < 0) -capped else capped
    }

    /**
     * Full per-sample chain state: 10 biquads + gain staging.
     * Total linear gain = preamp (with auto-preamp) × ReplayGain gain,
     * applied BEFORE the filters; soft clipping guards the output.
     */
    class EqChain {
        private var filters: List<Biquad> = emptyList()
        var inputGain: Double = 1.0
            private set

        fun configure(sampleRate: Int, gainsDb: FloatArray, totalGainDb: Double) {
            filters = BAND_FREQS.mapIndexed { i, freq ->
                Biquad(peakingCoeffs(freq, (gainsDb.getOrElse(i) { 0f }).toDouble(), BAND_Q, sampleRate))
            }
            inputGain = 10.0.pow(totalGainDb / 20.0)
        }

        fun process(x: Double): Double {
            var y = x * inputGain
            for (f in filters) y = f.process(y)
            return softClip(y)
        }

        /**
         * v1.1.18: filters + input gain WITHOUT the soft clipper —
         * for the hearing-correction layer, which runs BEFORE the
         * main chain; peak protection belongs to the main chain's
         * clipper / the stereo stage's limiter, applied once, later.
         */
        fun processNoClip(x: Double): Double {
            var y = x * inputGain
            for (f in filters) y = f.process(y)
            return y
        }

        fun reset() { filters.forEach { it.reset() } }
    }

    // ---------- gain staging ----------

    /** Auto-preamp: negative gain matching the highest positive band boost. */
    fun autoPreampDb(gainsDb: FloatArray): Double {
        val maxBoost = gainsDb.maxOrNull()?.toDouble() ?: 0.0
        return if (maxBoost > 0.0) -maxBoost else 0.0
    }

    fun effectivePreampDb(preampDb: Float, autoPreamp: Boolean, gainsDb: FloatArray): Double =
        preampDb.toDouble() + if (autoPreamp) autoPreampDb(gainsDb) else 0.0

    /**
     * ReplayGain linear gain for the chosen mode, peak-limited so that
     * peak × gain never exceeds 1.0 (only limits, never boosts beyond
     * the tag). Returns 1.0 when the mode is off or the tag is absent.
     */
    fun replayGainLinear(mode: String, info: ReplayGainInfo?, preampDb: Float): Double {
        if (info == null) return 1.0
        val gainDb = when (mode) {
            "track" -> info.trackGainDb
            "album" -> info.albumGainDb ?: info.trackGainDb
            else -> null
        } ?: return 1.0
        val peak = when (mode) {
            "album" -> info.albumPeak ?: info.trackPeak
            else -> info.trackPeak
        }
        var linear = 10.0.pow((gainDb + preampDb) / 20.0)
        if (peak != null && peak > 0.0 && linear * peak > 1.0) {
            linear = 1.0 / peak
        }
        return linear
    }

    // ---------- v1.1.3 (item 11): slider mapping + preset state ----------

    /**
     * Vertical band-slider mapping, extracted from the UI so it is
     * unit-testable: [fractionFromTop] 0 (top of travel) = +12 dB,
     * 0.5 (centre) = 0 dB, 1 (bottom) = −12 dB.
     */
    fun bandSliderGainDb(fractionFromTop: Float): Float =
        ((0.5f - fractionFromTop.coerceIn(0f, 1f)) * 24f).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)

    /** The complete live EQ state a preset carries. */
    data class EqState(
        val bandGainsDb: FloatArray,
        val preampDb: Float,
        val bassBoost: Int,
        val virtualizer: Int,
    )

    /**
     * The state a preset applies, in one pure place: selecting a
     * preset sets ALL of bands / preamp / bass boost / virtualizer
     * from the preset object — for "Flat" that is all zeros, so a
     * Flat selection is a true zero state, never a stale leftover.
     *
     * v1.1.18: the Bass & Stage card (Bass boost / Virtualizer /
     * Crossfeed) was removed from the EQ page at the user's order,
     * so the stored bassBoost / virtualizer fields are IGNORED —
     * always applied as 0. The fields stay on [EqPreset] for file /
     * backup compatibility only; no code path may resurrect them.
     */
    fun presetState(preset: EqPreset): EqState = EqState(
        bandGainsDb = FloatArray(10) { i -> preset.bandGainsDb.getOrElse(i) { 0f } },
        preampDb = preset.preampDb,
        bassBoost = 0,
        virtualizer = 0,
    )

    // ---------- v1.1.30: Sound Tuner (dedicated-player style) ----------

    /**
     * Tuner profiles for the Sound Tuner card, modelled on the
     * preset curves of dedicated music players. Each profile is a
     * smooth 10-band shape; the Intensity control scales it and the
     * Bass/Mid/Treble musical controls tilt it, so the result is a
     * smooth curve instead of jagged single-band jumps.
     */
    val TUNER_PROFILES: List<Pair<String, FloatArray>> = listOf(
        "Flat" to FloatArray(10),
        "Smooth" to floatArrayOf(2f, 2f, 1f, 0f, 0f, 0f, 0f, 1f, 1f, 1f),
        "Warm" to floatArrayOf(4f, 3f, 2f, 1f, 0f, 0f, -1f, -1f, 0f, 0f),
        "Vocal" to floatArrayOf(-1f, -1f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f),
        "Bright" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 4f, 5f, 5f),
        "Bass" to floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Detailed" to floatArrayOf(2f, 1f, 0f, 1f, 2f, 2f, 3f, 3f, 2f, 2f),
    )

    private val TUNER_BASS_W = floatArrayOf(1f, 0.9f, 0.7f, 0.4f, 0.15f, 0f, 0f, 0f, 0f, 0f)
    private val TUNER_MID_W = floatArrayOf(0f, 0.1f, 0.3f, 0.6f, 1f, 1f, 0.6f, 0.3f, 0.1f, 0f)
    private val TUNER_TREBLE_W = floatArrayOf(0f, 0f, 0f, 0f, 0.1f, 0.3f, 0.6f, 0.8f, 0.95f, 1f)

    /**
     * Builds the live 10-band curve from a tuner profile, an
     * intensity (0..1) and the Bass/Mid/Treble musical controls
     * (each −6..+6 dB). Intensity 0 always returns flat. The
     * result is clamped to the band range so protection math
     * (auto-preamp, headroom) stays honest.
     */
    fun tunerCurve(
        profileGains: FloatArray,
        intensity: Float,
        bassDb: Float,
        midDb: Float,
        trebleDb: Float,
    ): FloatArray {
        val k = intensity.coerceIn(0f, 1f)
        val b = bassDb.coerceIn(-6f, 6f)
        val m = midDb.coerceIn(-6f, 6f)
        val t = trebleDb.coerceIn(-6f, 6f)
        return FloatArray(10) { i ->
            val tilt = b * TUNER_BASS_W[i] + m * TUNER_MID_W[i] + t * TUNER_TREBLE_W[i]
            ((profileGains.getOrElse(i) { 0f } + tilt) * k).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        }
    }

    /** Total gain staging in dB for the chain: preamp + ReplayGain (already peak-limited). */
    fun totalGainDb(preampDb: Float, autoPreamp: Boolean, gainsDb: FloatArray, mode: String, info: ReplayGainInfo?, rgPreampDb: Float): Double {
        val pre = effectivePreampDb(preampDb, autoPreamp, gainsDb)
        val rgLinear = replayGainLinear(mode, info, rgPreampDb)
        val rgDb = 20.0 * log10(rgLinear.coerceAtLeast(1e-9))
        return pre + if (mode == "off") 0.0 else rgDb
    }

    /**
     * Combined worst-case positive boost across all active gain-adding layers:
     * 10-band EQ, Adaptive Hearing (L/R), and SoundAlive Tone (tilt + vocal bell).
     */
    fun combinedPeakGainDb(
        eqGainsDb: FloatArray,
        eqActive: Boolean,
        hearLeftDb: FloatArray,
        hearRightDb: FloatArray,
        hearingActive: Boolean,
        toneTiltDb: Float,
        toneBellDb: Float,
        toneActive: Boolean,
    ): Double {
        var peak = 0.0
        if (eqActive) {
            peak += (eqGainsDb.maxOrNull()?.toDouble() ?: 0.0).coerceAtLeast(0.0)
        }
        if (hearingActive) {
            val hl = hearLeftDb.maxOrNull()?.toDouble() ?: 0.0
            val hr = hearRightDb.maxOrNull()?.toDouble() ?: 0.0
            peak += maxOf(hl, hr).coerceAtLeast(0.0)
        }
        if (toneActive) {
            peak += kotlin.math.abs(toneTiltDb).toDouble() + toneBellDb.toDouble().coerceAtLeast(0.0)
        }
        return peak
    }

    /**
     * Full multi-layer total gain staging in dB: applies EQ manual preamp (when EQ is on),
     * full multi-layer auto-preamp headroom across EQ + Hearing + Tone, and ReplayGain.
     */
    fun combinedTotalGainDb(
        preampDb: Float,
        autoPreamp: Boolean,
        eqGainsDb: FloatArray,
        eqActive: Boolean,
        hearLeftDb: FloatArray,
        hearRightDb: FloatArray,
        hearingActive: Boolean,
        toneTiltDb: Float,
        toneBellDb: Float,
        toneActive: Boolean,
        mode: String,
        info: ReplayGainInfo?,
        rgPreampDb: Float,
    ): Double {
        val manual = if (eqActive) preampDb.toDouble() else 0.0
        val autoHeadroom = if (autoPreamp) {
            -combinedPeakGainDb(
                eqGainsDb, eqActive,
                hearLeftDb, hearRightDb, hearingActive,
                toneTiltDb, toneBellDb, toneActive,
            )
        } else {
            0.0
        }
        val rgLinear = replayGainLinear(mode, info, rgPreampDb)
        val rgDb = if (mode == "off") 0.0 else 20.0 * log10(rgLinear.coerceAtLeast(1e-9))
        return manual + autoHeadroom + rgDb
    }

    // ---------- v1.1.19: route-aware overall effects gate ----------

    /**
     * The Equalizer page's overall effects switch defaults OFF on
     * the phone Speaker and ON on every other output. The switch is
     * stored per route; this is only the absent-storage default.
     */
    fun defaultEffectsEnabled(route: String): Boolean = route != "SPEAKER"

    /** A stored per-route overall choice wins; absent storage uses the route default. */
    fun effectsEnabledForRoute(route: String, stored: Boolean?): Boolean =
        stored ?: defaultEffectsEnabled(route)

    /** The first card's 10-band EQ is audible only when both switches allow it. */
    fun equalizerCardActive(effectsEnabled: Boolean, eqEnabled: Boolean, dspBypassed: Boolean): Boolean =
        effectsEnabled && eqEnabled && !dspBypassed

    /** Adaptive Hearing is audible only under the overall gate and its own profile switch. */
    fun hearingLayerActive(
        effectsEnabled: Boolean,
        hearingEnabled: Boolean,
        hasProfile: Boolean,
        dspBypassed: Boolean,
    ): Boolean = effectsEnabled && hearingEnabled && hasProfile && !dspBypassed

    /** Tone is audible only under the overall gate when either dial is off centre. */
    fun toneLayerActive(
        effectsEnabled: Boolean,
        dspBypassed: Boolean,
        bassTreble: Int,
        instrumentVocal: Int,
    ): Boolean = effectsEnabled && !dspBypassed && (bassTreble != 0 || instrumentVocal != 0)

    /** Protection/Output stage settings after the overall + bit-perfect gates. */
    fun effectiveStageSettings(
        effectsEnabled: Boolean,
        dspBypassed: Boolean,
        balance: Float,
        limiterEnabled: Boolean,
    ): Pair<Float, Boolean> =
        if (!effectsEnabled || dspBypassed) 0f to false else balance to limiterEnabled

    // ---------- v1.1.5: EQ response curve (display) ----------

    /**
     * Total magnitude response (dB) of the 10-band cascade at each of
     * [freqsHz], computed from the REAL peaking coefficients for
     * [gainsDb] at [sampleRate] — the same coefficients [EqChain]
     * runs. Flat gains give a flat 0 dB line. Display-only; the UI
     * draws this so what the user sees is what the filters do.
     */
    fun responseCurveDb(gainsDb: FloatArray, sampleRate: Int, freqsHz: DoubleArray): DoubleArray {
        val coeffs = BAND_FREQS.mapIndexed { i, freq ->
            peakingCoeffs(freq, (gainsDb.getOrElse(i) { 0f }).toDouble(), BAND_Q, sampleRate)
        }
        return DoubleArray(freqsHz.size) { j ->
            coeffs.sumOf { magnitudeDb(it, freqsHz[j], sampleRate) }
        }
    }

    // ---------- v1.1.5: stereo stage (balance / crossfeed / limiter) ----------

    /** Limiter ceiling: −1 dBFS in linear terms. */
    const val LIMITER_CEILING_DB = -1.0
    val LIMITER_CEILING_LINEAR: Double = 10.0.pow(LIMITER_CEILING_DB / 20.0)

    /**
     * L/R gains for a balance value in −1 (full left) .. +1 (full
     * right): a simple linear taper — centre is (1, 1) exactly, full
     * right is (0, 1), full left is (1, 0).
     */
    fun balanceGains(balance: Float): Pair<Double, Double> {
        val b = balance.coerceIn(-1f, 1f).toDouble()
        val left = if (b > 0.0) 1.0 - b else 1.0
        val right = if (b < 0.0) 1.0 + b else 1.0
        return left to right
    }

    /**
     * Honest headroom readout for the Protection card:
     * −(preamp + largest positive band gain + bass-boost estimate).
     * The bass boost is an Android audiofx effect with no published
     * dB figure, so its contribution is an ESTIMATE of 0.1 dB per
     * percent (100% ≈ +10 dB), labelled as an estimate wherever the
     * value is shown. The result is never positive.
     */
    fun headroomDb(preampDb: Float, gainsDb: FloatArray, bassBoostPct: Int): Double {
        val maxBoost = (gainsDb.maxOrNull() ?: 0f).toDouble().coerceAtLeast(0.0)
        val boostEst = bassBoostPct.coerceIn(0, 100) * 0.1
        return (-(preampDb.toDouble() + maxBoost + boostEst)).coerceAtMost(0.0)
    }

    /**
     * Stereo post-EQ stage: L/R balance → peak limiter, in that
     * order. Both are exact identities at their neutral settings
     * (balance centre, limiter off), and the limiter alone is an
     * exact identity for any signal whose peak stays under the
     * ceiling.
     *
     * v1.1.18: the Meier crossfeed that used to sit between them is
     * REMOVED — it lived only on the Bass & Stage card, which the
     * user ordered deleted; an effect with no control must not
     * survive invisibly in the chain.
     *
     * Limiter: feed-forward, instant attack, ~150 ms release. The
     * gain never exceeds ceiling/peak for the current frame, so no
     * output sample can exceed the ceiling; a quiet signal keeps
     * gain 1.0 and passes bit-exact.
     */
    class StereoStage {
        private var sampleRate = 44100
        private var leftGain = 1.0
        private var rightGain = 1.0
        private var limiterOn = false
        private var limiterGain = 1.0
        private var releaseCoeff = 0.0

        /** True when every stage is at its neutral setting. */
        val inactive: Boolean
            get() = leftGain == 1.0 && rightGain == 1.0 && !limiterOn

        fun configure(sampleRate: Int, balance: Float, limiterEnabled: Boolean) {
            this.sampleRate = if (sampleRate > 0) sampleRate else 44100
            val (l, r) = balanceGains(balance)
            leftGain = l
            rightGain = r
            limiterOn = limiterEnabled
            releaseCoeff = 1.0 - kotlin.math.exp(-1.0 / (this.sampleRate * 0.15))
        }

        fun reset() {
            limiterGain = 1.0
        }

        private fun limitGainFor(peak: Double): Double {
            if (!limiterOn) return 1.0
            val target = if (peak > LIMITER_CEILING_LINEAR) LIMITER_CEILING_LINEAR / peak else 1.0
            // Instant attack; on release the gain may rise but NEVER
            // past this frame's target — otherwise the release step
            // itself could push a just-under-target frame over the
            // ceiling (caught by the over-ceiling unit test).
            limiterGain = if (target < limiterGain) target
                else minOf(target, limiterGain + (1.0 - limiterGain) * releaseCoeff)
            return limiterGain
        }

        /** Processes one stereo frame; returns (left, right). */
        fun processFrame(left: Double, right: Double): Pair<Double, Double> {
            if (inactive) return left to right
            var l = left * leftGain
            var r = right * rightGain
            if (limiterOn) {
                val g = limitGainFor(maxOf(kotlin.math.abs(l), kotlin.math.abs(r)))
                l *= g
                r *= g
            }
            return l to r
        }

        /** Mono path: balance/crossfeed do not apply; the limiter does. */
        fun processMono(x: Double): Double {
            if (!limiterOn) return x
            return x * limitGainFor(kotlin.math.abs(x))
        }
    }

    // ---------- v1.1.18: shelf filters (RBJ) + Tone stage ----------

    /** Normalized low-shelf coefficients. Gain 0 dB returns an identity filter. */
    fun lowShelfCoeffs(freqHz: Int, gainDb: Double, slopeS: Double, sampleRate: Int): BiquadCoeffs {
        if (gainDb == 0.0 || sampleRate <= 0) return BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * freqHz / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slopeS - 1.0) + 2.0)
        val sq = 2.0 * sqrt(a) * alpha
        val b0 = a * ((a + 1) - (a - 1) * cosW + sq)
        val b1 = 2 * a * ((a - 1) - (a + 1) * cosW)
        val b2 = a * ((a + 1) - (a - 1) * cosW - sq)
        val a0 = (a + 1) + (a - 1) * cosW + sq
        val a1 = -2.0 * ((a - 1) + (a + 1) * cosW)
        val a2 = (a + 1) + (a - 1) * cosW - sq
        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /** Normalized high-shelf coefficients. Gain 0 dB returns an identity filter. */
    fun highShelfCoeffs(freqHz: Int, gainDb: Double, slopeS: Double, sampleRate: Int): BiquadCoeffs {
        if (gainDb == 0.0 || sampleRate <= 0) return BiquadCoeffs(1.0, 0.0, 0.0, 0.0, 0.0)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * Math.PI * freqHz / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / 2.0 * sqrt((a + 1.0 / a) * (1.0 / slopeS - 1.0) + 2.0)
        val sq = 2.0 * sqrt(a) * alpha
        val b0 = a * ((a + 1) + (a - 1) * cosW + sq)
        val b1 = -2 * a * ((a - 1) + (a + 1) * cosW)
        val b2 = a * ((a + 1) + (a - 1) * cosW - sq)
        val a0 = (a + 1) - (a - 1) * cosW + sq
        val a1 = 2.0 * ((a - 1) - (a + 1) * cosW)
        val a2 = (a + 1) - (a - 1) * cosW - sq
        return BiquadCoeffs(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    /**
     * Samsung SoundAlive's two balance dials, mirrored (v1.1.18):
     *  - Bass–Treble: ONE tilt axis pivoting at [TONE_PIVOT_HZ].
     *    Slider −50 (full Bass) .. +50 (full Treble); the tilt is
     *    realised as a low shelf at −tilt + a high shelf at +tilt,
     *    reaching ±[TONE_MAX_TILT_DB] at the spectrum ends.
     *  - Instrument–Vocal: a broad presence bell at
     *    [VOCAL_BELL_HZ]; slider −50 (full Instrument, mid scoop)
     *    .. +50 (full Vocal, mid lift), max ±[VOCAL_MAX_DB].
     * Both dials are stereo-linked and exact identities at centre.
     */
    const val TONE_PIVOT_HZ = 900
    const val TONE_MAX_TILT_DB = 8f
    const val TONE_SHELF_SLOPE = 0.9
    const val VOCAL_BELL_HZ = 1000
    const val VOCAL_BELL_Q = 0.8
    const val VOCAL_MAX_DB = 6f
    const val TONE_SLIDER_MAX = 50

    /** Tilt in dB for a Bass–Treble slider value (−50..+50; + = toward Treble). */
    fun toneTiltDb(slider: Int): Float =
        slider.coerceIn(-TONE_SLIDER_MAX, TONE_SLIDER_MAX).toFloat() / TONE_SLIDER_MAX * TONE_MAX_TILT_DB

    /** Bell gain in dB for an Instrument–Vocal slider value (−50..+50; + = toward Vocal). */
    fun vocalBellDb(slider: Int): Float =
        slider.coerceIn(-TONE_SLIDER_MAX, TONE_SLIDER_MAX).toFloat() / TONE_SLIDER_MAX * VOCAL_MAX_DB

    /**
     * The readout for a balance dial: "Balanced" at centre, else
     * "<side> +N" with N on a 0..10 scale (slider steps of 5).
     */
    fun toneValueLabel(slider: Int, negativeSide: String, positiveSide: String): String {
        val s = slider.coerceIn(-TONE_SLIDER_MAX, TONE_SLIDER_MAX)
        if (s == 0) return "Balanced"
        val n = kotlin.math.round(kotlin.math.abs(s) / 5f).toInt()
        return if (s > 0) "$positiveSide +$n" else "$negativeSide +$n"
    }

    /** Stateful Tone stage: low shelf → high shelf → presence bell, per channel. */
    class ToneStage {
        private var filters: List<Biquad> = emptyList()
        var tiltDb: Float = 0f
            private set
        var bellDb: Float = 0f
            private set

        /** True when both dials are centred (the stage is then an exact identity). */
        val inactive: Boolean get() = tiltDb == 0f && bellDb == 0f

        fun configure(sampleRate: Int, tiltDb: Float, bellDb: Float) {
            this.tiltDb = tiltDb
            this.bellDb = bellDb
            if (inactive || sampleRate <= 0) {
                filters = emptyList()
                return
            }
            filters = listOf(
                Biquad(lowShelfCoeffs(TONE_PIVOT_HZ, -tiltDb.toDouble(), TONE_SHELF_SLOPE, sampleRate)),
                Biquad(highShelfCoeffs(TONE_PIVOT_HZ, tiltDb.toDouble(), TONE_SHELF_SLOPE, sampleRate)),
                Biquad(peakingCoeffs(VOCAL_BELL_HZ, bellDb.toDouble(), VOCAL_BELL_Q, sampleRate)),
            )
        }

        fun process(x: Double): Double {
            var y = x
            for (f in filters) y = f.process(y)
            return y
        }

        fun reset() { filters.forEach { it.reset() } }
    }

    // ---------- v1.1.18: Adaptive Hearing (Samsung Adapt Sound mirror) ----------

    /** Test frequencies of the hearing test, Hz (Samsung's per-beep sweep set). */
    val HEARING_TEST_FREQS = intArrayOf(125, 250, 500, 1000, 2000, 4000, 8000)

    /**
     * Beep levels of one frequency's ascending series, dB relative
     * to the loudest beep (0). 11 beeps, 5 dB apart, starting at
     * −50 dB (below audibility for nearly everyone at sane volume).
     */
    val HEARING_STEP_LEVELS_DB = floatArrayOf(-50f, -45f, -40f, -35f, -30f, -25f, -20f, -15f, -10f, -5f, 0f)

    /** Hard ceiling of a hearing-test beep's peak amplitude (full scale = 1.0). */
    const val HEARING_TONE_MAX_PEAK = 0.5

    /** Maximum compensation the profile may apply at any frequency. */
    const val HEARING_MAX_LIFT_DB = 12f

    /** Maximum allowed step between neighbouring frequencies' lifts, dB. */
    const val HEARING_MAX_STEP_DB = 6f

    const val HEARING_SOURCE_TEST = "test"
    const val HEARING_SOURCE_UNDER30 = "under30"
    const val HEARING_SOURCE_AGE3060 = "age3060"
    const val HEARING_SOURCE_OVER60 = "over60"
    const val CLEAR_SOFT_NONE = "none"
    const val CLEAR_SOFT_CLEAR = "clear"
    const val CLEAR_SOFT_SOFT = "soft"

    /**
     * Samsung's model, in one pure function: a hearing profile
     * compensates each frequency by how much WORSE that ear hears
     * it than its own best frequency. [thresholdsDb] are the
     * per-frequency beep levels (from [HEARING_STEP_LEVELS_DB]) at
     * which the ear first heard the tone; the reference is the
     * lowest (best) threshold, lifts are clamped to
     * [0, HEARING_MAX_LIFT_DB], and a two-pass gradient limit
     * guarantees no step between neighbours exceeds
     * [HEARING_MAX_STEP_DB]. A frequency never heard at the loudest
     * beep carries the max threshold (0 dB) and so earns the
     * largest lift the smoothing allows.
     */
    fun hearingLifts(thresholdsDb: FloatArray): FloatArray {
        if (thresholdsDb.isEmpty()) return FloatArray(0)
        val reference = thresholdsDb.min()
        val lifts = FloatArray(thresholdsDb.size) { i ->
            (thresholdsDb[i] - reference).coerceIn(0f, HEARING_MAX_LIFT_DB)
        }
        // Gradient limit: forward then backward pass, reductions only.
        for (i in 1 until lifts.size) {
            lifts[i] = minOf(lifts[i], lifts[i - 1] + HEARING_MAX_STEP_DB)
        }
        for (i in lifts.size - 2 downTo 0) {
            lifts[i] = minOf(lifts[i], lifts[i + 1] + HEARING_MAX_STEP_DB)
        }
        return lifts
    }

    /**
     * Log-frequency interpolation of lifts at [HEARING_TEST_FREQS]
     * onto the 10 EQ band centres. Outside the tested range the
     * nearest tested lift is held flat (31/62 Hz take the 125 Hz
     * lift; 16 kHz takes the 8 kHz lift).
     */
    fun hearingBandGains(liftsAtTestFreqs: FloatArray): FloatArray {
        val out = FloatArray(BAND_FREQS.size)
        if (liftsAtTestFreqs.size != HEARING_TEST_FREQS.size) return out
        for (b in BAND_FREQS.indices) {
            val f = BAND_FREQS[b].toDouble()
            out[b] = when {
                f <= HEARING_TEST_FREQS.first() -> liftsAtTestFreqs.first()
                f >= HEARING_TEST_FREQS.last() -> liftsAtTestFreqs.last()
                else -> {
                    var i = 0
                    while (i < HEARING_TEST_FREQS.size - 1 &&
                        HEARING_TEST_FREQS[i + 1] < f
                    ) i++
                    val f0 = HEARING_TEST_FREQS[i].toDouble()
                    val f1 = HEARING_TEST_FREQS[i + 1].toDouble()
                    val t = (log10(f / f0) / log10(f1 / f0)).toFloat()
                    liftsAtTestFreqs[i] + t * (liftsAtTestFreqs[i + 1] - liftsAtTestFreqs[i])
                }
            }
        }
        return out
    }

    /**
     * Samsung's Clear / Soft preference as a gentle high-frequency
     * tilt over the profile: Clear reaches +2 dB at 16 kHz, Soft
     * −2 dB, both 0 at and below 4 kHz. Any other mode = 0.
     */
    fun clearSoftAdjustDb(freqHz: Int, mode: String): Float {
        val sign = when (mode) {
            CLEAR_SOFT_CLEAR -> 1f
            CLEAR_SOFT_SOFT -> -1f
            else -> return 0f
        }
        if (freqHz <= 4000) return 0f
        val t = (log10(freqHz / 4000.0) / log10(16000.0 / 4000.0)).toFloat().coerceIn(0f, 1f)
        return sign * 2f * t
    }

    /** Full per-band hearing gains: lifts interpolated to bands + Clear/Soft tilt, clamped to [0, 12]. */
    fun hearingProfileBandGains(liftsAtTestFreqs: FloatArray, clearSoftMode: String): FloatArray {
        val bands = hearingBandGains(liftsAtTestFreqs)
        for (i in bands.indices) {
            bands[i] = (bands[i] + clearSoftAdjustDb(BAND_FREQS[i], clearSoftMode))
                .coerceIn(0f, HEARING_MAX_LIFT_DB)
        }
        return bands
    }

    /**
     * Samsung's age-preset shapes as lifts at [HEARING_TEST_FREQS]
     * (both ears equal): Under 30 = gentle HIGH lift only; 30 to 60
     * = mid + high; Over 60 = a lift across ALL frequencies rising
     * to the highs. All inside the cap and step rules by construction.
     */
    fun agePresetLifts(source: String): FloatArray = when (source) {
        HEARING_SOURCE_UNDER30 -> floatArrayOf(0f, 0f, 0f, 0f, 1f, 2.5f, 4f)
        HEARING_SOURCE_AGE3060 -> floatArrayOf(0f, 0f, 1.5f, 3f, 4f, 5f, 6f)
        HEARING_SOURCE_OVER60 -> floatArrayOf(3f, 3.5f, 4f, 5f, 6f, 7f, 8f)
        else -> FloatArray(HEARING_TEST_FREQS.size)
    }

    /**
     * One hearing-test beep as a stereo 16-bit WAV: a pure sine at
     * [freqHz] in ONE channel only ([ear] 0 = left, 1 = right; the
     * other channel is digital silence), [levelDb] from
     * [HEARING_STEP_LEVELS_DB], peak capped at
     * [HEARING_TONE_MAX_PEAK], with raised-cosine fades at both ends
     * so the beep never clicks. Pure and unit-tested — the file the
     * test plays is exactly these bytes.
     */
    fun hearingToneWavBytes(
        freqHz: Int,
        ear: Int,
        levelDb: Float,
        seconds: Double = 0.6,
        sampleRate: Int = 44100,
    ): ByteArray {
        val frames = (sampleRate * seconds).toInt()
        val data = ByteArray(44 + frames * 4)
        fun putStr(off: Int, s: String) { s.toByteArray(Charsets.US_ASCII).copyInto(data, off) }
        fun putInt(off: Int, v: Int) { for (i in 0..3) data[off + i] = (v shr (8 * i)).toByte() }
        fun putShort(off: Int, v: Int) {
            data[off] = v.toByte()
            data[off + 1] = (v shr 8).toByte()
        }
        putStr(0, "RIFF"); putInt(4, 36 + frames * 4); putStr(8, "WAVE")
        putStr(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, 2)
        putInt(24, sampleRate); putInt(28, sampleRate * 4); putShort(32, 4); putShort(34, 16)
        putStr(36, "data"); putInt(40, frames * 4)
        val peak = HEARING_TONE_MAX_PEAK * 10.0.pow(levelDb / 20.0)
        val fadeFrames = (sampleRate * 0.04).toInt().coerceAtLeast(1)
        for (i in 0 until frames) {
            val env = when {
                i < fadeFrames -> 0.5 - 0.5 * cos(Math.PI * i / fadeFrames)
                i >= frames - fadeFrames -> 0.5 - 0.5 * cos(Math.PI * (frames - 1 - i) / fadeFrames)
                else -> 1.0
            }
            val s = (sin(2 * Math.PI * freqHz * i / sampleRate) * peak * env * 32767.0)
                .roundToInt().coerceIn(-32768, 32767)
            val off = 44 + i * 4
            if (ear == 0) {
                putShort(off, s); putShort(off + 2, 0)
            } else {
                putShort(off, 0); putShort(off + 2, s)
            }
        }
        return data
    }

    /**
     * IEC 60318-4 / ISO-226 inspired headphone equal-loudness offsets (dB relative
     * to 1 kHz) at [HEARING_TEST_FREQS] (125..8000 Hz) so normal-hearing ears do
     * not receive artificial bass/treble lifts from uncompensated digital sine waves.
     */
    val HEARING_ISO_OFFSETS_DB = floatArrayOf(10.5f, 5.5f, 2.0f, 0.0f, -1.5f, -2.5f, 4.5f)
    const val HEARING_COARSE_STEP_DB = 5.0f
    const val HEARING_FINE_STEP_DB = 2.5f
    const val HEARING_MIN_HL_DB = -50.0f
    const val HEARING_MAX_HL_DB = 0.0f

    fun hearingIsoOffsetDb(freqHz: Int): Float {
        val exactIdx = HEARING_TEST_FREQS.indexOf(freqHz)
        if (exactIdx >= 0) return HEARING_ISO_OFFSETS_DB[exactIdx]
        val f = freqHz.toDouble()
        if (f <= HEARING_TEST_FREQS.first()) return HEARING_ISO_OFFSETS_DB.first()
        if (f >= HEARING_TEST_FREQS.last()) return HEARING_ISO_OFFSETS_DB.last()
        var i = 0
        while (i < HEARING_TEST_FREQS.size - 1 && HEARING_TEST_FREQS[i + 1] < f) i++
        val f0 = HEARING_TEST_FREQS[i].toDouble()
        val f1 = HEARING_TEST_FREQS[i + 1].toDouble()
        val t = (log10(f / f0) / log10(f1 / f0)).toFloat()
        return HEARING_ISO_OFFSETS_DB[i] + t * (HEARING_ISO_OFFSETS_DB[i + 1] - HEARING_ISO_OFFSETS_DB[i])
    }

    /**
     * Calibrated digital tone level (dB relative to [HEARING_TONE_MAX_PEAK]) for a target
     * hearing-level step [hlDb], capped at [-55, 0] dB so headphone output stays safe.
     */
    fun hearingIsoCalibratedLevelDb(freqHz: Int, hlDb: Float): Float =
        (hlDb + hearingIsoOffsetDb(freqHz)).coerceIn(-55f, 0f)

    /** Scales a 10-band hearing profile cleanly by comfort [strengthPct] (0..100%). */
    fun scaleHearingBands(bands: FloatArray, strengthPct: Int): FloatArray {
        val scale = strengthPct.coerceIn(0, 100) / 100f
        return FloatArray(bands.size) { i ->
            (bands[i] * scale).coerceIn(0f, HEARING_MAX_LIFT_DB)
        }
    }

    /** Full per-band hearing gains scaled by [strengthPct] (0..100%). */
    fun hearingProfileBandGains(
        liftsAtTestFreqs: FloatArray,
        clearSoftMode: String,
        strengthPct: Int,
    ): FloatArray = scaleHearingBands(
        hearingProfileBandGains(liftsAtTestFreqs, clearSoftMode),
        strengthPct,
    )

    /**
     * Modified Hughson-Westlake bracketing state for one (ear, freq) measurement:
     * coarse +5 dB search until first heard response, then -2.5 dB fine probe with
     * clinical confirmation to catch false-positive taps.
     */
    data class HearingStepState(
        val hlDb: Float = HEARING_MIN_HL_DB,
        val coarseFound: Boolean = false,
        val awaitingConfirm: Boolean = false,
    )

    /**
     * Advances Modified Hughson-Westlake bracketing by one user response.
     * Returns `(nextState, resolvedThresholdDb)` where non-null `resolvedThresholdDb`
     * signals this frequency is finished with 2.5 dB accuracy.
     */
    fun hearingNextStep(state: HearingStepState, heard: Boolean): Pair<HearingStepState, Float?> {
        val cur = state.hlDb.coerceIn(HEARING_MIN_HL_DB, HEARING_MAX_HL_DB)
        if (!state.coarseFound) {
            return if (!heard) {
                if (cur >= HEARING_MAX_HL_DB) {
                    state to HEARING_MAX_HL_DB
                } else {
                    HearingStepState(
                        hlDb = minOf(HEARING_MAX_HL_DB, cur + HEARING_COARSE_STEP_DB),
                        coarseFound = false,
                        awaitingConfirm = false,
                    ) to null
                }
            } else {
                if (cur <= HEARING_MIN_HL_DB) {
                    HearingStepState(HEARING_MIN_HL_DB, coarseFound = true, awaitingConfirm = true) to null
                } else {
                    HearingStepState(
                        hlDb = (cur - HEARING_FINE_STEP_DB).coerceAtLeast(HEARING_MIN_HL_DB),
                        coarseFound = true,
                        awaitingConfirm = false,
                    ) to null
                }
            }
        }
        if (!state.awaitingConfirm) {
            // Probing 2.5 dB softer than initial coarse detection.
            return if (heard) {
                state to cur
            } else {
                HearingStepState(
                    hlDb = minOf(HEARING_MAX_HL_DB, cur + HEARING_FINE_STEP_DB),
                    coarseFound = true,
                    awaitingConfirm = true,
                ) to null
            }
        }
        // Final confirmation check to guard against accidental false-positive taps.
        return if (heard) {
            state to cur
        } else {
            val resumeAt = minOf(HEARING_MAX_HL_DB, cur + HEARING_COARSE_STEP_DB)
            if (cur >= HEARING_MAX_HL_DB) {
                state to HEARING_MAX_HL_DB
            } else {
                HearingStepState(
                    hlDb = resumeAt,
                    coarseFound = false,
                    awaitingConfirm = false,
                ) to null
            }
        }
    }

    /**
     * Samsung-style pulsed calibrated audiometric stimulus: [pulses] short 220 ms bursts
     * separated by 120 ms silence pauses, ISO-226 equal-loudness calibrated at [hlDb],
     * routed strictly to a single ear channel ([ear] 0 = left, 1 = right), peak capped.
     */
    fun hearingCalibratedPulseWavBytes(
        freqHz: Int,
        ear: Int,
        hlDb: Float,
        pulses: Int = 3,
        sampleRate: Int = 44100,
    ): ByteArray {
        val calibratedDb = hearingIsoCalibratedLevelDb(freqHz, hlDb)
        val count = pulses.coerceIn(1, 5)
        val pulseFrames = (sampleRate * 0.22).toInt().coerceAtLeast(1)
        val gapFrames = (sampleRate * 0.12).toInt()
        val fadeFrames = (sampleRate * 0.025).toInt().coerceIn(1, pulseFrames / 2)
        val totalFrames = count * pulseFrames + (count - 1) * gapFrames
        val data = ByteArray(44 + totalFrames * 4)
        fun putStr(off: Int, s: String) { s.toByteArray(Charsets.US_ASCII).copyInto(data, off) }
        fun putInt(off: Int, v: Int) { for (i in 0..3) data[off + i] = (v shr (8 * i)).toByte() }
        fun putShort(off: Int, v: Int) {
            data[off] = v.toByte()
            data[off + 1] = (v shr 8).toByte()
        }
        putStr(0, "RIFF"); putInt(4, 36 + totalFrames * 4); putStr(8, "WAVE")
        putStr(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, 2)
        putInt(24, sampleRate); putInt(28, sampleRate * 4); putShort(32, 4); putShort(34, 16)
        putStr(36, "data"); putInt(40, totalFrames * 4)
        val peak = HEARING_TONE_MAX_PEAK * 10.0.pow(calibratedDb / 20.0)
        val stride = pulseFrames + gapFrames
        for (i in 0 until totalFrames) {
            val local = i % stride
            if (local >= pulseFrames) continue
            val env = when {
                local < fadeFrames -> 0.5 - 0.5 * cos(Math.PI * local / fadeFrames)
                local >= pulseFrames - fadeFrames ->
                    0.5 - 0.5 * cos(Math.PI * (pulseFrames - 1 - local) / fadeFrames)
                else -> 1.0
            }
            val s = (sin(2 * Math.PI * freqHz * local / sampleRate) * peak * env * 32767.0)
                .roundToInt().coerceIn(-32768, 32767)
            val off = 44 + i * 4
            if (ear == 0) {
                putShort(off, s); putShort(off + 2, 0)
            } else {
                putShort(off, 0); putShort(off + 2, s)
            }
        }
        return data
    }

    // ---------- built-in presets ----------

    val BUILT_IN_PRESETS: List<EqPreset> = listOf(
        EqPreset(-1, "Flat", true),
        EqPreset(-2, "Bass", true, listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f), bassBoost = 40),
        EqPreset(-3, "Treble", true, listOf(0f, 0f, 0f, 0f, 0f, 1f, 3f, 4f, 5f, 6f)),
        EqPreset(-4, "Vocal", true, listOf(-2f, -1f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f)),
        EqPreset(-5, "Rock", true, listOf(4f, 3f, 1f, 0f, -1f, 1f, 3f, 4f, 4f, 3f), bassBoost = 20),
        EqPreset(-6, "Jazz", true, listOf(3f, 2f, 1f, 1f, 0f, 1f, 2f, 2f, 3f, 2f)),
        EqPreset(-7, "Electronic", true, listOf(5f, 4f, 2f, 0f, -1f, 0f, 1f, 3f, 4f, 5f), bassBoost = 30),
    )

    // ---------- AutoEq parsing ----------

    data class AutoEqProfile(val preampDb: Double, val bandGainsDb: FloatArray, val filtersParsed: Int)

    /** Nearest EQ band index for an arbitrary centre frequency. */
    fun nearestBandIndex(freqHz: Double): Int {
        var best = 0
        var bestDist = Double.MAX_VALUE
        BAND_FREQS.forEachIndexed { i, f ->
            val d = kotlin.math.abs(log10(freqHz / f))
            if (d < bestDist) { bestDist = d; best = i }
        }
        return best
    }

    /**
     * Parses a standard AutoEq / EqualizerAPO parametric profile:
     *   Preamp: -6.2 dB
     *   Filter 1: ON PK Fc 1000 Hz Gain 3.0 dB Q 1.41
     *   Filter 2: ON LS Fc 100 Hz Gain 4.0 dB Q 0.7   (shelf -> edge band)
     * and the GraphicEQ form:
     *   GraphicEQ: 31 -1.5; 62 0.5; 125 1.0; ...
     * Peaking gains land on the nearest of the 10 bands (summed);
     * low/high shelves land on the 31 Hz / 16 kHz edge bands.
     */
    fun parseAutoEq(text: String): AutoEqProfile {
        val gains = FloatArray(10)
        var preamp = 0.0
        var parsed = 0
        val preampRe = Regex("""Preamp:\s*(-?[\d.]+)\s*dB""", RegexOption.IGNORE_CASE)
        val filterRe = Regex(
            """Filter\s+\d+:\s+(ON|OFF)\s+(PK|PEAKING|LS|LSC|LOW_SHELF|HS|HSC|HIGH_SHELF|BP|NO)\s+Fc\s+([\d.]+)\s*Hz\s+Gain\s+(-?[\d.]+)\s*dB""",
            RegexOption.IGNORE_CASE,
        )
        val graphicRe = Regex("""GraphicEQ:\s*(.+)""", RegexOption.IGNORE_CASE)
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            preampRe.find(line)?.let { preamp = it.groupValues[1].toDoubleOrNull() ?: preamp }
            graphicRe.find(line)?.let { m ->
                for (part in m.groupValues[1].split(';')) {
                    val bits = part.trim().split(Regex("\\s+"))
                    if (bits.size >= 2) {
                        val f = bits[0].toDoubleOrNull()
                        val g = bits[1].toFloatOrNull()
                        if (f != null && g != null) {
                            gains[nearestBandIndex(f)] += g
                            parsed++
                        }
                    }
                }
            }
            val fm = filterRe.find(line) ?: continue
            if (fm.groupValues[1].equals("OFF", ignoreCase = true)) continue
            val type = fm.groupValues[2].uppercase()
            val freq = fm.groupValues[3].toDoubleOrNull() ?: continue
            val gain = fm.groupValues[4].toFloatOrNull() ?: continue
            val idx = when (type) {
                "LS", "LSC", "LOW_SHELF" -> 0
                "HS", "HSC", "HIGH_SHELF" -> 9
                else -> nearestBandIndex(freq)
            }
            gains[idx] += gain
            parsed++
        }
        for (i in gains.indices) gains[i] = gains[i].coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        return AutoEqProfile(preamp, gains, parsed)
    }

    // ---------- LRC synced lyrics ----------

    private val LRC_TIME = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    /** Parses .lrc content: [mm:ss.xx] lines, multi-tag lines supported, sorted by time. */
    fun parseLrc(text: String): List<LrcLine> {
        val out = ArrayList<LrcLine>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val matches = LRC_TIME.findAll(line).toList()
            if (matches.isEmpty()) continue
            val lyric = LRC_TIME.replace(line, "").trim()
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val fracMs = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10
                    else -> (fracRaw.take(3).toLongOrNull() ?: 0L)
                }
                out += LrcLine(min * 60_000 + sec * 1000 + fracMs, lyric)
            }
        }
        return out.sortedBy { it.timeMs }
    }

    /** Index of the line active at [positionMs]; -1 before the first line. */
    fun lrcIndexAt(lines: List<LrcLine>, positionMs: Long): Int {
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs) idx = i else break
        }
        return idx
    }

    // ---------- local library helpers ----------

    /** Voice/call-recording style folders the user can hide wholesale. */
    fun isShortContentFolder(path: String): Boolean {
        val segments = path.lowercase().split('/', '\\')
        return segments.any { seg ->
            seg.contains("call record") || seg.contains("callrecord") ||
                seg.contains("voice record") || seg.contains("voice note") ||
                seg.contains("whatsapp audio") || seg == "call recordings"
        }
    }

    /** Offline caching is allowed only for remote tracks the source marked downloadable. */
    fun cacheAllowed(track: AudioTrack): Boolean =
        track.sourceType != SourceTypes.LOCAL && track.isCacheable
}

/**
 * ReplayGain tag parsers over raw file bytes (pure, unit-tested with
 * synthetic fixtures). Supports:
 *  - FLAC Vorbis comments (REPLAYGAIN_TRACK_GAIN etc.)
 *  - Ogg Vorbis comment packet
 *  - ID3v2.3/v2.4 TXXX frames (description = tag name)
 */
object TagParser {

    fun parse(bytes: ByteArray): ReplayGainInfo? = when {
        bytes.size >= 4 && bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() -> parseFlac(bytes)
        bytes.size >= 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() -> parseId3(bytes)
        bytes.size >= 4 && bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() -> parseOgg(bytes)
        else -> null
    }

    private fun dbValue(s: String?): Double? =
        s?.trim()?.removeSuffix("dB")?.removeSuffix("DB")?.trim()?.toDoubleOrNull()

    private fun infoFromComments(comments: Map<String, String>): ReplayGainInfo? {
        val info = ReplayGainInfo(
            trackGainDb = dbValue(comments["REPLAYGAIN_TRACK_GAIN"]),
            albumGainDb = dbValue(comments["REPLAYGAIN_ALBUM_GAIN"]),
            trackPeak = comments["REPLAYGAIN_TRACK_PEAK"]?.toDoubleOrNull(),
            albumPeak = comments["REPLAYGAIN_ALBUM_PEAK"]?.toDoubleOrNull(),
        )
        return if (info.trackGainDb == null && info.albumGainDb == null &&
            info.trackPeak == null && info.albumPeak == null
        ) null else info
    }

    // ---- Vorbis comment block (shared by FLAC + Ogg) ----

    /** Reads a Vorbis comment structure starting at [offset]: vendor len, count, entries. */
    fun parseVorbisCommentBlock(bytes: ByteArray, offset: Int): Map<String, String> {
        val out = HashMap<String, String>()
        var p = offset
        fun u32le(): Int? {
            if (p < 0 || p > bytes.size - 4) return null
            val v = (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                ((bytes[p + 2].toInt() and 0xFF) shl 16) or ((bytes[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        val vendorLen = u32le() ?: return out
        if (vendorLen < 0 || vendorLen > bytes.size - p) return out
        p += vendorLen
        val count = u32le() ?: return out
        repeat(count.coerceIn(0, 4096)) {
            val len = u32le() ?: return out
            if (len < 0 || len > bytes.size - p) return out
            val entry = String(bytes, p, len, Charsets.UTF_8)
            p += len
            val eq = entry.indexOf('=')
            if (eq > 0) out[entry.substring(0, eq).uppercase()] = entry.substring(eq + 1)
        }
        return out
    }

    fun parseFlac(bytes: ByteArray): ReplayGainInfo? {
        if (bytes.size < 8) return null
        var p = 4 // "fLaC"
        while (p + 4 <= bytes.size) {
            val header = bytes[p].toInt() and 0xFF
            val isLast = header and 0x80 != 0
            val type = header and 0x7F
            val len = ((bytes[p + 1].toInt() and 0xFF) shl 16) or
                ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)
            p += 4
            if (type == 4) {
                return infoFromComments(parseVorbisCommentBlock(bytes, p))
            }
            p += len
            if (isLast) break
        }
        return null
    }

    fun parseOgg(bytes: ByteArray): ReplayGainInfo? {
        // Find the "\x03vorbis" comment packet signature anywhere in the head bytes.
        val sig = byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(),
            'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
        val limit = minOf(bytes.size - sig.size, 65536)
        for (i in 0..limit) {
            var match = true
            for (j in sig.indices) if (bytes[i + j] != sig[j]) { match = false; break }
            if (match) return infoFromComments(parseVorbisCommentBlock(bytes, i + sig.size))
        }
        return null
    }

    // ---- ID3v2 TXXX ----

    fun parseId3(bytes: ByteArray): ReplayGainInfo? {
        if (bytes.size < 10) return null
        val version = bytes[3].toInt() and 0xFF
        val tagSize = syncsafe(bytes, 6)
        val end = minOf(10 + tagSize, bytes.size)
        var p = 10
        val comments = HashMap<String, String>()
        while (p + 10 <= end) {
            val frameId = String(bytes, p, 4, Charsets.US_ASCII)
            if (frameId.all { it == '\u0000' }) break
            val frameSize = if (version >= 4) syncsafe(bytes, p + 4)
            else ((bytes[p + 4].toInt() and 0xFF) shl 24) or ((bytes[p + 5].toInt() and 0xFF) shl 16) or
                ((bytes[p + 6].toInt() and 0xFF) shl 8) or (bytes[p + 7].toInt() and 0xFF)
            val dataStart = p + 10
            if (frameSize <= 0 || dataStart > bytes.size || frameSize > bytes.size - dataStart) break
            if (frameId == "TXXX") {
                parseTxxx(bytes.copyOfRange(dataStart, dataStart + frameSize))?.let { (k, v) ->
                    comments[k.uppercase()] = v
                }
            }
            p = dataStart + frameSize
        }
        return infoFromComments(comments)
    }

    private fun syncsafe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or (bytes[offset + 3].toInt() and 0x7F)

    /** TXXX payload: encoding byte, description (null-terminated), value. UTF-16 approximated via UTF-8 strip. */
    private fun parseTxxx(data: ByteArray): Pair<String, String>? {
        if (data.isEmpty()) return null
        val encoding = data[0].toInt() and 0xFF
        return try {
            if (encoding == 1 || encoding == 2) {
                // UTF-16 with BOM: find double-null terminator.
                var i = 1
                while (i + 1 < data.size && !(data[i] == 0.toByte() && data[i + 1] == 0.toByte())) i += 2
                val desc = String(data, 1, maxOf(0, i - 1), Charsets.UTF_16).trim().trim('\uFEFF')
                val valueStart = i + 2
                if (valueStart >= data.size) return null
                val value = String(data, valueStart, data.size - valueStart, Charsets.UTF_16).trim().trim('\u0000')
                desc to value
            } else {
                val charset = if (encoding == 3) Charsets.UTF_8 else Charsets.ISO_8859_1
                var i = 1
                while (i < data.size && data[i] != 0.toByte()) i++
                val desc = String(data, 1, maxOf(0, i - 1), charset).trim()
                if (i + 1 >= data.size) return null
                val value = String(data, i + 1, data.size - i - 1, charset).trim().trim('\u0000')
                desc to value
            }
        } catch (_: Throwable) { null }
    }
}
