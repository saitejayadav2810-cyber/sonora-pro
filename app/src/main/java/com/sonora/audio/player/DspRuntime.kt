package com.sonora.audio.player

import androidx.compose.runtime.Immutable
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.EqPreset
import com.sonora.audio.data.ReplayGainInfo
import com.sonora.audio.data.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Audio output routes tracked by [AudioRouteMonitor] (Phase 6). */
object AudioRoutes {
    const val SPEAKER = "SPEAKER"
    const val WIRED_HEADSET = "WIRED_HEADSET"
    const val BLUETOOTH = "BLUETOOTH"
    const val USB_DAC = "USB_DAC"

    fun label(route: String): String = when (route) {
        WIRED_HEADSET -> "Wired"
        BLUETOOTH -> "Bluetooth"
        USB_DAC -> "USB DAC"
        else -> "Speaker"
    }
}

/**
 * Immutable consistent snapshot consumed by the audio thread (`SonoraAudioProcessor`)
 * so slider drags and route switches never produce torn reads between gains, bypass,
 * hearing arrays, and preamp headroom.
 */
@Immutable
data class DspSnapshot(
    val revision: Int = 0,
    val bypassed: Boolean = false,
    val effectsEnabled: Boolean = false,
    val eqEnabled: Boolean = false,
    val bandGains: FloatArray = FloatArray(10),
    val preampDb: Float = 0f,
    val autoPreamp: Boolean = true,
    val limiterEnabled: Boolean = false,
    val balance: Float = 0f,
    val replayGainMode: String = "off",
    val replayGainPreampDb: Float = 0f,
    val replayGainInfo: ReplayGainInfo? = null,
    val hearingEnabled: Boolean = false,
    val hasHearingProfile: Boolean = false,
    val hearingLeftBands: FloatArray = FloatArray(10),
    val hearingRightBands: FloatArray = FloatArray(10),
    val hearingStrengthPct: Int = 100,
    val toneBassTreble: Int = 0,
    val toneInstrumentVocal: Int = 0,
) {
    val equalizerCardActive: Boolean
        get() = DspLogic.equalizerCardActive(effectsEnabled, eqEnabled, bypassed)

    val hearingActive: Boolean
        get() = DspLogic.hearingLayerActive(effectsEnabled, hearingEnabled, hasHearingProfile, bypassed)

    val toneActive: Boolean
        get() = DspLogic.toneLayerActive(effectsEnabled, bypassed, toneBassTreble, toneInstrumentVocal)

    fun activeGains(): FloatArray =
        if (equalizerCardActive) bandGains else FloatArray(10)

    fun hearingGains(channel: Int): FloatArray =
        if (hearingActive) {
            if (channel == 0) hearingLeftBands else hearingRightBands
        } else {
            FloatArray(10)
        }

    fun stageSettings(): Pair<Float, Boolean> =
        DspLogic.effectiveStageSettings(effectsEnabled, bypassed, balance, limiterEnabled)

    fun totalGainDb(): Double {
        if (bypassed) return 0.0
        val eqOn = equalizerCardActive
        val hearOn = hearingActive
        val toneOn = toneActive
        val tilt = if (toneOn) DspLogic.toneTiltDb(toneBassTreble) else 0f
        val bell = if (toneOn) DspLogic.vocalBellDb(toneInstrumentVocal) else 0f
        val rgInfo = if (replayGainMode != "off") replayGainInfo else null
        return DspLogic.combinedTotalGainDb(
            preampDb = preampDb,
            autoPreamp = autoPreamp,
            eqGainsDb = if (eqOn) bandGains else FloatArray(10),
            eqActive = eqOn,
            hearLeftDb = if (hearOn) hearingLeftBands else FloatArray(10),
            hearRightDb = if (hearOn) hearingRightBands else FloatArray(10),
            hearingActive = hearOn,
            toneTiltDb = tilt,
            toneBellDb = bell,
            toneActive = toneOn,
            mode = replayGainMode,
            info = rgInfo,
            rgPreampDb = replayGainPreampDb,
        )
    }
}

