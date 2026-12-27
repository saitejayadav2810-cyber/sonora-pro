package com.sonora.audio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.rememberCoroutineScope
import com.sonora.audio.BuildConstants
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.BackupLogic
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.SourceTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.EqPreset
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.player.DspRuntime
import java.io.File

/**
 * Settings — complete Phase 8 wiring of spec Section 6. Every visible
 * control is backed by real persisted state and a real effect; items
 * that cannot work in this pipeline are omitted (see README limits):
 * streaming-quality selection, preferred offline format (downloads are
 * the original files), included/excluded folder picker, Now Playing
 * background style.
 */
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
    var refresh by remember { mutableStateOf(0) }
    fun bump() { refresh++; ui.onChanged() }
    var backupMsg by remember { mutableStateOf<String?>(null) }
    var showLog by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }

    // ---- SAF backup export/import ----
    val ioScope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) {
            ioScope.launch {
                val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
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
                val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val text = try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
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
                val msg = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val text = try {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                    } catch (_: Throwable) { null }
                    val profile = text?.let { DspLogic.parseAutoEq(it) }
                    if (profile != null && profile.filtersParsed > 0) {
                        DspRuntime.bandGains = profile.bandGainsDb
                        DspRuntime.preampDb = profile.preampDb.toFloat().coerceIn(-12f, 12f)
                        DspRuntime.eqEnabled = true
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

    // v1.1.3 (item 14): Settings opens as a root list of main
    // headings; each heading opens its own sub-screen holding exactly
    // the options that used to live in the one long scroll. Pure
    // re-housing — every control keeps its key, default and wiring.
    var section by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = section != null) { section = null }
    // v1.1.10 (ITEM 1 — central nav reset): a bottom-nav RE-TAP on
    // Settings returns it to its root — any open sub-screen (incl.
    // Name Badge) and any open dialog clears.
    // v1.1.13: guarded by the last token this composition has SEEN
    // (initialised to the current token), the same stale-token fix
    // as Home/Library — a `> 0` guard re-fires on fresh composition
    // entries once the token has ever bumped.
    var lastResetSeen by remember { mutableIntStateOf(resetToken) }
    androidx.compose.runtime.LaunchedEffect(resetToken) {
        if (resetToken > lastResetSeen) {
            lastResetSeen = resetToken
            section = null
            showLog = false
            showLicenses = false
        }
    }
    // v1.1.10: name-badge config state for the Name Badge
    // sub-screen (hoisted here — LazyColumn item state would be
    // recycled). Every change persists immediately and bumps the
    // root version, so Home's badge re-renders with the new config.
    var badgeCfg by remember { mutableStateOf(settings.badgeConfig()) }
    fun updateBadge(c: SonoraLogic.BadgeConfig) {
        settings.saveBadgeConfig(c)
        badgeCfg = c
        bump()
    }
    val headings = listOf(
        Triple("appearance", "Appearance", "Theme, accent, motion, list density"),
        Triple("namebadge", "Name Badge", "Home header name — font, colour, glow, animation"),
        Triple("audio", "Playback & Audio", "Float output, ReplayGain, gapless, crossfade, screen"),
        Triple("equalizer", "Equalizer", "Open the EQ, per-output presets, AutoEq import"),
        Triple("sources", "Online Sources", "JioSaavn, Internet Archive, Audius, Jamendo"),
        Triple("library", "Library", "Scan, minimum duration, hidden folders"),
        Triple("storage", "Downloads & Storage", "Wi-Fi downloads, cache size, clear cache on close"),
        Triple("backup", "Backup & Restore", "Export, import, clear history"),
        Triple("about", "Diagnostics & About", "Diagnostics log, licenses, version")
    )

    val systemAnimationsOn = remember {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) != 0f
    }
    val motion = SonoraLogic.motionDurations(settings.motionMode, systemAnimationsOn)
    androidx.compose.animation.AnimatedContent(
        targetState = section,
        transitionSpec = {
            if (motion.enterMs > 0) {
                androidx.compose.animation.slideInHorizontally(
                    androidx.compose.animation.core.tween(motion.enterMs),
                ) { w -> if (targetState == null) -w / 8 else w / 8 } togetherWith
                    androidx.compose.animation.slideOutHorizontally(
                        androidx.compose.animation.core.tween(motion.exitMs),
                    ) { w -> if (targetState == null) w / 8 else -w / 8 }
            } else {
                androidx.compose.animation.EnterTransition.None togetherWith
                    androidx.compose.animation.ExitTransition.None
            }
        },
        label = "settingsNav",
    ) { current ->
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().background(So.Background),
        ) {
        if (current == null) {
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Text(
                        "Settings",
                        color = So.Text,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
                    )
                }
                items(headings, key = { it.first }) { (key, title, subtitle) ->
                    SettingsHeadingRow(title, subtitle) { section = key }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.IconButton(
                        onClick = { section = null },
                        modifier = Modifier.size(48.dp),
                    ) {
                        androidx.compose.material3.Icon(
                            Icons.Filled.ArrowBack,
                            contentDescription = "Back to settings", tint = So.Text,
                        )
                    }
                    Text(
                        headings.firstOrNull { it.first == current }?.second ?: "Settings",
                        color = So.Text,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    when (current) {
                        "appearance" -> {
        item {
            Text("Theme", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(
                    SettingsStore.THEME_SYSTEM to "System",
                    SettingsStore.THEME_DARK to "Dark",
                    SettingsStore.THEME_LIGHT to "Light",
                ).forEach { (value, label) ->
                    SelectChip(settings.themeMode == value, label) {
                        settings.themeMode = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Pure black (OLED)", "True #000000 background in dark theme", settings.pureBlack,
            ) { settings.pureBlack = it; onThemeChanged(); bump() }
        }
        item {
            Text("Accent colour", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(
                    "green" to "Green", "cyan" to "Cyan", "amber" to "Amber",
                    "violet" to "Violet", "dynamic" to "Dynamic",
                ).forEach { (value, label) ->
                    SelectChip(settings.accentName == value, label) {
                        settings.accentName = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                // v1.1.9 (user order): format badges no longer exist
                // on list rows — this toggle now controls ONLY the
                // Now Playing quality chip, and says so.
                "Quality chip in player", "Show the format / quality chip (codec, bitrate, sample rate) on the Now Playing screen",
                settings.showFormatBadges,
            ) { settings.showFormatBadges = it; onThemeChanged(); bump() }
        }
        item {
            Text("Motion style", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "Smooth slides pages, Reduced shortens motion, Off switches instantly.",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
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
        }
        item {
            Text("List density", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(false to "Comfortable", true to "Compact").forEach { (value, label) ->
                    SelectChip(settings.compactLists == value, label) {
                        settings.compactLists = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Mini-player progress", "Show the thin progress bar under the mini player",
                settings.miniPlayerProgress,
            ) { settings.miniPlayerProgress = it; onThemeChanged(); bump() }
        }
        item {
            Text("Startup tab", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "The tab Sonora Pro opens on when the app starts.",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
            )
            ChipRow {
                listOf(
                    "home" to "Home", "search" to "Search", "library" to "Library",
                ).forEach { (value, label) ->
                    SelectChip(settings.startupTab == value, label) {
                        settings.startupTab = value; bump()
                    }
                }
            }
        }
        item {
            Text("Text size", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(
                    "small" to "Small", "default" to "Default", "large" to "Large",
                ).forEach { (value, label) ->
                    SelectChip(settings.textSizeMode == value, label) {
                        settings.textSizeMode = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            Text("Artwork shape", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "Corners for artwork in lists and cards. The player artwork stays as designed.",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
            )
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
        item {
            SwitchRow(
                "Language chips on Home", "Show the suggestion-language chips under the Home header",
                settings.showLanguageChips,
            ) { settings.showLanguageChips = it; onThemeChanged(); bump() }
        }
        item {
            Text("App font", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(
                    "sans" to "Sans", "serif" to "Serif", "mono" to "Mono",
                ).forEach { (value, label) ->
                    SelectChip(settings.fontFamilyMode == value, label) {
                        settings.fontFamilyMode = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Bottom bar labels", "Show text under the bottom-bar icons",
                settings.showBottomLabels,
            ) { settings.showBottomLabels = it; onThemeChanged(); bump() }
        }
        item {
            Text("Playlist grid columns", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf("2" to "2 columns", "3" to "3 columns").forEach { (value, label) ->
                    SelectChip(settings.gridColumnsMode == value, label) {
                        settings.gridColumnsMode = value; onThemeChanged(); bump()
                    }
                }
            }
        }
        item {
            Text("Library opens on", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf("songs" to "Songs", "offline" to "Offline").forEach { (value, label) ->
                    SelectChip(settings.libraryStartSection == value, label) {
                        settings.libraryStartSection = value; bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Recently played on Home", "Show the Recently played rail on Home",
                settings.showRecentOnHome,
            ) { settings.showRecentOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Offline songs on Home", "Show the Offline songs rail on Home",
                settings.showOfflineOnHome,
            ) { settings.showOfflineOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Liked Songs on Home", "Show the Liked Songs rail on Home",
                settings.showLikedOnHome,
            ) { settings.showLikedOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Your playlists on Home", "Show your playlists at the top of Home",
                settings.showYourPlaylistsOnHome,
            ) { settings.showYourPlaylistsOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Trending on Home", "Show the Trending Songs rail on Home",
                settings.showTrendingOnHome,
            ) { settings.showTrendingOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Playlists by Mood on Home", "Show the mood cards on Home",
                settings.showMoodsOnHome,
            ) { settings.showMoodsOnHome = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Recent searches", "Show your recent searches on Search",
                settings.showRecentSearches,
            ) { settings.showRecentSearches = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Artist in lists", "Show the artist name under song titles",
                settings.showArtistInLists,
            ) { settings.showArtistInLists = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Duration in lists", "Show the song duration in lists",
                settings.showDurationInLists,
            ) { settings.showDurationInLists = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Player action labels", "Show text under Like, EQ, Queue and Info",
                settings.showPlayerActionLabels,
            ) { settings.showPlayerActionLabels = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Swipe to skip", "Swipe artwork or the mini player sideways to change songs",
                settings.artworkSwipeEnabled,
            ) { settings.artworkSwipeEnabled = it; onThemeChanged(); bump() }
        }
        item {
            SwitchRow(
                "Mini-player artwork", "Show artwork in the mini player",
                settings.showMiniPlayerArtwork,
            ) { settings.showMiniPlayerArtwork = it; onThemeChanged(); bump() }
        }                        }
                        "namebadge" -> {
                            // v1.1.10: full name-badge customisation
                            // (ui/NameBadgeSettings.kt) — live preview
                            // pinned as a sticky header, every option
                            // persisted in SettingsStore.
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
            SwitchRow(
                "Float audio output", "32-bit float PCM path in ExoPlayer (applies on next app start)",
                settings.floatOutput,
            ) { settings.floatOutput = it; bump() }
        }
        item {
            SwitchRow(
                "USB DAC bit-perfect mode", "On a USB DAC with a direct profile (Android 14+), bypass EQ and ReplayGain",
                settings.bitPerfectEnabled,
            ) { settings.bitPerfectEnabled = it; onBitPerfectChanged(); bump() }
        }
        item {
            Text("ReplayGain mode", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf("off" to "Off", "track" to "Track", "album" to "Album").forEach { (value, label) ->
                    SelectChip(settings.replayGainMode == value, label) {
                        settings.replayGainMode = value
                        DspRuntime.replayGainMode = value
                        DspRuntime.persist(settings)
                        bump()
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    "ReplayGain preamp: ${formatSigned(settings.replayGainPreampDb)} dB",
                    color = So.Text,
                )
                Slider(
                    value = settings.replayGainPreampDb,
                    onValueChange = {
                        settings.replayGainPreampDb = it
                        DspRuntime.replayGainPreampDb = it
                        DspRuntime.bump()
                    },
                    onValueChangeFinished = { DspRuntime.persist(settings); bump() },
                    valueRange = -6f..6f,
                    colors = SliderDefaults.colors(thumbColor = So.Accent, activeTrackColor = So.Accent),
                )
            }
        }
        item {
            SwitchRow(
                "Gapless playback", "On: the queue plays as one seamless timeline. Off: tracks load one at a time.",
                settings.gapless,
            ) {
                settings.gapless = it
                // v1.1.9 (AUDIT P1-6): applies to the LIVE queue +
                // notification immediately, not the next play tap.
                ui.controller.applyGaplessCrossfadeChanged()
                bump()
            }
        }
        item {
            Text("Crossfade (seconds)", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "Fade out / fade in between tracks. Turning crossfade on disables gapless.",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
            )
            ChipRow {
                listOf(0, 2, 4, 6, 8, 10, 12).forEach { sec ->
                    SelectChip(settings.crossfadeSec == sec, if (sec == 0) "Off" else "${sec}s") {
                        settings.crossfadeSec = sec
                        // v1.1.9 (AUDIT P1-6): live apply, as above.
                        ui.controller.applyGaplessCrossfadeChanged()
                        bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Skip silence", "ExoPlayer skips silent passages in tracks", settings.skipSilence,
            ) { settings.skipSilence = it; DspRuntime.bump(); bump() }
        }
        item {
            SwitchRow(
                "Keep screen on while playing", "Stops the screen sleeping during playback",
                settings.keepScreenOnWhilePlaying,
            ) { settings.keepScreenOnWhilePlaying = it; bump() }
        }
        item {
            Text("Default playback speed", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            ChipRow {
                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                    SelectChip(settings.defaultSpeed == speed, "${speed}x") {
                        settings.defaultSpeed = speed
                        ui.controller.setSpeed(speed)
                        bump()
                    }
                }
            }
        }                        }
                        "equalizer" -> {
        item {
            TextButton(
                onClick = onOpenEqualizer,
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("Open equalizer", color = So.Accent) }
        }
        item {
            SwitchRow(
                "Auto-switch EQ per output", "Apply the preset saved for Speaker / Wired / Bluetooth / USB DAC",
                settings.autoSwitchEqRoute,
            ) { settings.autoSwitchEqRoute = it; bump() }
        }
        item {
            SwitchRow(
                "Auto-preamp anti-clipping", "Pulls level down by the largest EQ band boost",
                settings.eqAutoPreamp,
            ) {
                settings.eqAutoPreamp = it
                DspRuntime.autoPreamp = it
                DspRuntime.persist(settings)
                bump()
            }
        }
        item {
            TextButton(
                onClick = { autoEqLauncher.launch(arrayOf("text/plain", "text/*", "*/*")) },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("Import AutoEq profile (.txt)", color = So.Accent) }
        }                        }
                        "sources" -> {
        item {
            SwitchRow("Local storage", "Music files on this device", settings.sourceLocal) {
                settings.sourceLocal = it; bump()
            }
        }
        item {
            SwitchRow(
                "JioSaavn", "Telugu & Indian film music (unofficial public API)",
                settings.sourceSaavn,
            ) { settings.sourceSaavn = it; bump() }
        }
        item {
            SwitchRow("Internet Archive", "Free public-domain audio, no key needed", settings.sourceArchive) {
                settings.sourceArchive = it; bump()
            }
        }
        item {
            SwitchRow("Audius", "Decentralized music catalog, no key needed", settings.sourceAudius) {
                settings.sourceAudius = it; bump()
            }
        }
        item {
            val jamendoReady = SonoraLogic.jamendoEnabled(BuildConstants.JAMENDO_CLIENT_ID)
            SwitchRow(
                title = "Jamendo",
                subtitle = if (jamendoReady) "Independent music catalog" else "API key not configured",
                checked = settings.sourceJamendo && jamendoReady,
                enabled = jamendoReady,
            ) { settings.sourceJamendo = it; bump() }
        }
        item {
            SwitchRow(
                "Offline-only mode", "Remote catalogs pause; local and downloaded music only",
                settings.offlineOnly,
            ) { settings.offlineOnly = it; bump() }
        }                        }
                        "library" -> {
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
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
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                TextButton(onClick = ui.onScan, enabled = !ui.scanning) {
                    Text("Scan now", color = So.Accent)
                }
            }
        }
        item {
            Text("Minimum track duration", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "Shorter files (voice notes, ringtones) are hidden from the library.",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
            )
            ChipRow {
                listOf(0, 15, 30, 60).forEach { sec ->
                    SelectChip(settings.minDurationSec == sec, "${sec}s") {
                        settings.minDurationSec = sec; onLibraryChanged(); bump()
                    }
                }
            }
        }
        item {
            SwitchRow(
                "Ignore voice / call folders", "Hide call-recording and voice-note folders from the library",
                settings.ignoreShortFolders,
            ) { settings.ignoreShortFolders = it; onLibraryChanged(); bump() }
        }                        }
                        "storage" -> {
        item {
            SwitchRow(
                "Wi-Fi only caching", "Downloads wait for a Wi-Fi connection", settings.wifiOnlyCache,
            ) { settings.wifiOnlyCache = it; bump() }
        }
        item {
            SwitchRow(
                "Data saver", "Online songs stream at 96 kbps or lower",
                settings.dataSaver,
            ) {
                settings.dataSaver = it
                com.sonora.audio.data.DtoMappers.dataSaver = it
                bump()
            }
        }
        item {
            SwitchRow(
                "Autoplay similar songs", "Trending songs continue when the queue ends",
                settings.autoplaySimilar,
            ) { settings.autoplaySimilar = it; bump() }
        }
        item {
            Text("Stream cache size limit", color = So.Text, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            Text(
                "Disk cap for streamed audio (applies on next app start).",
                color = So.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 16.dp),
            )
            ChipRow {
                listOf(100, 250, 500, 1000).forEach { mb ->
                    SelectChip(settings.streamCacheLimitMb == mb, "$mb MB") {
                        settings.streamCacheLimitMb = mb; bump()
                    }
                }
            }
        }
        item {
            // v1.1.9 (AUDIT P1-8): the size walks run on IO via
            // produceState — never inside composition.
            val downloadsBytes by produceState(0L, refresh) {
                value = withContext(Dispatchers.IO) { ui.cache.totalSizeBytes() }
            }
            val streamBytes by produceState(0L, refresh) {
                value = withContext(Dispatchers.IO) {
                    File(context.cacheDir, "stream_cache").walkTopDown()
                        .filter { it.isFile }.sumOf { it.length() }
                }
            }
            val artEntries = remember(refresh) { ArtworkCache.entryCount() }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    "Downloads (Music/Sonora): ${formatBytes(downloadsBytes)} • Stream cache: ${formatBytes(streamBytes)} • " +
                        "Artwork cache: $artEntries image(s) in memory",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        ui.cache.clearAll()
                        // v1.1.9 (AUDIT P1-5): the stream cache is
                        // emptied through the Cache API — the old
                        // deleteRecursively() removed the OPEN
                        // SimpleCache's directory under the live
                        // service, corrupting its index.
                        com.sonora.audio.player.PlaybackService.clearSharedStreamCache()
                        bump()
                    }) { Text("Clear audio cache", color = So.Error) }
                    TextButton(onClick = {
                        ArtworkCache.clear()
                        bump()
                    }) { Text("Clear image cache", color = So.Error) }
                }
            }
        }
        item {
            // v1.1.3 (item 13): clear true caches when the app is
            // swiped away from Recents. Downloads (Music/Sonora), favourites,
            // playlists, settings and the queue are never touched.
            val cacheBytes by produceState(0L, refresh) {
                value = withContext(Dispatchers.IO) {
                    context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                }
            }
            SwitchRow(
                "Clear cache when app is closed",
                "Clears the stream cache and temporary files when you swipe Sonora Pro away from Recents. " +
                    "Downloads, favourites and playlists stay untouched. Cache now: ${formatBytes(cacheBytes)}",
                settings.clearCacheOnClose,
            ) { settings.clearCacheOnClose = it; bump() }
        }                        }
                        "backup" -> {
        item {
            Row(
                Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = { exportLauncher.launch("sonora-pro-backup.json") }) {
                    Text("Export backup (JSON)", color = So.Accent)
                }
                TextButton(onClick = {
                    importLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                }) { Text("Import backup", color = So.Accent) }
            }
        }
        backupMsg?.let { msg ->
            item {
                Text(
                    msg, color = So.Muted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        item {
            TextButton(
                onClick = { ui.store.clearSearchHistory(); bump() },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("Clear search history", color = So.Error) }
        }
        item {
            TextButton(
                onClick = { ui.store.clearHistory(); bump() },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("Clear play history", color = So.Error) }
        }                        }
                        "about" -> {
        item {
            Row(
                Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = { showLog = true }) {
                    Text("Diagnostics log (${DiagLog.size()})", color = So.Accent)
                }
                TextButton(onClick = { showLicenses = true }) {
                    Text("Open-source licenses", color = So.Accent)
                }
            }
        }
        item {
            SwitchRow(
                "Bypass DSP chain (diagnostic)",
                "Skips the EQ/DSP audio chain and phone effects (BassBoost, Virtualizer). " +
                    "Restart app after changing.",
                settings.dspDiagBypass,
            ) { settings.dspDiagBypass = it; bump() }
        }
        item { PlaybackSelfTest(ui) }
        item {
            // v1.1.31: playback timeline — most recent songs played.
            val recent by produceState<List<AudioTrack>>(emptyList(), refresh) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ui.resolve(ui.store.recentTrackIds(10))
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Playback timeline", color = So.Text)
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
                Spacer(Modifier.height(4.dp))
                Text(
                    "Update check: you are on v${BuildConstants.VERSION_NAME}. " +
                        "New builds arrive as APK files from your developer.",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Sonora Pro", color = So.Text)
                Text(
                    "Version ${BuildConstants.VERSION_NAME} • Package ${BuildConstants.APPLICATION_ID}",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Hi-res local playback (FLAC, WAV, ALAC, MP3, OGG, OPUS, M4A) with Internet Archive and Audius catalogs, " +
                        "10-band EQ, ReplayGain and offline downloads. Local-first: your library and history never leave this phone.",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Sources: Internet Archive (archive.org), Audius (audius.co), Jamendo (jamendo.com), LRCLIB (lrclib.net). Playback by AndroidX Media3.",
                    color = So.Muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item { Spacer(Modifier.height((refresh % 2).dp)) }                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                    item { Spacer(Modifier.height((refresh % 2).dp)) }
                }
            }
        }
        }
    }

    if (showLog) {
        val logText by produceState("", showLog, refresh) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                DiagLog.text()
            }
        }
        // v1.1.9 (UI sweep): themed like every other dialog — So
        // surface/title/text, actions in So.Accent (Clear log stays
        // So.Error: it is destructive).
        AlertDialog(
            onDismissRequest = { showLog = false },
            containerColor = So.Surface,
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
            containerColor = So.Surface,
            titleContentColor = So.Text,
            textContentColor = So.Text,
            title = { Text("Open-source licenses") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        """
                        AndroidX Media3 / ExoPlayer 1.11.1 — Apache License 2.0
                        AndroidX Compose, Material 3, Core, Palette — Apache License 2.0
                        Kotlin stdlib & kotlinx.coroutines — Apache License 2.0
                        OkHttp & Okio (Square) — Apache License 2.0
                        Guava (Google) — Apache License 2.0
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

/** One main-heading row on the Settings root (item 14). */
@Composable
private fun SettingsHeadingRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = So.Text, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = So.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Text("›", color = So.Muted, style = MaterialTheme.typography.titleLarge)
    }
}

private fun formatSigned(v: Float): String =
    if (v > 0) "+${trimFloat(v)}" else trimFloat(v)

private fun trimFloat(v: Float): String =
    if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) {
    // v1.1.3: FlowRow instead of a squeezing Row — chips keep their
    // natural width and wrap to a second line whole (the "Dynamic"
    // accent chip used to break mid-word as "Dyn/ami/c" in a Row).
    // Labels are single-line (see SelectChip), so a chip never
    // compresses below its text width.
    androidx.compose.foundation.layout.FlowRow(
        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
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


/**
 * v1.1.5: Playback self-test (Diagnostics & About). Generates a
 * short test tone in the cache dir and plays it through the REAL
 * chain — service start, session connect, setMediaItem, prepare,
 * play — then watches the controller for actual playback (playing
 * flag or an advancing position). The verdict names the failing
 * step in plain text, and every step also lands in the Diagnostics
 * log via the controller/service instrumentation. It tests the
 * LOCAL chain only; streaming sources are not exercised (labelled
 * as such in the UI copy — no fake coverage).
 */
@Composable
private fun PlaybackSelfTest(ui: SonoraUi) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        TextButton(
            enabled = !running,
            onClick = {
                running = true
                result = "Running…"
                scope.launch {
                    try {
                        val file = File(context.cacheDir, "selftest_tone.wav")
                        file.writeBytes(testToneWavBytes())
                        DiagLog.log("selftest", "tone written (${file.length()} bytes), requesting play")
                        val track = AudioTrack(
                            id = "selftest_tone",
                            sourceType = SourceTypes.LOCAL,
                            title = "Playback self-test tone",
                            mediaUri = android.net.Uri.fromFile(file).toString(),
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
                            "FAIL — no playback within 8 s. Open the Diagnostics log: " +
                                "the step trail shows exactly where it stopped " +
                                "(tap → connect → service → play → state)."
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
            "Plays a 3-second test tone through the real playback chain and reports where it stops if it fails. Tests local playback only.",
            color = So.Muted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        result?.let {
            Text(
                it,
                color = if (it.startsWith("PASS")) So.Accent else So.Error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

/** Minimal 16-bit mono WAV: 3 s of 440 Hz sine at 44.1 kHz. */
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
