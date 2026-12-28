package com.sonora.audio.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.EqPreset
import com.sonora.audio.player.AudioRoutes
import com.sonora.audio.player.DspRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val CURVE_FREQS_64 = DoubleArray(64) { i ->
    20.0 * Math.pow(1000.0, i.toDouble() / 63.0)
}

@Composable
fun EqualizerScreen(ui: SonoraUi, onBack: () -> Unit, onOpenHearingTest: () -> Unit) {
    val settings = ui.settings
    val context = LocalContext.current
    val haptic = rememberProHaptic()
    val ioScope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var presetsVersion by remember { mutableIntStateOf(0) }
    val route by DspRuntime.route.collectAsState()
    val bitPerfect by DspRuntime.bitPerfectActive.collectAsState()
    var saveName by remember { mutableStateOf("") }
    var importMsg by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    fun live() { DspRuntime.bump(); refresh++ }
    fun persist() { DspRuntime.persist(settings); refresh++ }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            ioScope.launch {
                val msg = withContext(Dispatchers.IO) {
                    val text = try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    } catch (_: Throwable) { null }
                    val profile = text?.let { DspLogic.parseAutoEq(it) }
                    profile
                }
                if (msg != null && msg.filtersParsed > 0) {
                    DspRuntime.bandGains = msg.bandGainsDb
                    DspRuntime.preampDb = msg.preampDb.toFloat().coerceIn(-12f, 12f)
                    DspRuntime.eqEnabled = true
                    DspRuntime.effectsEnabled = true
                    settings.eqPresetName = "AutoEq import"
                    persist()
                    importMsg = "Imported ${msg.filtersParsed} filter(s), preamp ${msg.preampDb} dB"
                    DiagLog.log("eq", importMsg!!)
                } else {
                    importMsg = "No EQ filters found in that file"
                }
            }
        }
    }

    val customPresets by produceState(initialValue = emptyList(), presetsVersion) {
        value = withContext(Dispatchers.IO) { ui.store.customEqPresets() }
    }
    val allPresets = DspLogic.BUILT_IN_PRESETS + customPresets

    AmbientGlowBackdrop(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = So.Text)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        "Equalizer",
                        color = So.Text,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
                GlassPill(selected = true) {
                    Text(
                        AudioRoutes.label(route),
                        color = So.OnAccent,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = DspRuntime.effectsEnabled,
                    onCheckedChange = {
                        haptic(HapticFeedbackType.LongPress)
                        DspRuntime.effectsEnabled = it
                        persist()
                    },
                    colors = SwitchDefaults.colors(checkedThumbColor = So.OnAccent, checkedTrackColor = So.Accent),
                    modifier = Modifier.semantics { contentDescription = "Overall equalizer effects" },
                )
            }

            if (!DspRuntime.effectsEnabled) {
                GlassSurface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        "All equalizer effects are off for ${AudioRoutes.label(route)}.",
                        color = So.Muted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (bitPerfect) {
                GlassSurface(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    accentTint = true,
                ) {
                    Text(
                        "BIT-PERFECT active — USB DAC direct profile active; EQ and ReplayGain bypassed.",
                        color = So.Accent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // ---------- Card 1: Sound Tuner ----------
            EqCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Sound Tuner", color = So.Text, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    Text(
                        "Preset · ${settings.eqPresetName}", color = So.Accent,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = DspRuntime.eqEnabled,
                        onCheckedChange = {
                            haptic(HapticFeedbackType.LongPress)
                            DspRuntime.eqEnabled = it
                            if (it) DspRuntime.effectsEnabled = true
                            persist()
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = So.OnAccent, checkedTrackColor = So.Accent),
                        modifier = Modifier.semantics { contentDescription = "Sound tuner" },
                    )
                }
                Spacer(Modifier.height(6.dp))
                EqCurve(
                    gains = DspRuntime.bandGains,
                    enabled = DspRuntime.effectsEnabled && DspRuntime.eqEnabled,
                    modifier = Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(12.dp)),
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DspLogic.TUNER_PROFILES.forEach { (name, gains) ->
                        FilterChip(
                            selected = settings.tunerProfile == name,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                settings.tunerProfile = name
                                DspRuntime.bandGains = DspLogic.tunerCurve(
                                    gains, settings.tunerIntensity,
                                    settings.tunerBassDb, settings.tunerMidDb, settings.tunerTrebleDb,
                                )
                                DspRuntime.eqEnabled = true
                                DspRuntime.effectsEnabled = true
                                settings.eqPresetName = name
                                persist()
                            },
                            label = { Text(name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                }
                Text(
                    "Intensity: ${(settings.tunerIntensity * 100).toInt()}%",
                    color = So.Text, modifier = Modifier.padding(top = 4.dp),
                )
                Slider(
                    value = settings.tunerIntensity,
                    onValueChange = {
                        settings.tunerIntensity = it
                        val gains = DspLogic.TUNER_PROFILES
                            .firstOrNull { p -> p.first == settings.tunerProfile }?.second ?: FloatArray(10)
                        DspRuntime.bandGains = DspLogic.tunerCurve(
                            gains, it, settings.tunerBassDb, settings.tunerMidDb, settings.tunerTrebleDb,
                        )
                        live()
                    },
                    onValueChangeFinished = { persist() },
                    valueRange = 0f..1f,
                    enabled = DspRuntime.effectsEnabled && DspRuntime.eqEnabled,
                    colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                )
                listOf(
                    Triple("Bass", settings.tunerBassDb) { v: Float -> settings.tunerBassDb = v },
                    Triple("Mid", settings.tunerMidDb) { v: Float -> settings.tunerMidDb = v },
                    Triple("Treble", settings.tunerTrebleDb) { v: Float -> settings.tunerTrebleDb = v },
                ).forEach { (label, value, set) ->
                    Text("$label: ${formatDb(value)} dB", color = So.Text)
                    Slider(
                        value = value,
                        onValueChange = {
                            set(it)
                            val gains = DspLogic.TUNER_PROFILES
                                .firstOrNull { p -> p.first == settings.tunerProfile }?.second ?: FloatArray(10)
                            DspRuntime.bandGains = DspLogic.tunerCurve(
                                gains, settings.tunerIntensity,
                                settings.tunerBassDb, settings.tunerMidDb, settings.tunerTrebleDb,
                            )
                            live()
                        },
                        onValueChangeFinished = { persist() },
                        valueRange = -6f..6f,
                        enabled = DspRuntime.effectsEnabled && DspRuntime.eqEnabled,
                        colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                    )
                }
                Text(
                    "Fine bands", color = So.Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DspLogic.BAND_FREQS.forEachIndexed { i, freq ->
                        VerticalBandSlider(
                            modifier = Modifier.weight(1f),
                            freqLabel = if (freq >= 1000) "${freq / 1000}K" else "$freq",
                            gainDb = DspRuntime.bandGains[i],
                            enabled = DspRuntime.effectsEnabled && DspRuntime.eqEnabled,
                            onChange = { v ->
                                DspRuntime.bandGains[i] = v
                                settings.eqPresetName = "Custom"
                                live()
                            },
                            onChangeEnd = { persist() },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    allPresets.forEach { preset ->
                        FilterChip(
                            selected = settings.eqPresetName == preset.name,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                DspRuntime.applyPreset(preset, settings)
                                DspRuntime.eqEnabled = true
                                DspRuntime.effectsEnabled = true
                                settings.eqEnabled = true
                                persist()
                            },
                            label = { Text(preset.name) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = saveName, onValueChange = { saveName = it },
                        placeholder = {
                            Text(
                                "Preset name", maxLines = 1, softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        val trimmed = saveName.trim()
                        if (trimmed.isNotEmpty()) {
                            val newPreset = EqPreset(
                                name = trimmed,
                                bandGainsDb = DspRuntime.bandGains.toList(),
                                preampDb = DspRuntime.preampDb,
                                bassBoost = DspRuntime.bassBoostPct,
                                virtualizer = DspRuntime.virtualizerPct,
                            )
                            saveName = ""
                            settings.eqPresetName = trimmed
                            ioScope.launch {
                                withContext(Dispatchers.IO) { ui.store.saveCustomEqPreset(newPreset) }
                                presetsVersion++
                            }
                            persist()
                        }
                    }) { Text("Save", color = So.Accent) }
                }
                val selectedCustom = customPresets.firstOrNull { it.name == settings.eqPresetName }
                if (selectedCustom != null) {
                    TextButton(onClick = {
                        val targetId = selectedCustom.id
                        settings.eqPresetName = "Flat"
                        ioScope.launch {
                            withContext(Dispatchers.IO) { ui.store.deleteCustomEqPreset(targetId) }
                            presetsVersion++
                        }
                        persist()
                    }) { Text("Delete preset '${selectedCustom.name}'", color = So.Error) }
                }
                val autoPre = DspLogic.autoPreampDb(DspRuntime.bandGains)
                Text(
                    "Preamp: ${formatDb(DspRuntime.preampDb)} dB" +
                        if (DspRuntime.autoPreamp) " (auto-headroom ${formatDb(autoPre.toFloat())} dB)" else "",
                    color = So.Text, modifier = Modifier.padding(top = 8.dp),
                )
                Slider(
                    value = DspRuntime.preampDb,
                    onValueChange = {
                        DspRuntime.preampDb = it
                        settings.eqPresetName = "Custom"
                        live()
                    },
                    onValueChangeFinished = { persist() },
                    valueRange = -12f..12f,
                    enabled = DspRuntime.effectsEnabled && DspRuntime.eqEnabled,
                    colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                )
            }

            // ---------- Card 2: Adaptive Hearing ----------
            EqCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Adaptive Hearing", color = So.Text, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    if (DspRuntime.hasHearingProfile) {
                        Text(
                            hearingSourceLabel(),
                            color = So.Accent, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text(
                    "ISO-226 calibrated hearing compensation per ear", color = So.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(6.dp))
                HearingCurve(
                    leftGains = DspRuntime.hearingLeftBands,
                    rightGains = DspRuntime.hearingRightBands,
                    hasProfile = DspRuntime.hasHearingProfile,
                    modifier = Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(12.dp)),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("— Left ear", color = So.Accent, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(12.dp))
                    Text("— Right ear", color = So.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.weight(1f))
                    if (DspRuntime.hasTestProfile) {
                        Text(
                            "Test · " + java.text.SimpleDateFormat(
                                "d MMM", java.util.Locale.US,
                            ).format(java.util.Date(DspRuntime.hearingTestTakenMs)),
                            color = So.Muted, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (!DspRuntime.hasHearingProfile) {
                    Text(
                        "Take the 1-minute test, or pick an age preset — the profile corrects each ear separately.",
                        color = So.Muted, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                ToggleRow(
                    title = "Personal profile",
                    subtitle = when {
                        !DspRuntime.effectsEnabled -> "Saved — overall effects off"
                        DspRuntime.hearingEnabled -> "Personalized — ${DspRuntime.hearingStrengthPct}% compensation"
                        else -> "Original — profile off"
                    },
                    checked = DspRuntime.hearingEnabled,
                    onCheckedChange = {
                        haptic(HapticFeedbackType.LongPress)
                        DspRuntime.hearingEnabled = it
                        persist()
                    },
                )
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (DspRuntime.hasTestProfile) {
                        FilterChip(
                            selected = DspRuntime.hearingSource == DspLogic.HEARING_SOURCE_TEST,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                DspRuntime.applyHearingProfile(
                                    settings, DspLogic.HEARING_SOURCE_TEST,
                                    DspRuntime.hearingTestLeftLifts,
                                    DspRuntime.hearingTestRightLifts,
                                    isTestResult = false,
                                )
                                live()
                            },
                            label = { Text("My test") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                    listOf(
                        DspLogic.HEARING_SOURCE_UNDER30 to "Under 30",
                        DspLogic.HEARING_SOURCE_AGE3060 to "30 to 60",
                        DspLogic.HEARING_SOURCE_OVER60 to "Over 60",
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = DspRuntime.hearingSource == key,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                val lifts = DspLogic.agePresetLifts(key)
                                DspRuntime.applyHearingProfile(
                                    settings, key, lifts, lifts, isTestResult = false,
                                )
                                live()
                            },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                }
                if (DspRuntime.hasHearingProfile) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Compensation strength", color = So.Text, style = MaterialTheme.typography.bodyMedium)
                        Text("${DspRuntime.hearingStrengthPct}%", color = So.Accent, style = MaterialTheme.typography.bodyMedium)
                    }
                    Slider(
                        value = DspRuntime.hearingStrengthPct.toFloat(),
                        onValueChange = { v ->
                            DspRuntime.setHearingStrength(settings, v.roundToInt())
                            refresh++
                        },
                        valueRange = 25f..100f,
                        colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Sound preference", color = So.Text,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.weight(1f))
                    listOf(
                        DspLogic.CLEAR_SOFT_CLEAR to "Clear",
                        DspLogic.CLEAR_SOFT_SOFT to "Soft",
                    ).forEach { (key, label) ->
                        FilterChip(
                            selected = DspRuntime.hearingClearSoft == key,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                DspRuntime.setHearingClearSoft(
                                    settings,
                                    if (DspRuntime.hearingClearSoft == key) {
                                        DspLogic.CLEAR_SOFT_NONE
                                    } else {
                                        key
                                    },
                                )
                                live()
                            },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
                            ),
                        )
                    }
                }
                Button(
                    onClick = onOpenHearingTest,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = So.Accent, contentColor = So.OnAccent,
                    ),
                ) {
                    Text(
                        if (DspRuntime.hasTestProfile) "Retake Hearing Test" else "Start Hearing Test",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // ---------- Card 3: Tone ----------
            EqCard {
                CardTitle("Tone")
                BalanceDial(
                    negativeLabel = "Bass", positiveLabel = "Treble",
                    value = DspRuntime.toneBassTreble,
                    onChange = { DspRuntime.toneBassTreble = it; live() },
                    onChangeEnd = { persist() },
                )
                BalanceDial(
                    negativeLabel = "Instrument", positiveLabel = "Vocal",
                    value = DspRuntime.toneInstrumentVocal,
                    onChange = { DspRuntime.toneInstrumentVocal = it; live() },
                    onChangeEnd = { persist() },
                )
            }

            // ---------- Card 4: Protection ----------
            EqCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Protection", color = So.Text, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    val snap = DspRuntime.snapshot()
                    val eqPeak = if (snap.equalizerCardActive) {
                        (snap.bandGains.maxOrNull() ?: 0f).coerceAtLeast(0f)
                    } else 0f
                    val hearPeak = if (snap.hearingActive) {
                        maxOf(
                            snap.hearingLeftBands.maxOrNull() ?: 0f,
                            snap.hearingRightBands.maxOrNull() ?: 0f,
                        ).coerceAtLeast(0f)
                    } else 0f
                    val tonePeak = if (snap.toneActive) {
                        kotlin.math.abs(DspLogic.toneTiltDb(snap.toneBassTreble)) +
                            DspLogic.vocalBellDb(snap.toneInstrumentVocal).coerceAtLeast(0f)
                    } else 0f
                    val peakSum = eqPeak + hearPeak + tonePeak
                    val netGain = snap.totalGainDb().toFloat() + peakSum
                    val headroom = -netGain
                    Text(
                        "Headroom ${formatDb1(headroom)} dB", color = So.Accent,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Spacer(Modifier.height(4.dp))
                ToggleRow(
                    title = "Limiter", subtitle = "Anti-clip · ceiling −1.0 dB",
                    checked = DspRuntime.limiterEnabled,
                    onCheckedChange = {
                        haptic(HapticFeedbackType.LongPress)
                        DspRuntime.limiterEnabled = it
                        persist()
                    },
                )
                ToggleRow(
                    title = "Auto-preamp", subtitle = "Compensates EQ, Hearing & Tone peaks",
                    checked = DspRuntime.autoPreamp,
                    onCheckedChange = {
                        haptic(HapticFeedbackType.LongPress)
                        DspRuntime.autoPreamp = it
                        persist()
                    },
                )
                Text(
                    "Combined headroom across EQ, Adaptive Hearing, and Tone stages.",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            // ---------- Card 5: Output ----------
            EqCard {
                CardTitle("Output")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Balance", color = So.Text)
                        Text(
                            "Left / right channel", color = So.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        balanceLabel(DspRuntime.balance), color = So.Accent,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Slider(
                    value = DspRuntime.balance,
                    onValueChange = { DspRuntime.balance = it; live() },
                    onValueChangeFinished = { persist() },
                    valueRange = -1f..1f,
                    colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("AutoEq profile", color = So.Text)
                        Text(
                            "Correction for your headphones", color = So.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    GlassPill {
                        Text(
                            if (settings.eqPresetName == "AutoEq import") "Imported profile" else "None",
                            color = So.Text,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                TextButton(onClick = { importLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) }) {
                    Text("Import AutoEq (.txt)", color = So.Accent)
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Per-output preset", color = So.Text)
                        Text(
                            "This EQ applies to", color = So.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val assigned = settings.routePresetName(route)
                    GlassPill {
                        Text(
                            "${AudioRoutes.label(route)} · ${assigned.ifBlank { "—" }}",
                            color = So.Text,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                TextButton(onClick = {
                    settings.setRoutePresetName(route, settings.eqPresetName)
                    importMsg = "'${settings.eqPresetName}' will auto-apply on ${AudioRoutes.label(route)} output"
                    refresh++
                }) { Text("Use current preset for this output", color = So.Accent) }
            }

            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = { confirmReset = true }) { Text("Reset all", color = So.Error) }
            }
            importMsg?.let {
                Text(it, color = So.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height((refresh % 2).dp + 16.dp))
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = So.SurfaceGlassStrong,
            titleContentColor = So.Text,
            textContentColor = So.Muted,
            title = { Text("Reset Equalizer & Tone?", fontWeight = FontWeight.Bold) },
            text = { Text("Resets EQ bands, Sound Tuner, Tone dials, and balance for this profile while keeping limiter & auto-preamp protection active.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    haptic(HapticFeedbackType.LongPress)
                    DspRuntime.applyPreset(DspLogic.BUILT_IN_PRESETS.first(), settings)
                    DspRuntime.preampDb = 0f
                    DspRuntime.balance = 0f
                    DspRuntime.limiterEnabled = true
                    DspRuntime.autoPreamp = true
                    DspRuntime.toneBassTreble = 0
                    DspRuntime.toneInstrumentVocal = 0
                    settings.tunerProfile = "Flat"
                    settings.tunerIntensity = 1f
                    settings.tunerBassDb = 0f
                    settings.tunerMidDb = 0f
                    settings.tunerTrebleDb = 0f
                    persist()
                }) { Text("Reset", color = So.Error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("Cancel", color = So.Text) }
            },
        )
    }
}

@Composable
private fun EqCard(content: @Composable ColumnScope.() -> Unit) {
    GlassSectionCard(
        modifier = Modifier.padding(vertical = 6.dp),
        contentPadding = 16.dp,
        content = content,
    )
}

@Composable
private fun CardTitle(text: String) {
    Text(
        text, color = So.Text, fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = So.Text)
            Text(subtitle, color = So.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked, onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = So.OnAccent, checkedTrackColor = So.Accent),
        )
    }
}

private fun hearingSourceLabel(): String = when (DspRuntime.hearingSource) {
    DspLogic.HEARING_SOURCE_TEST -> "My test"
    DspLogic.HEARING_SOURCE_UNDER30 -> "Under 30"
    DspLogic.HEARING_SOURCE_AGE3060 -> "30 to 60"
    DspLogic.HEARING_SOURCE_OVER60 -> "Over 60"
    else -> ""
}

@Composable
private fun BalanceDial(
    negativeLabel: String,
    positiveLabel: String,
    value: Int,
    onChange: (Int) -> Unit,
    onChangeEnd: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(negativeLabel, color = So.Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.weight(1f))
        Text(
            DspLogic.toneValueLabel(value, negativeLabel, positiveLabel),
            color = So.Accent, style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.weight(1f))
        Text(positiveLabel, color = So.Muted, style = MaterialTheme.typography.bodyMedium)
    }
    Slider(
        value = value.toFloat(),
        onValueChange = { onChange((it / 5f).roundToInt() * 5) },
        onValueChangeFinished = onChangeEnd,
        valueRange = -50f..50f,
        steps = 19,
        colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
    )
}

@Composable
fun HearingCurve(
    leftGains: FloatArray,
    rightGains: FloatArray,
    hasProfile: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = So.Accent
    val muted = So.Muted
    val border = So.Border
    val leftSnap = remember(leftGains, leftGains.contentHashCode()) { leftGains.copyOf() }
    val rightSnap = remember(rightGains, rightGains.contentHashCode()) { rightGains.copyOf() }
    val leftDb = remember(leftSnap, hasProfile) {
        if (hasProfile) DspLogic.responseCurveDb(leftSnap, 48000, CURVE_FREQS_64) else DoubleArray(64)
    }
    val rightDb = remember(rightSnap, hasProfile) {
        if (hasProfile) DspLogic.responseCurveDb(rightSnap, 48000, CURVE_FREQS_64) else DoubleArray(64)
    }
    Canvas(modifier.background(So.Background.copy(alpha = 0.35f))) {
        val w = size.width
        val h = size.height
        val zeroY = h * 0.85f
        fun yFor(db: Double): Float =
            (zeroY - (db / 12.0).toFloat() * (h * 0.75f)).coerceIn(0f, h)
        drawLine(
            color = border, start = Offset(0f, zeroY), end = Offset(w, zeroY),
            strokeWidth = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
        )
        fun drawDbCurve(db: DoubleArray, color: Color) {
            val line = Path()
            for (i in db.indices) {
                val x = (i.toFloat() / (db.size - 1)) * w
                val y = yFor(db[i])
                if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
            }
            drawPath(line, color = color, style = Stroke(width = 2.5f))
        }
        if (hasProfile) {
            drawDbCurve(rightDb, muted)
            drawDbCurve(leftDb, accent)
        } else {
            drawDbCurve(rightDb, muted)
        }
    }
}

@Composable
private fun EqCurve(gains: FloatArray, enabled: Boolean, modifier: Modifier = Modifier) {
    val accent = So.Accent
    val muted = So.Muted
    val border = So.Border
    val curveColor = if (enabled) accent else muted
    val snapshot = remember(gains, gains.contentHashCode()) { gains.copyOf() }
    val db = remember(snapshot) {
        DspLogic.responseCurveDb(snapshot, 48000, CURVE_FREQS_64)
    }
    Canvas(modifier.background(So.Background.copy(alpha = 0.35f))) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        fun yFor(v: Double): Float = midY - (v / 12.0).toFloat() * (h / 2f)
        drawLine(
            color = border, start = Offset(0f, midY), end = Offset(w, midY),
            strokeWidth = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)),
        )
        val line = Path()
        val fill = Path()
        for (i in db.indices) {
            val x = (i.toFloat() / (db.size - 1)) * w
            val y = yFor(db[i]).coerceIn(0f, h)
            if (i == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(w, h)
        fill.lineTo(0f, h)
        fill.close()
        drawPath(fill, color = curveColor.copy(alpha = 0.16f))
        drawPath(line, color = curveColor, style = Stroke(width = 2.5f))
    }
}

private fun formatDb(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)

private fun formatDb1(v: Float): String = "%.1f".format(v)

private fun balanceLabel(balance: Float): String {
    val pct = kotlin.math.round(balance * 100).toInt()
    return when {
        pct == 0 -> "C"
        pct < 0 -> "L${-pct}"
        else -> "R$pct"
    }
}

@Composable
private fun VerticalBandSlider(
    modifier: Modifier = Modifier,
    freqLabel: String,
    gainDb: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onChangeEnd: () -> Unit,
) {
    val heightDp = 148
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            (if (gainDb > 0) "+" else "") + formatDb(gainDb),
            color = if (enabled) So.Text else So.Muted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
        Box(
            Modifier.fillMaxWidth().height(heightDp.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { offset ->
                            val frac = (offset.y / size.height).coerceIn(0f, 1f)
                            onChange(DspLogic.bandSliderGainDb(frac))
                        },
                        onDrag = { change, _ ->
                            val frac = (change.position.y / size.height).coerceIn(0f, 1f)
                            onChange(DspLogic.bandSliderGainDb(frac))
                        },
                        onDragEnd = { onChangeEnd() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.width(22.dp).height(heightDp.dp)
                    .clip(RoundedCornerShape(11.dp)).background(So.Elevated),
            )
            Box(Modifier.width(26.dp).height(1.dp).background(So.Border).align(Alignment.Center))
            val frac = (gainDb / 24f).coerceIn(-0.5f, 0.5f)
            val fillDp = kotlin.math.abs(frac) * heightDp
            if (fillDp > 0.5f) {
                Box(
                    Modifier.width(22.dp).height(fillDp.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (enabled) So.Accent.copy(alpha = 0.58f) else So.Muted)
                        .align(Alignment.Center)
                        .offset(y = if (frac >= 0) (-fillDp / 2).dp else (fillDp / 2).dp),
                )
            }
            Box(
                Modifier.size(20.dp)
                    .clip(CircleShape)
                    .background(if (enabled) So.Text else So.Muted)
                    .border(2.5.dp, if (enabled) So.Accent else So.Border, CircleShape)
                    .align(Alignment.Center)
                    .offset(y = (-frac * heightDp).dp),
            )
        }
        Text(freqLabel, color = So.Muted, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}
