package com.sonora.audio.ui

import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DspLogic
import com.sonora.audio.player.AudioRoutes
import com.sonora.audio.player.DspRuntime
import com.sonora.audio.player.HearingTonePlayer
import kotlin.math.roundToInt

/**
 * Calibrated Samsung Adapt Sound–style Adaptive Hearing test:
 *  - ISO-226 / IEC 60318-4 equal-loudness calibrated triple-pulse bursts
 *  - Modified Hughson–Westlake 2.5 dB bracketing + confirmation step
 *  - Automatic music pause during testing & resume on A/B preview
 *  - Speaker / low-volume guardrails via AudioManager
 *  - Rotation/recreation-safe state via rememberSaveable
 */
@Composable
fun HearingTestScreen(ui: SonoraUi, onBack: () -> Unit) {
    val settings = ui.settings
    val context = LocalContext.current
    val route by DspRuntime.route.collectAsState()
    val isPlaying by ui.controller.isPlaying.collectAsState()
    val tonePlayer = remember { HearingTonePlayer(context.applicationContext.cacheDir) }
    DisposableEffect(Unit) { onDispose { tonePlayer.release() } }

    val audioManager = remember {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    fun currentVolumePct(): Int {
        val am = audioManager ?: return 50
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        return (cur * 100f / max).roundToInt().coerceIn(0, 100)
    }

    var phase by rememberSaveable { mutableStateOf("intro") } // intro | testing | done
    var ear by rememberSaveable { mutableIntStateOf(0) } // 0 = left, 1 = right
    var freqIdx by rememberSaveable { mutableIntStateOf(0) }
    var stepHlDb by rememberSaveable { mutableFloatStateOf(DspLogic.HEARING_MIN_HL_DB) }
    var stepCoarseFound by rememberSaveable { mutableStateOf(false) }
    var stepAwaitingConfirm by rememberSaveable { mutableStateOf(false) }
    var beepPlaying by remember { mutableStateOf(false) }
    var beepNonce by rememberSaveable { mutableIntStateOf(0) }
    var wasPlayingBeforeTest by rememberSaveable { mutableStateOf(false) }

    var previewOn by rememberSaveable { mutableStateOf(true) }
    var clearSoftPreview by rememberSaveable { mutableStateOf(DspRuntime.hearingClearSoft) }
    var strengthPreviewPct by rememberSaveable { mutableIntStateOf(DspRuntime.hearingStrengthPct) }

    val pairCount = DspLogic.HEARING_TEST_FREQS.size
    var flatThresholds by rememberSaveable {
        mutableStateOf(FloatArray(pairCount * 2) { Float.NaN })
    }

    fun earThresholds(e: Int): FloatArray =
        FloatArray(pairCount) { i -> flatThresholds[e * pairCount + i] }

    fun setThreshold(e: Int, fIdx: Int, value: Float) {
        val next = flatThresholds.copyOf()
        next[e * pairCount + fIdx] = value
        flatThresholds = next
    }

    val totalPairs = 2 * pairCount
    val completedPairs = flatThresholds.count { !it.isNaN() }
    val progressPct = completedPairs * 100 / totalPairs
    val volumePct = currentVolumePct()
    val speakerActive = route == AudioRoutes.SPEAKER
    val volumeTooLow = volumePct < 20

    fun resetTestState() {
        flatThresholds = FloatArray(pairCount * 2) { Float.NaN }
        ear = 0
        freqIdx = 0
        stepHlDb = DspLogic.HEARING_MIN_HL_DB
        stepCoarseFound = false
        stepAwaitingConfirm = false
        beepNonce++
    }

    fun beginTesting() {
        wasPlayingBeforeTest = ui.controller.isPlaying.value
        if (wasPlayingBeforeTest) {
            ui.controller.togglePlayPause()
        }
        resetTestState()
        phase = "testing"
    }

    fun applyPreviewBands(leftArr: FloatArray, rightArr: FloatArray) {
        val leftLifts = DspLogic.hearingLifts(leftArr)
        val rightLifts = DspLogic.hearingLifts(rightArr)
        DspRuntime.hearingSource = DspLogic.HEARING_SOURCE_TEST
        DspRuntime.hearingLeftLifts = leftLifts
        DspRuntime.hearingRightLifts = rightLifts
        DspRuntime.hearingClearSoft = clearSoftPreview
        DspRuntime.hearingStrengthPct = strengthPreviewPct
        DspRuntime.hearingLeftBands =
            DspLogic.hearingProfileBandGains(leftLifts, clearSoftPreview, strengthPreviewPct)
        DspRuntime.hearingRightBands =
            DspLogic.hearingProfileBandGains(rightLifts, clearSoftPreview, strengthPreviewPct)
        DspRuntime.hearingEnabled = previewOn
        DspRuntime.bump()
    }

    fun finishPair(thresholdDb: Float) {
        setThreshold(ear, freqIdx, thresholdDb)
        stepHlDb = DspLogic.HEARING_MIN_HL_DB
        stepCoarseFound = false
        stepAwaitingConfirm = false
        when {
            freqIdx < pairCount - 1 -> freqIdx++
            ear == 0 -> {
                ear = 1
                freqIdx = 0
            }
            else -> {
                val updatedLeft = earThresholds(0)
                val updatedRight = earThresholds(1).also { it[freqIdx] = thresholdDb }
                previewOn = true
                applyPreviewBands(updatedLeft, updatedRight)
                if (wasPlayingBeforeTest && !ui.controller.isPlaying.value) {
                    ui.controller.togglePlayPause()
                }
                phase = "done"
                DiagLog.log(
                    "hearing",
                    "calibrated test complete: L=${DspLogic.hearingLifts(updatedLeft).joinToString()} " +
                        "R=${DspLogic.hearingLifts(updatedRight).joinToString()}",
                )
            }
        }
    }

    fun handleResponse(heard: Boolean) {
        tonePlayer.stop()
        beepPlaying = false
        val state = DspLogic.HearingStepState(
            hlDb = stepHlDb,
            coarseFound = stepCoarseFound,
            awaitingConfirm = stepAwaitingConfirm,
        )
        val (nextState, resolved) = DspLogic.hearingNextStep(state, heard)
        if (resolved != null) {
            finishPair(resolved)
        } else {
            stepHlDb = nextState.hlDb
            stepCoarseFound = nextState.coarseFound
            stepAwaitingConfirm = nextState.awaitingConfirm
            beepNonce++
        }
    }

    LaunchedEffect(phase, ear, freqIdx, stepHlDb, stepCoarseFound, stepAwaitingConfirm, beepNonce) {
        if (phase == "testing") {
            beepPlaying = true
            tonePlayer.playCalibrated(
                freqHz = DspLogic.HEARING_TEST_FREQS[freqIdx],
                ear = ear,
                hlDb = stepHlDb,
            ) {
                beepPlaying = false
            }
        }
    }

    fun discardAndBack() {
        tonePlayer.stop()
        if (phase == "done") {
            DspRuntime.loadHearingFrom(settings, DspRuntime.route.value)
            DspRuntime.bump()
        }
        onBack()
    }

    BackHandler(enabled = true) { discardAndBack() }

    Column(
        Modifier.fillMaxSize()
            .background(So.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { discardAndBack() }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = So.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "Adaptive Hearing Test",
                    color = So.Text,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    "ISO-226 Calibrated · ${AudioRoutes.label(route)}",
                    color = So.Muted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (phase == "testing") {
                Text(
                    "$progressPct%",
                    color = So.Accent,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }

        if (speakerActive || volumeTooLow) {
            Spacer(Modifier.height(6.dp))
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(So.SurfaceGlass)
                    .border(1.dp, So.Error.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (speakerActive) {
                    Text(
                        "Connect headphones for accurate left/right ear calibration.",
                        color = So.Error,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (volumeTooLow) {
                    Text(
                        "Media volume is low ($volumePct%). Raise volume near 50% before testing.",
                        color = So.Text,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        when (phase) {
            "intro" -> {
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(So.SurfaceGlass)
                        .border(1.dp, So.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        "Calibrated Sound Personalization",
                        color = So.Text,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Put your headphones on in a quiet room and set media volume around 50%.",
                        color = So.Text,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Each step plays 3 calibrated pulse tones in one ear at a time (125 Hz – 8 kHz). " +
                            "When you hear the pulses, Sonora automatically narrows to 2.5 dB precision and confirms your true threshold.",
                        color = So.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (isPlaying) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Playback will pause automatically during the test and resume for live preview.",
                            color = So.Accent,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = { beginTesting() },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = So.Accent,
                        contentColor = So.OnAccent,
                    ),
                ) {
                    Text(
                        if (speakerActive) "Test Anyway (Speaker)" else "Begin Calibrated Test",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            "testing" -> {
                LinearProgressIndicator(
                    progress = { progressPct / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    color = So.Accent,
                    trackColor = So.Elevated,
                )
                Spacer(Modifier.height(14.dp))
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(So.SurfaceGlass)
                        .border(1.dp, So.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(16.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${if (ear == 0) "Left" else "Right"} ear · ${completedPairs + 1} of $totalPairs",
                            color = So.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val stageBadge = when {
                            stepAwaitingConfirm -> "Confirming threshold"
                            stepCoarseFound -> "Fine ±2.5 dB step"
                            else -> "Coarse +5 dB step"
                        }
                        Text(
                            stageBadge,
                            color = So.Accent,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${hearingFreqLabel(DspLogic.HEARING_TEST_FREQS[freqIdx])} · ${stepHlDb.let { if (it == it.toInt().toFloat()) "${it.toInt()}" else "$it" }} dB HL",
                        color = So.Text,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    val displayLeft = displayBands(earThresholds(0), clearSoftPreview, strengthPreviewPct)
                    val displayRight = displayBands(earThresholds(1), clearSoftPreview, strengthPreviewPct)
                    HearingCurve(
                        leftGains = displayLeft,
                        rightGains = displayRight,
                        hasProfile = completedPairs > 0,
                        modifier = Modifier.fillMaxWidth().height(96.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text("— Left ear", color = So.Accent, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.size(12.dp))
                        Text("— Right ear", color = So.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(20.dp))
                val pulseColor by animateColorAsState(
                    targetValue = if (beepPlaying) So.Accent else So.Elevated,
                    animationSpec = tween(180),
                    label = "beepPulse",
                )
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(80.dp)
                            .clip(CircleShape)
                            .background(pulseColor)
                            .border(1.5.dp, if (beepPlaying) So.Accent else So.GlassBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (beepPlaying) "♪ ♪ ♪" else "·",
                            color = if (beepPlaying) So.OnAccent else So.Muted,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = { beepNonce++ },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Replay pulse tones", color = So.Accent) }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { handleResponse(heard = false) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Can't hear it", color = So.Text) }
                    Button(
                        onClick = { handleResponse(heard = true) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = So.Accent,
                            contentColor = So.OnAccent,
                        ),
                    ) { Text("I hear it", fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = { discardAndBack() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Cancel test", color = So.Error) }
            }

            else -> { // done
                Spacer(Modifier.height(10.dp))
                val leftRaw = earThresholds(0)
                val rightRaw = earThresholds(1)
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(So.SurfaceGlass)
                        .border(1.dp, So.GlassBorder, RoundedCornerShape(20.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        "Your calibrated hearing profile",
                        color = So.Text,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(10.dp))
                    HearingCurve(
                        leftGains = DspLogic.hearingProfileBandGains(
                            DspLogic.hearingLifts(leftRaw), clearSoftPreview, strengthPreviewPct,
                        ),
                        rightGains = DspLogic.hearingProfileBandGains(
                            DspLogic.hearingLifts(rightRaw), clearSoftPreview, strengthPreviewPct,
                        ),
                        hasProfile = true,
                        modifier = Modifier.fillMaxWidth().height(98.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        Text("— Left ear", color = So.Accent, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.size(12.dp))
                        Text("— Right ear", color = So.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Live A/B Preview", color = So.Text, style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Toggle between Personalized and Original while listening.",
                        color = So.Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = previewOn,
                            onClick = {
                                previewOn = true
                                applyPreviewBands(leftRaw, rightRaw)
                            },
                            label = { Text("Personalized") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                        FilterChip(
                            selected = !previewOn,
                            onClick = {
                                previewOn = false
                                applyPreviewBands(leftRaw, rightRaw)
                            },
                            label = { Text("Original") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Compensation Strength", color = So.Text, style = MaterialTheme.typography.labelMedium)
                        Text("$strengthPreviewPct%", color = So.Accent, style = MaterialTheme.typography.labelMedium)
                    }
                    Slider(
                        value = strengthPreviewPct.toFloat(),
                        onValueChange = { v ->
                            strengthPreviewPct = v.roundToInt().coerceIn(25, 100)
                            applyPreviewBands(leftRaw, rightRaw)
                        },
                        valueRange = 25f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = So.Accent,
                            activeTrackColor = So.Accent,
                            inactiveTrackColor = So.Border,
                        ),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            DspLogic.CLEAR_SOFT_NONE to "Balanced",
                            DspLogic.CLEAR_SOFT_CLEAR to "Clear+",
                            DspLogic.CLEAR_SOFT_SOFT to "Soft",
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = clearSoftPreview == mode,
                                onClick = {
                                    clearSoftPreview = mode
                                    applyPreviewBands(leftRaw, rightRaw)
                                },
                                label = { Text(label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                                ),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        DspRuntime.hearingClearSoft = clearSoftPreview
                        DspRuntime.applyHearingProfile(
                            settings = settings,
                            source = DspLogic.HEARING_SOURCE_TEST,
                            leftLifts = DspLogic.hearingLifts(leftRaw),
                            rightLifts = DspLogic.hearingLifts(rightRaw),
                            isTestResult = true,
                            strengthPct = strengthPreviewPct,
                        )
                        DiagLog.log("hearing", "calibrated profile saved ($strengthPreviewPct%, $clearSoftPreview)")
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = So.Accent, contentColor = So.OnAccent,
                    ),
                ) { Text("Save Calibrated Profile", fontWeight = FontWeight.Bold) }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        onClick = { beginTesting() },
                        modifier = Modifier.weight(1f),
                    ) { Text("Retake", color = So.Accent) }
                    TextButton(
                        onClick = { discardAndBack() },
                        modifier = Modifier.weight(1f),
                    ) { Text("Discard", color = So.Error) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun displayBands(thresholds: FloatArray, clearSoft: String, strengthPct: Int): FloatArray {
    val measured = thresholds.filter { !it.isNaN() }
    if (measured.isEmpty()) return FloatArray(10)
    val best = measured.min()
    val filled = FloatArray(thresholds.size) { i ->
        if (thresholds[i].isNaN()) best else thresholds[i]
    }
    return DspLogic.hearingProfileBandGains(DspLogic.hearingLifts(filled), clearSoft, strengthPct)
}

private fun hearingFreqLabel(freqHz: Int): String =
    if (freqHz >= 1000) "${freqHz / 1000} kHz" else "$freqHz Hz"
