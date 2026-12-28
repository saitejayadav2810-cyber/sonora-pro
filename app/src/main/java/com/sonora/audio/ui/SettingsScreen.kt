package com.sonora.audio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sonora.audio.BuildConstants
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.BackupLogic
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.EqPreset
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import com.sonora.audio.player.DspRuntime
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    ui: SonoraUi,
    onThemeChanged: () -> Unit,
    onLibraryChanged: () -> Unit,
    onOpenEqualizer: () -> Unit = {},
    onBitPerfectChanged: () -> Unit = {},
    resetToken: Int = 0,
) {
    val settings = ui.settings
    val context = LocalContext.current
    val haptic = rememberProHaptic()
    var refresh by remember { mutableIntStateOf(0) }
    fun bump() { refresh++; ui.onChanged() }
    var backupMsg by remember { mutableStateOf<String?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) }

    val ioScope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) {
            ioScope.launch {
                val msg = withContext(Dispatchers.IO) {
                    val data = BackupLogic.BackupData(
                        playlists = ui.store.playlists().map { p ->
                            BackupLogic.BackupPlaylist(p.name, ui.store.playlistTrackIds(p.id))
                        },
                        favoriteIds = ui.store.favoriteIds().toList(),
                        eqPresets = ui.store.customEqPresets(),
                        currentEq = EqPreset(
                            name = settings.eqPresetName,
                            bandGainsDb = DspRuntime.bandGains.toList(),
                            preampDb = DspRuntime.preampDb,
                            bassBoost = DspRuntime.bassBoostPct,
                            virtualizer = DspRuntime.virtualizerPct,
                        ),
                    )
                    val ok = try {
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(BackupLogic.buildBackup(data).toByteArray(Charsets.UTF_8))
                        }
                        true
                    } catch (_: Throwable) { false }
                    if (ok) "Backup exported" else "Export failed"
                }
                backupMsg = msg
                DiagLog.log("backup", msg)
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            ioScope.launch {
                val msg = withContext(Dispatchers.IO) {
                    val text = try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    } catch (_: Throwable) { null }
                    val data = text?.let { BackupLogic.parseBackup(it) }
                    if (data == null) {
                        "That file is not a Sonora Pro or Sonora backup"
                    } else {
                        val existingNames = ui.store.playlists().map { it.name.lowercase() }.toMutableSet()
                        var addedPlaylists = 0
                        data.playlists.forEach { p ->
                            if (p.name.lowercase() !in existingNames) {
                                val id = ui.store.createPlaylist(p.name)
                                p.trackIds.forEach { tid ->
                                    ui.resolve(listOf(tid)).firstOrNull()?.let { ui.store.addToPlaylist(id, it) }
                                        ?: ui.store.trackPayload(tid)?.let { ui.store.addToPlaylist(id, it) }
                                }
                                existingNames += p.name.lowercase()
                                addedPlaylists++
                            }
                        }
                        data.favoriteIds.forEach { ui.store.setFavoriteById(it, true) }
                        data.eqPresets.forEach { ui.store.saveCustomEqPreset(it) }
                        data.currentEq?.let { DspRuntime.applyPreset(it, settings) }
                        "Imported: $addedPlaylists playlist(s), ${data.favoriteIds.size} favorite(s), " +
                            "${data.eqPresets.size} EQ preset(s)"
                    }
                }
                backupMsg = msg
                DiagLog.log("backup", msg)
                bump()
            }
        }
    }
    val autoEqLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            ioScope.launch {
                val msg = withContext(Dispatchers.IO) {
                    val text = try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    } catch (_: Throwable) { null }
                    val profile = text?.let { DspLogic.parseAutoEq(it) }
                    if (profile != null && profile.filtersParsed > 0) {
                        DspRuntime.bandGains = profile.bandGainsDb
                        DspRuntime.preampDb = profile.preampDb.toFloat().coerceIn(-12f, 12f)
                        DspRuntime.eqEnabled = true
                        DspRuntime.effectsEnabled = true
                        settings.eqPresetName = "AutoEq import"
                        DspRuntime.persist(settings)
                        "AutoEq imported: ${profile.filtersParsed} filter(s)"
                    } else {
                        "No EQ filters found in that file"
                    }
                }
                backupMsg = msg
                bump()
            }
        }
    }

    var section by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = section != null) { section = null }

    var lastResetSeen by rememberSaveable { mutableIntStateOf(resetToken) }
    LaunchedEffect(resetToken) {
        if (resetToken > lastResetSeen) {
            lastResetSeen = resetToken
            section = null
            showLog = false
            showLicenses = false
            confirmAction = null
        }
    }

    var badgeCfg by remember { mutableStateOf(settings.badgeConfig()) }
    fun updateBadge(c: SonoraLogic.BadgeConfig) {
        settings.saveBadgeConfig(c)
        badgeCfg = c
        bump()
    }

    val headings = listOf(
        Triple("appearance", "Appearance & Glass UI", "Theme, glass finish, accent, layout, haptics"),
        Triple("namebadge", "Name Badge", "Home header name — font, colour, glow, animation"),
        Triple("audio", "Playback & Audio", "Float output, ReplayGain, gapless, crossfade, screen"),
        Triple("equalizer", "Equalizer & Hearing", "Adaptive Hearing, Sound Tuner, per-output presets"),
        Triple("sources", "Online Sources", "Online catalog mirrors, Internet Archive, Audius, Jamendo"),
        Triple("library", "Library", "Scan, minimum duration, hidden folders"),
        Triple("storage", "Downloads & Storage", "Wi-Fi downloads, cache size, clear cache on close"),
        Triple("backup", "Backup & Restore", "Export, import, clear history"),
        Triple("about", "Diagnostics & About", "Diagnostics log, playback self-test, licenses"),
    )

    val animationsOn = rememberAnimationsEnabled()
    val motion = SonoraLogic.motionDurations(settings.motionMode, animationsOn)

    AmbientGlowBackdrop(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = section,
            transitionSpec = {
                if (motion.enterMs > 0) {
                    slideInHorizontally(androidx.compose.animation.core.tween(motion.enterMs)) { w ->
                        if (targetState == null) -w / 8 else w / 8
                    } togetherWith slideOutHorizontally(androidx.compose.animation.core.tween(motion.exitMs)) { w ->
                        if (targetState == null) w / 8 else -w / 8
                    }
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
            label = "settingsNav",
        ) { current ->
            Box(Modifier.fillMaxSize()) {
                if (current == null) {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            Text(
                                "Settings",
                                color = So.Text,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.headlineSmall,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                            )
                        }
                        items(headings, key = { it.first }) { (key, title, subtitle) ->
                            SettingsHeadingCard(title, subtitle) {
                                haptic(HapticFeedbackType.TextHandleMove)
                                section = key
                            }
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { section = null },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back to settings",
                                    tint = So.Text,
                                )
                            }
                            Text(
                                headings.firstOrNull { it.first == current }?.second ?: "Settings",
                                color = So.Text,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        LazyColumn(
                            Modifier.fillMaxSize().padding(horizontal = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            when (current) {
                                "appearance" -> {
                                    item {
                                        GlassSettingsGroup("Theme & Accent") {
                                            SettingsSubLabel("Theme")
                                            ChipRow {
                                                listOf(
                                                    SettingsStore.THEME_SYSTEM to "System",
                                                    SettingsStore.THEME_DARK to "Dark",
                                                    SettingsStore.THEME_LIGHT to "Light",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.themeMode == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.themeMode = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SwitchRow(
                                                "Pure black (OLED)",
                                                "True #000000 background in dark theme",
                                                settings.pureBlack,
                                            ) {
                                                haptic(HapticFeedbackType.LongPress)
                                                settings.pureBlack = it; onThemeChanged(); bump()
                                            }
                                            SettingsSubLabel("Accent colour")
                                            ChipRow {
                                                listOf(
                                                    "green" to "Green", "cyan" to "Cyan", "amber" to "Amber",
                                                    "violet" to "Violet", "dynamic" to "Dynamic",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.accentName == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.accentName = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Pro Glass UI") {
                                            SettingsSubLabel("Glass finish")
                                            ChipRow {
                                                listOf(
                                                    "frosted" to "Frosted",
                                                    "crystal" to "Crystal",
                                                    "subtle" to "Subtle",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.glassStyle == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.glassStyle = value
                                                        So.glassStyle = value
                                                        onThemeChanged()
                                                        bump()
                                                    }
                                                }
                                            }
                                            var glassOpacityLocal by remember(refresh) {
                                                mutableFloatStateOf(settings.glassOpacity)
                                            }
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text("Glass panel opacity", color = So.Text)
                                                Text(
                                                    "${(glassOpacityLocal * 100f).roundToInt()}%",
                                                    color = So.Accent,
                                                )
                                            }
                                            Slider(
                                                value = glassOpacityLocal,
                                                onValueChange = {
                                                    glassOpacityLocal = it
                                                    So.glassOpacity = it
                                                },
                                                onValueChangeFinished = {
                                                    settings.glassOpacity = glassOpacityLocal
                                                    onThemeChanged()
                                                    bump()
                                                },
                                                valueRange = 0.25f..0.92f,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = So.Accent,
                                                    activeTrackColor = So.Accent,
                                                ),
                                            )
                                            SwitchRow(
                                                "Ambient accent glow",
                                                "Soft gradient depth shining behind frosted glass surfaces",
                                                settings.ambientGlowEnabled,
                                            ) {
                                                haptic(HapticFeedbackType.LongPress)
                                                settings.ambientGlowEnabled = it
                                                So.ambientGlow = it
                                                onThemeChanged()
                                                bump()
                                            }
                                            SettingsSubLabel("Navigation bar style")
                                            ChipRow {
                                                listOf(
                                                    "pill" to "Floating pill",
                                                    "docked" to "Docked glass",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.navBarStyle == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.navBarStyle = value
                                                        So.navBarStyle = value
                                                        onThemeChanged()
                                                        bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("Card corner style")
                                            ChipRow {
                                                listOf(
                                                    "rounded" to "Rounded",
                                                    "soft" to "Soft",
                                                    "sharp" to "Sharp",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.cardCornerStyle == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.cardCornerStyle = value
                                                        So.cardCornerStyle = value
                                                        onThemeChanged()
                                                        bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("Now Playing backdrop")
                                            ChipRow {
                                                listOf(
                                                    "dynamic" to "Dynamic art",
                                                    "glass" to "Frosted cards",
                                                    "minimal" to "Minimal",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.nowPlayingBackdrop == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.nowPlayingBackdrop = value
                                                        So.nowPlayingBackdrop = value
                                                        onThemeChanged()
                                                        bump()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Typography & Motion") {
                                            SettingsSubLabel("Motion style")
                                            Text(
                                                "Smooth slides pages, Reduced shortens motion, Off switches instantly.",
                                                color = So.Muted,
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                            ChipRow {
                                                listOf(
                                                    SettingsStore.MOTION_SMOOTH to "Smooth",
                                                    SettingsStore.MOTION_REDUCED to "Reduced",
                                                    SettingsStore.MOTION_OFF to "Off",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.motionMode == value, label) {
                                                        settings.motionMode = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SwitchRow(
                                                "Tactile haptic feedback",
                                                "Subtle haptic ticks when tapping controls or moving sliders",
                                                settings.hapticsEnabled,
                                            ) {
                                                settings.hapticsEnabled = it
                                                So.hapticsEnabled = it
                                                if (it) haptic(HapticFeedbackType.LongPress)
                                                onThemeChanged()
                                                bump()
                                            }
                                            SettingsSubLabel("Text size")
                                            ChipRow {
                                                listOf(
                                                    "small" to "Small", "default" to "Default", "large" to "Large",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.textSizeMode == value, label) {
                                                        settings.textSizeMode = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("App font")
                                            ChipRow {
                                                listOf(
                                                    "sans" to "Sans", "serif" to "Serif", "mono" to "Mono",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.fontFamilyMode == value, label) {
                                                        settings.fontFamilyMode = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("List density")
                                            ChipRow {
                                                listOf(false to "Comfortable", true to "Compact").forEach { (value, label) ->
                                                    SelectChip(settings.compactLists == value, label) {
                                                        settings.compactLists = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("Artwork shape")
                                            ChipRow {
                                                listOf(
                                                    "rounded" to "Rounded", "square" to "Square", "circle" to "Circle",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.artworkShape == value, label) {
                                                        settings.artworkShape = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Navigation & Layout") {
                                            SettingsSubLabel("Startup tab")
                                            ChipRow {
                                                listOf(
                                                    "home" to "Home", "search" to "Search", "library" to "Library",
                                                ).forEach { (value, label) ->
                                                    SelectChip(settings.startupTab == value, label) {
                                                        settings.startupTab = value; bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("Library opens on")
                                            ChipRow {
                                                listOf("songs" to "Songs", "offline" to "Offline").forEach { (value, label) ->
                                                    SelectChip(settings.libraryStartSection == value, label) {
                                                        settings.libraryStartSection = value; bump()
                                                    }
                                                }
                                            }
                                            SettingsSubLabel("Playlist grid columns")
                                            ChipRow {
                                                listOf("2" to "2 columns", "3" to "3 columns").forEach { (value, label) ->
                                                    SelectChip(settings.gridColumnsMode == value, label) {
                                                        settings.gridColumnsMode = value; onThemeChanged(); bump()
                                                    }
                                                }
                                            }
                                            SwitchRow(
                                                "Quality chip in player",
                                                "Show codec / sample-rate chip on Now Playing",
                                                settings.showFormatBadges,
                                            ) { settings.showFormatBadges = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Mini-player progress",
                                                "Show thin progress bar under the mini player",
                                                settings.miniPlayerProgress,
                                            ) { settings.miniPlayerProgress = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Bottom bar labels",
                                                "Show text labels under bottom navigation icons",
                                                settings.showBottomLabels,
                                            ) { settings.showBottomLabels = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Player action labels",
                                                "Show text under Like, EQ, Queue and Info",
                                                settings.showPlayerActionLabels,
                                            ) { settings.showPlayerActionLabels = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Swipe to skip",
                                                "Swipe artwork or mini player sideways to change songs",
                                                settings.artworkSwipeEnabled,
                                            ) { settings.artworkSwipeEnabled = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Mini-player artwork",
                                                "Show cover thumbnail inside the mini player",
                                                settings.showMiniPlayerArtwork,
                                            ) { settings.showMiniPlayerArtwork = it; onThemeChanged(); bump() }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Home & Lists Visibility") {
                                            SwitchRow(
                                                "Language chips on Home", "Show suggestion-language chips under Home header",
                                                settings.showLanguageChips,
                                            ) { settings.showLanguageChips = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Recently played on Home", "Show the Recently played rail on Home",
                                                settings.showRecentOnHome,
                                            ) { settings.showRecentOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Offline songs on Home", "Show the Offline songs rail on Home",
                                                settings.showOfflineOnHome,
                                            ) { settings.showOfflineOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Liked Songs on Home", "Show the Liked Songs rail on Home",
                                                settings.showLikedOnHome,
                                            ) { settings.showLikedOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Your playlists on Home", "Show your playlists at the top of Home",
                                                settings.showYourPlaylistsOnHome,
                                            ) { settings.showYourPlaylistsOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Trending on Home", "Show the Trending Songs rail on Home",
                                                settings.showTrendingOnHome,
                                            ) { settings.showTrendingOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Playlists by Mood on Home", "Show the mood cards on Home",
                                                settings.showMoodsOnHome,
                                            ) { settings.showMoodsOnHome = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Recent searches", "Show your recent searches on Search",
                                                settings.showRecentSearches,
                                            ) { settings.showRecentSearches = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Artist in lists", "Show the artist name under song titles",
                                                settings.showArtistInLists,
                                            ) { settings.showArtistInLists = it; onThemeChanged(); bump() }
                                            SwitchRow(
                                                "Duration in lists", "Show the song duration in lists",
                                                settings.showDurationInLists,
                                            ) { settings.showDurationInLists = it; onThemeChanged(); bump() }
                                        }
                                    }
                                }
                                "namebadge" -> {
                                    nameBadgeItems(
                                        cfg = badgeCfg,
                                        update = { updateBadge(it) },
                                        onReset = {
                                            settings.resetBadge()
                                            badgeCfg = settings.badgeConfig()
                                            bump()
                                        },
                                    )
                                }
                                "audio" -> {
                                    item {
                                        GlassSettingsGroup("Audio Pipeline") {
                                            SwitchRow(
                                                "Float audio output",
                                                "32-bit float PCM path in ExoPlayer (applies on next app start)",
                                                settings.floatOutput,
                                            ) { settings.floatOutput = it; bump() }
                                            SwitchRow(
                                                "USB DAC bit-perfect mode",
                                                "On a USB DAC with a direct profile (Android 14+), bypass EQ and ReplayGain",
                                                settings.bitPerfectEnabled,
                                            ) { settings.bitPerfectEnabled = it; onBitPerfectChanged(); bump() }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("ReplayGain Loudness") {
                                            SettingsSubLabel("ReplayGain mode")
                                            ChipRow {
                                                listOf("off" to "Off", "track" to "Track", "album" to "Album").forEach { (value, label) ->
                                                    SelectChip(settings.replayGainMode == value, label) {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.replayGainMode = value
                                                        DspRuntime.replayGainMode = value
                                                        DspRuntime.persist(settings)
                                                        bump()
                                                    }
                                                }
                                            }
                                            var rgPreampLocal by remember(refresh) {
                                                mutableFloatStateOf(settings.replayGainPreampDb)
                                            }
                                            Row(
                                                Modifier.fillMaxWidth().padding(top = 4.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text("ReplayGain preamp", color = So.Text)
                                                Text(
                                                    "${formatSigned(rgPreampLocal)} dB",
                                                    color = So.Accent,
                                                )
                                            }
                                            Slider(
                                                value = rgPreampLocal,
                                                onValueChange = {
                                                    rgPreampLocal = it
                                                    DspRuntime.replayGainPreampDb = it
                                                    DspRuntime.bump()
                                                },
                                                onValueChangeFinished = {
                                                    settings.replayGainPreampDb = rgPreampLocal
                                                    DspRuntime.persist(settings)
                                                    bump()
                                                },
                                                valueRange = -6f..6f,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = So.Accent,
                                                    activeTrackColor = So.Accent,
                                                ),
                                            )
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Transitions & Timing") {
                                            SwitchRow(
                                                "Gapless playback",
                                                "On: seamless timeline. Off: tracks load one at a time.",
                                                settings.gapless,
                                            ) {
                                                settings.gapless = it
                                                ui.controller.applyGaplessCrossfadeChanged()
                                                bump()
                                            }
                                            SettingsSubLabel("Crossfade (seconds)")
                                            Text(
                                                "Fade out / fade in between tracks. Turning crossfade on disables gapless.",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                            ChipRow {
                                                listOf(0, 2, 4, 6, 8, 10, 12).forEach { sec ->
                                                    SelectChip(settings.crossfadeSec == sec, if (sec == 0) "Off" else "${sec}s") {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.crossfadeSec = sec
                                                        ui.controller.applyGaplessCrossfadeChanged()
                                                        bump()
                                                    }
                                                }
                                            }
                                            SwitchRow(
                                                "Skip silence",
                                                "ExoPlayer skips silent passages in tracks",
                                                settings.skipSilence,
                                            ) { settings.skipSilence = it; DspRuntime.bump(); bump() }
                                            SwitchRow(
                                                "Keep screen on while playing",
                                                "Stops the screen sleeping during playback",
                                                settings.keepScreenOnWhilePlaying,
                                            ) { settings.keepScreenOnWhilePlaying = it; bump() }
                                            SettingsSubLabel("Default playback speed")
                                            ChipRow {
                                                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                                                    SelectChip(settings.defaultSpeed == speed, "${speed}x") {
                                                        haptic(HapticFeedbackType.TextHandleMove)
                                                        settings.defaultSpeed = speed
                                                        ui.controller.setSpeed(speed)
                                                        bump()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                "equalizer" -> {
                                    item {
                                        GlassSettingsGroup("DSP & Adaptive Hearing") {
                                            TextButton(
                                                onClick = onOpenEqualizer,
                                            ) { Text("Open Equalizer & Adaptive Hearing", color = So.Accent, fontWeight = FontWeight.SemiBold) }
                                            SwitchRow(
                                                "Auto-switch EQ per output",
                                                "Apply saved preset per Speaker / Wired / Bluetooth / USB DAC",
                                                settings.autoSwitchEqRoute,
                                            ) { settings.autoSwitchEqRoute = it; bump() }
                                            SwitchRow(
                                                "Auto-preamp anti-clipping",
                                                "Compensates peak boosts across EQ, Hearing, and Tone stages",
                                                settings.eqAutoPreamp,
                                            ) {
                                                settings.eqAutoPreamp = it
                                                DspRuntime.autoPreamp = it
                                                DspRuntime.persist(settings)
                                                bump()
                                            }
                                            TextButton(
                                                onClick = { autoEqLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                                            ) { Text("Import AutoEq profile (.txt)", color = So.Accent) }
                                        }
                                    }
                                }
                                "sources" -> {
                                    item {
                                        GlassSettingsGroup("Music Catalogs") {
                                            SwitchRow("Local storage", "Music files on this device", settings.sourceLocal) {
                                                settings.sourceLocal = it; bump()
                                            }
                                            SwitchRow(
                                                "Online catalog", "Telugu & Indian film music catalog",
                                                settings.sourceSaavn,
                                            ) { settings.sourceSaavn = it; bump() }
                                            SwitchRow("Internet Archive", "Free public-domain audio, no key needed", settings.sourceArchive) {
                                                settings.sourceArchive = it; bump()
                                            }
                                            SwitchRow("Audius", "Decentralized music catalog, no key needed", settings.sourceAudius) {
                                                settings.sourceAudius = it; bump()
                                            }
                                            val jamendoReady = SonoraLogic.jamendoEnabled(BuildConstants.JAMENDO_CLIENT_ID)
                                            SwitchRow(
                                                title = "Jamendo",
                                                subtitle = if (jamendoReady) "Independent music catalog" else "API key not configured",
                                                checked = settings.sourceJamendo && jamendoReady,
                                                enabled = jamendoReady,
                                            ) { settings.sourceJamendo = it; bump() }
                                            SwitchRow(
                                                "Offline-only mode",
                                                "Remote catalogs pause; local and downloaded music only",
                                                settings.offlineOnly,
                                            ) { settings.offlineOnly = it; bump() }
                                        }
                                    }
                                }
                                "library" -> {
                                    item {
                                        GlassSettingsGroup("Local Scanning & Filtering") {
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Column(Modifier.weight(1f)) {
                                                    Text("Scan library", color = So.Text)
                                                    Text(
                                                        if (ui.scanning) "Scanning…" else "${ui.localTracks.size} track(s) found on this device",
                                                        color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                                    )
                                                }
                                                if (ui.scanning) {
                                                    CircularProgressIndicator(
                                                        color = So.Accent,
                                                        modifier = Modifier.padding(horizontal = 12.dp).size(24.dp),
                                                    )
                                                }
                                                TextButton(onClick = ui.onScan, enabled = !ui.scanning) {
                                                    Text("Scan now", color = So.Accent)
                                                }
                                            }
                                            SettingsSubLabel("Minimum track duration")
                                            Text(
                                                "Shorter files (voice notes, ringtones) are hidden from the library.",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                            ChipRow {
                                                listOf(0, 15, 30, 60).forEach { sec ->
                                                    SelectChip(settings.minDurationSec == sec, "${sec}s") {
                                                        settings.minDurationSec = sec; onLibraryChanged(); bump()
                                                    }
                                                }
                                            }
                                            SwitchRow(
                                                "Ignore voice / call folders",
                                                "Hide call-recording and voice-note folders from library",
                                                settings.ignoreShortFolders,
                                            ) { settings.ignoreShortFolders = it; onLibraryChanged(); bump() }
                                        }
                                    }
                                }
                                "storage" -> {
                                    item {
                                        GlassSettingsGroup("Streaming & Caching") {
                                            SwitchRow(
                                                "Wi-Fi only caching", "Downloads wait for a Wi-Fi connection", settings.wifiOnlyCache,
                                            ) { settings.wifiOnlyCache = it; bump() }
                                            SwitchRow(
                                                "Data saver", "Online songs stream at 96 kbps or lower",
                                                settings.dataSaver,
                                            ) {
                                                settings.dataSaver = it
                                                com.sonora.audio.data.DtoMappers.dataSaver = it
                                                bump()
                                            }
                                            SwitchRow(
                                                "Autoplay similar songs", "Trending songs continue when the queue ends",
                                                settings.autoplaySimilar,
                                            ) { settings.autoplaySimilar = it; bump() }
                                            SettingsSubLabel("Stream cache size limit")
                                            Text(
                                                "Disk cap for streamed audio (applies on next app start).",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                            ChipRow {
                                                listOf(100, 250, 500, 1000).forEach { mb ->
                                                    SelectChip(settings.streamCacheLimitMb == mb, "$mb MB") {
                                                        settings.streamCacheLimitMb = mb; bump()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        val downloadsBytes by produceState(0L, refresh) {
                                            value = withContext(Dispatchers.IO) { ui.cache.totalSizeBytes() }
                                        }
                                        val streamBytes by produceState(0L, refresh) {
                                            value = withContext(Dispatchers.IO) {
                                                File(context.cacheDir, "stream_cache").walkTopDown()
                                                    .filter { it.isFile }.sumOf { it.length() }
                                            }
                                        }
                                        val cacheBytes by produceState(0L, refresh) {
                                            value = withContext(Dispatchers.IO) {
                                                context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                                            }
                                        }
                                        val artEntries = remember(refresh) { ArtworkCache.entryCount() }
                                        GlassSettingsGroup("Cache Footprint") {
                                            Text(
                                                "Downloads: ${formatBytes(downloadsBytes)} • Stream cache: ${formatBytes(streamBytes)} • " +
                                                    "Artwork cache: $artEntries image(s)",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { confirmAction = "clear_audio_cache" }) {
                                                    Text("Clear audio cache", color = So.Error)
                                                }
                                                TextButton(onClick = {
                                                    ArtworkCache.clear()
                                                    bump()
                                                    Toast.makeText(context, "Image cache cleared", Toast.LENGTH_SHORT).show()
                                                }) { Text("Clear image cache", color = So.Error) }
                                            }
                                            SwitchRow(
                                                "Clear cache when app is closed",
                                                "Clears stream cache & temp files on Recents swipe. Cache now: ${formatBytes(cacheBytes)}",
                                                settings.clearCacheOnClose,
                                            ) { settings.clearCacheOnClose = it; bump() }
                                        }
                                    }
                                }
                                "backup" -> {
                                    item {
                                        GlassSettingsGroup("Backup & Data") {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { exportLauncher.launch("sonora-pro-backup.json") }) {
                                                    Text("Export backup (JSON)", color = So.Accent)
                                                }
                                                TextButton(onClick = {
                                                    importLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                                                }) { Text("Import backup", color = So.Accent) }
                                            }
                                            backupMsg?.let { msg ->
                                                Text(msg, color = So.Muted, style = MaterialTheme.typography.bodySmall)
                                            }
                                            TextButton(onClick = { confirmAction = "clear_search" }) {
                                                Text("Clear search history", color = So.Error)
                                            }
                                            TextButton(onClick = { confirmAction = "clear_history" }) {
                                                Text("Clear play history", color = So.Error)
                                            }
                                        }
                                    }
                                }
                                "about" -> {
                                    item {
                                        GlassSettingsGroup("Diagnostics & Self-Test") {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = { showLog = true }) {
                                                    Text("Diagnostics log (${DiagLog.size()})", color = So.Accent)
                                                }
                                                TextButton(onClick = { showLicenses = true }) {
                                                    Text("Open-source licenses", color = So.Accent)
                                                }
                                            }
                                            SwitchRow(
                                                "Bypass DSP chain (diagnostic)",
                                                "Skips EQ/DSP audio chain and phone effects (restart app after changing).",
                                                settings.dspDiagBypass,
                                            ) { settings.dspDiagBypass = it; bump() }
                                            PlaybackSelfTest(ui)
                                        }
                                    }
                                    item {
                                        val recent by produceState<List<AudioTrack>>(emptyList(), refresh) {
                                            value = withContext(Dispatchers.IO) {
                                                ui.resolve(ui.store.recentTrackIds(10))
                                            }
                                        }
                                        GlassSettingsGroup("Recent Playback Timeline") {
                                            if (recent.isEmpty()) {
                                                Text(
                                                    "No songs played yet.", color = So.Muted,
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            } else {
                                                recent.forEach { track ->
                                                    Text(
                                                        "• ${track.title} — ${track.artist}", color = So.Muted,
                                                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    item {
                                        GlassSettingsGroup("Sonora Pro") {
                                            Text(
                                                "Version ${BuildConstants.VERSION_NAME} • Package ${BuildConstants.APPLICATION_ID}",
                                                color = So.Accent, style = MaterialTheme.typography.bodySmall,
                                            )
                                            Text(
                                                "Hi-res local playback (FLAC, WAV, ALAC, MP3, OGG, OPUS, M4A) with Internet Archive, Audius, " +
                                                    "Jamendo, ISO-226 Adaptive Hearing, 10-band EQ, ReplayGain, and offline caching.",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                            Text(
                                                "Sources: Internet Archive, Audius, Jamendo, LRCLIB. Powered by AndroidX Media3.",
                                                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                    item { Spacer(Modifier.height((refresh % 2).dp)) }
                                }
                            }
                            item { Spacer(Modifier.height(24.dp)) }
                            item { Spacer(Modifier.height((refresh % 2).dp)) }
                        }
                    }
                }
            }
        }
    }

    confirmAction?.let { action ->
        val (title, body) = when (action) {
            "clear_audio_cache" -> "Clear audio cache?" to
                "Deletes downloaded offline songs and streamed cache files. Favorites and playlists remain intact."
            "clear_search" -> "Clear search history?" to "Removes all recent search queries saved on this device."
            else -> "Clear play history?" to "Removes your recently played timeline on this device."
        }
        AlertDialog(
            onDismissRequest = { confirmAction = null },
            containerColor = So.SurfaceGlassStrong,
            titleContentColor = So.Text,
            textContentColor = So.Muted,
            title = { Text(title, fontWeight = FontWeight.Bold) },
            text = { Text(body) },
            confirmButton = {
                TextButton(onClick = {
                    val act = action
                    confirmAction = null
                    ioScope.launch {
                        when (act) {
                            "clear_audio_cache" -> {
                                ui.cache.clearAll()
                                com.sonora.audio.player.PlaybackService.clearSharedStreamCache()
                            }
                            "clear_search" -> withContext(Dispatchers.IO) { ui.store.clearSearchHistory() }
                            "clear_history" -> withContext(Dispatchers.IO) { ui.store.clearHistory() }
                        }
                        bump()
                        Toast.makeText(context, "Done", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Confirm", color = So.Error, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAction = null }) { Text("Cancel", color = So.Text) }
            },
        )
    }

    if (showLog) {
        val logText by produceState("", showLog, refresh) {
            value = withContext(Dispatchers.IO) { DiagLog.text() }
        }
        AlertDialog(
            onDismissRequest = { showLog = false },
            containerColor = So.SurfaceGlassStrong,
            titleContentColor = So.Text,
            textContentColor = So.Text,
            title = { Text("Diagnostics log") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(logText, style = MaterialTheme.typography.bodySmall, color = So.Text)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Row {
                        TextButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Sonora Pro diagnostics", logText))
                            Toast.makeText(context, "Diagnostics log copied", Toast.LENGTH_SHORT).show()
                        }) { Text("Copy", color = So.Accent) }
                        TextButton(onClick = {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, logText)
                            }
                            context.startActivity(Intent.createChooser(intent, "Share diagnostics log"))
                        }) { Text("Share", color = So.Accent) }
                    }
                    TextButton(onClick = { showLog = false }) { Text("Close", color = So.Accent) }
                }
            },
            dismissButton = {
                TextButton(onClick = { DiagLog.clear(); bump(); showLog = false }) {
                    Text("Clear log", color = So.Error)
                }
            },
        )
    }
    if (showLicenses) {
        AlertDialog(
            onDismissRequest = { showLicenses = false },
            containerColor = So.SurfaceGlassStrong,
            titleContentColor = So.Text,
            textContentColor = So.Text,
            title = { Text("Open-source licenses") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        """
                        AndroidX Media3 / ExoPlayer — Apache License 2.0
                        AndroidX Compose, Material 3, Core, Palette — Apache License 2.0
                        Kotlin stdlib & kotlinx.coroutines — Apache License 2.0
                        OkHttp & Okio (Square) — Apache License 2.0
                        org.json — JSON.org license (BSD-style)
                        Bundled fonts: Poppins, Pacifico, Audiowide — SIL Open Font License 1.1

                        Full license texts ship with each library's artifact.
                        """.trimIndent(),
                        style = MaterialTheme.typography.bodySmall, color = So.Text,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenses = false }) { Text("Close", color = So.Accent) }
            },
        )
    }
}

@Composable
private fun SettingsHeadingCard(title: String, subtitle: String, onClick: () -> Unit) {
    GlassSurface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clickable(onClick = onClick),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = So.Text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = So.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Text("›", color = So.Accent, style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun GlassSettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    GlassSectionCard(contentPadding = 14.dp) {
        Text(
            title,
            color = So.Accent,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
        content()
    }
}

@Composable
private fun SettingsSubLabel(text: String) {
    Text(
        text,
        color = So.Text,
        fontWeight = FontWeight.Medium,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

private fun formatSigned(v: Float): String =
    if (v > 0) "+${trimFloat(v)}" else trimFloat(v)

private fun trimFloat(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
fun SelectChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1, softWrap = false) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = So.Accent, selectedLabelColor = So.OnAccent,
        ),
    )
}

@Composable
fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = if (enabled) So.Text else So.Muted)
            Text(subtitle, color = So.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = So.OnAccent, checkedTrackColor = So.Accent,
            ),
        )
    }
}

@Composable
private fun PlaybackSelfTest(ui: SonoraUi) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 4.dp)) {
        TextButton(
            enabled = !running,
            onClick = {
                running = true
                result = "Running…"
                scope.launch {
                    try {
                        val file = File(context.cacheDir, "selftest_tone.wav")
                        withContext(Dispatchers.IO) { file.writeBytes(testToneWavBytes()) }
                        DiagLog.log("selftest", "tone written (${file.length()} bytes), requesting play")
                        val track = AudioTrack(
                            id = "selftest_tone",
                            sourceType = SourceTypes.LOCAL,
                            title = "Playback self-test tone",
                            mediaUri = Uri.fromFile(file).toString(),
                        )
                        ui.controller.playQueue(listOf(track), 0)
                        var passed = false
                        var lastPos = -1L
                        var waitedMs = 0L
                        while (waitedMs < 8_000 && !passed) {
                            delay(250)
                            waitedMs += 250
                            val pos = ui.controller.currentPositionMs()
                            if (ui.controller.isPlaying.value ||
                                (lastPos >= 0 && pos > lastPos)
                            ) {
                                passed = true
                            }
                            lastPos = pos
                        }
                        result = if (passed) {
                            "PASS — the playback chain works: service, session and player all responded and the tone played."
                        } else {
                            "FAIL — no playback within 8 s. Open the Diagnostics log for the step trail."
                        }
                        DiagLog.log("selftest", result!!)
                    } catch (t: Throwable) {
                        result = "FAIL — ${t.javaClass.simpleName}: ${t.message}"
                        DiagLog.log("selftest", result!!)
                    } finally {
                        running = false
                    }
                }
            },
        ) {
            Text(
                if (running) "Running playback self-test…" else "Run playback self-test",
                color = So.Accent,
            )
        }
        Text(
            "Plays a 3-second test tone through the real playback chain and reports where it stops if it fails.",
            color = So.Muted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        result?.let {
            Text(
                it,
                color = if (it.startsWith("PASS")) So.Accent else So.Error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}

private fun testToneWavBytes(
    seconds: Double = 3.0,
    freqHz: Double = 440.0,
    sampleRate: Int = 44100,
): ByteArray {
    val frames = (sampleRate * seconds).toInt()
    val data = ByteArray(44 + frames * 2)
    fun putStr(off: Int, s: String) {
        s.toByteArray(Charsets.US_ASCII).copyInto(data, off)
    }
    fun putInt(off: Int, v: Int) {
        for (i in 0..3) data[off + i] = (v shr (8 * i)).toByte()
    }
    fun putShort(off: Int, v: Int) {
        data[off] = v.toByte()
        data[off + 1] = (v shr 8).toByte()
    }
    putStr(0, "RIFF"); putInt(4, 36 + frames * 2); putStr(8, "WAVE")
    putStr(12, "fmt "); putInt(16, 16); putShort(20, 1); putShort(22, 1)
    putInt(24, sampleRate); putInt(28, sampleRate * 2); putShort(32, 2); putShort(34, 16)
    putStr(36, "data"); putInt(40, frames * 2)
    for (i in 0 until frames) {
        val s = (kotlin.math.sin(2 * Math.PI * freqHz * i / sampleRate) * 12000).toInt()
        putShort(44 + i * 2, s)
    }
    return data
}