/**
 * Live DSP state shared between the UI, the playback service's audio processor,
 * and the route monitor. Writes publish immutable [DspSnapshot] instances via
 * `snapshot()` so audio processing is completely tear-free.
 */
object DspRuntime {

    private val lock = Any()

    @Volatile var effectsEnabled: Boolean = false
    @Volatile var eqEnabled: Boolean = false
    @Volatile var bandGains: FloatArray = FloatArray(10)
    @Volatile var preampDb: Float = 0f
    @Volatile var autoPreamp: Boolean = true
    @Volatile var bassBoostPct: Int = 0
    @Volatile var virtualizerPct: Int = 0
    @Volatile var crossfeedPct: Int = 0
    @Volatile var limiterEnabled: Boolean = false
    @Volatile var balance: Float = 0f
    @Volatile var replayGainMode: String = "off"
    @Volatile var replayGainPreampDb: Float = 0f

    @Volatile var hearingEnabled: Boolean = false
    @Volatile var hearingSource: String = ""
    @Volatile var hearingLeftBands: FloatArray = FloatArray(10)
    @Volatile var hearingRightBands: FloatArray = FloatArray(10)
    @Volatile var hearingLeftLifts: FloatArray = FloatArray(7)
    @Volatile var hearingRightLifts: FloatArray = FloatArray(7)
    @Volatile var hearingClearSoft: String = DspLogic.CLEAR_SOFT_NONE
    @Volatile var hearingStrengthPct: Int = 100
    @Volatile var hearingTestLeftLifts: FloatArray = FloatArray(7)
    @Volatile var hearingTestRightLifts: FloatArray = FloatArray(7)
    @Volatile var hearingTestTakenMs: Long = 0L
    @Volatile var toneBassTreble: Int = 0
    @Volatile var toneInstrumentVocal: Int = 0

    @Volatile private var _currentReplayGain: ReplayGainInfo? = null
    var currentReplayGain: ReplayGainInfo?
        get() = _currentReplayGain
        set(value) {
            synchronized(lock) {
                if (_currentReplayGain == value) return
                _currentReplayGain = value
                bumpLocked()
            }
        }

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision

    private val _route = MutableStateFlow(AudioRoutes.SPEAKER)
    val route: StateFlow<String> = _route

    private val _bitPerfectActive = MutableStateFlow(false)
    val bitPerfectActive: StateFlow<Boolean> = _bitPerfectActive

    @Volatile private var currentSnapshot = DspSnapshot()

    fun snapshot(): DspSnapshot = currentSnapshot

    val hasTestProfile: Boolean get() = hearingTestTakenMs > 0L
    val hasHearingProfile: Boolean get() = hearingSource.isNotEmpty()
    val dspBypassed: Boolean get() = _bitPerfectActive.value

    val equalizerCardActive: Boolean
        get() = DspLogic.equalizerCardActive(effectsEnabled, eqEnabled, dspBypassed)

    val toneActive: Boolean
        get() = DspLogic.toneLayerActive(
            effectsEnabled, dspBypassed, toneBassTreble, toneInstrumentVocal,
        )

    fun stageSettings(): Pair<Float, Boolean> =
        DspLogic.effectiveStageSettings(effectsEnabled, dspBypassed, balance, limiterEnabled)

    fun hearingGains(channel: Int): FloatArray =
        snapshot().hearingGains(channel).copyOf()

    fun setRoute(route: String) {
        synchronized(lock) {
            _route.value = route
            publishSnapshotLocked(_revision.value)
        }
    }

    fun setBitPerfectActive(active: Boolean) {
        synchronized(lock) {
            if (_bitPerfectActive.value == active) return
            _bitPerfectActive.value = active
            bumpLocked()
        }
    }

    private fun publishSnapshotLocked(rev: Int) {
        currentSnapshot = DspSnapshot(
            revision = rev,
            bypassed = _bitPerfectActive.value,
            effectsEnabled = effectsEnabled,
            eqEnabled = eqEnabled,
            bandGains = bandGains.copyOf(),
            preampDb = preampDb,
            autoPreamp = autoPreamp,
            limiterEnabled = limiterEnabled,
            balance = balance,
            replayGainMode = replayGainMode,
            replayGainPreampDb = replayGainPreampDb,
            replayGainInfo = _currentReplayGain,
            hearingEnabled = hearingEnabled,
            hasHearingProfile = hearingSource.isNotEmpty(),
            hearingLeftBands = hearingLeftBands.copyOf(),
            hearingRightBands = hearingRightBands.copyOf(),
            hearingStrengthPct = hearingStrengthPct,
            toneBassTreble = toneBassTreble,
            toneInstrumentVocal = toneInstrumentVocal,
        )
    }

    private fun bumpLocked() {
        val next = _revision.value + 1
        publishSnapshotLocked(next)
        _revision.value = next
    }

    fun bump() {
        synchronized(lock) { bumpLocked() }
    }

    fun applyHearingProfile(
        settings: SettingsStore,
        source: String,
        leftLifts: FloatArray,
        rightLifts: FloatArray,
        isTestResult: Boolean,
        strengthPct: Int = hearingStrengthPct,
    ) {
        synchronized(lock) {
            val strength = strengthPct.coerceIn(25, 100)
            hearingStrengthPct = strength
            hearingSource = source
            hearingLeftLifts = FloatArray(7) { i -> leftLifts.getOrElse(i) { 0f } }
            hearingRightLifts = FloatArray(7) { i -> rightLifts.getOrElse(i) { 0f } }
            hearingLeftBands =
                DspLogic.hearingProfileBandGains(hearingLeftLifts, hearingClearSoft, strength)
            hearingRightBands =
                DspLogic.hearingProfileBandGains(hearingRightLifts, hearingClearSoft, strength)
            hearingEnabled = true
            if (isTestResult) {
                hearingTestLeftLifts = hearingLeftLifts.copyOf()
                hearingTestRightLifts = hearingRightLifts.copyOf()
                hearingTestTakenMs = System.currentTimeMillis()
            }
        }
        persist(settings)
    }

    fun setHearingClearSoft(settings: SettingsStore, mode: String) {
        synchronized(lock) {
            hearingClearSoft = mode
            hearingLeftBands =
                DspLogic.hearingProfileBandGains(hearingLeftLifts, mode, hearingStrengthPct)
            hearingRightBands =
                DspLogic.hearingProfileBandGains(hearingRightLifts, mode, hearingStrengthPct)
        }
        persist(settings)
    }

    fun setHearingStrength(settings: SettingsStore, pct: Int) {
        synchronized(lock) {
            val strength = pct.coerceIn(25, 100)
            hearingStrengthPct = strength
            hearingLeftBands =
                DspLogic.hearingProfileBandGains(hearingLeftLifts, hearingClearSoft, strength)
            hearingRightBands =
                DspLogic.hearingProfileBandGains(hearingRightLifts, hearingClearSoft, strength)
        }
        persist(settings)
    }

    fun loadFrom(settings: SettingsStore) {
        if (!settings.bassStageMigratedV1118) {
            settings.eqBassBoost = 0
            settings.eqVirtualizer = 0
            settings.eqCrossfeed = 0
            settings.bassStageMigratedV1118 = true
            com.sonora.audio.data.DiagLog.log(
                "eq", "bass & stage removed in v1.1.18: controls zeroed",
            )
        }
        synchronized(lock) {
            eqEnabled = settings.eqEnabled
            effectsEnabled = settings.effectsEnabled(_route.value)
            bandGains = settings.eqBands()
            preampDb = settings.eqPreampDb
            autoPreamp = settings.eqAutoPreamp
            bassBoostPct = 0
            virtualizerPct = 0
            crossfeedPct = 0
            limiterEnabled = settings.eqLimiter
            balance = settings.eqBalance
            replayGainMode = settings.replayGainMode
            replayGainPreampDb = settings.replayGainPreampDb
            loadHearingLocked(settings, _route.value)
            bumpLocked()
        }
    }

    fun loadEffectsFrom(settings: SettingsStore, route: String) {
        synchronized(lock) {
            effectsEnabled = settings.effectsEnabled(route)
            bumpLocked()
        }
    }

    fun loadHearingFrom(settings: SettingsStore, route: String) {
        synchronized(lock) {
            loadHearingLocked(settings, route)
            bumpLocked()
        }
    }

    private fun loadHearingLocked(settings: SettingsStore, route: String) {
        val s = settings.hearingState(route)
        hearingEnabled = s.enabled
        hearingSource = s.source
        hearingClearSoft = s.clearSoft
        hearingStrengthPct = s.strengthPct.coerceIn(25, 100)
        hearingLeftLifts = FloatArray(7) { i -> s.leftLifts.getOrElse(i) { 0f } }
        hearingRightLifts = FloatArray(7) { i -> s.rightLifts.getOrElse(i) { 0f } }
        val hasLifts = hearingLeftLifts.any { it != 0f } || hearingRightLifts.any { it != 0f }
        if (hasLifts) {
            hearingLeftBands =
                DspLogic.hearingProfileBandGains(hearingLeftLifts, hearingClearSoft, hearingStrengthPct)
            hearingRightBands =
                DspLogic.hearingProfileBandGains(hearingRightLifts, hearingClearSoft, hearingStrengthPct)
        } else {
            hearingLeftBands = FloatArray(10) { i -> s.leftBands.getOrElse(i) { 0f } }
            hearingRightBands = FloatArray(10) { i -> s.rightBands.getOrElse(i) { 0f } }
        }
        hearingTestLeftLifts = FloatArray(7) { i -> s.testLeftLifts.getOrElse(i) { 0f } }
        hearingTestRightLifts = FloatArray(7) { i -> s.testRightLifts.getOrElse(i) { 0f } }
        hearingTestTakenMs = s.testTakenMs
        toneBassTreble = s.toneBassTreble
        toneInstrumentVocal = s.toneInstrumentVocal
    }

    fun hearingState(): com.sonora.audio.data.HearingProfileState = synchronized(lock) {
        com.sonora.audio.data.HearingProfileState(
            enabled = hearingEnabled,
            source = hearingSource,
            leftBands = hearingLeftBands.toList(),
            rightBands = hearingRightBands.toList(),
            leftLifts = hearingLeftLifts.toList(),
            rightLifts = hearingRightLifts.toList(),
            clearSoft = hearingClearSoft,
            testLeftLifts = hearingTestLeftLifts.toList(),
            testRightLifts = hearingTestRightLifts.toList(),
            testTakenMs = hearingTestTakenMs,
            toneBassTreble = toneBassTreble,
            toneInstrumentVocal = toneInstrumentVocal,
            strengthPct = hearingStrengthPct,
        )
    }

    fun applyPreset(preset: EqPreset, settings: SettingsStore) {
        val state = DspLogic.presetState(preset)
        synchronized(lock) {
            bandGains = state.bandGainsDb
            preampDb = state.preampDb
            bassBoostPct = state.bassBoost
            virtualizerPct = state.virtualizer
            bumpLocked()
        }
        settings.setEqBands(state.bandGainsDb)
        settings.eqPreampDb = state.preampDb
        settings.eqBassBoost = state.bassBoost
        settings.eqVirtualizer = state.virtualizer
        settings.eqPresetName = preset.name
    }

    fun persist(settings: SettingsStore) {
        val hs: com.sonora.audio.data.HearingProfileState
        val routeNow: String
        val gainsCopy: FloatArray
        synchronized(lock) {
            routeNow = _route.value
            gainsCopy = bandGains.copyOf()
            hs = hearingState()
            bumpLocked()
        }
        settings.eqEnabled = eqEnabled
        settings.setEffectsEnabled(routeNow, effectsEnabled)
        settings.setEqBands(gainsCopy)
        settings.eqPreampDb = preampDb
        settings.eqAutoPreamp = autoPreamp
        settings.eqBassBoost = bassBoostPct
        settings.eqVirtualizer = virtualizerPct
        settings.eqCrossfeed = crossfeedPct
        settings.eqLimiter = limiterEnabled
        settings.eqBalance = balance
        settings.replayGainMode = replayGainMode
        settings.replayGainPreampDb = replayGainPreampDb
        settings.saveHearingState(routeNow, hs)
    }

    fun totalGainDb(): Double = snapshot().totalGainDb()

    fun activeGains(): FloatArray = snapshot().activeGains().copyOf()
}
