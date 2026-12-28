package com.sonora.audio.data

import android.content.Context
import android.content.SharedPreferences

/** SharedPreferences-backed settings (spec Section 6, v1 subset + Phase 5 sources). */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("sonora_settings", Context.MODE_PRIVATE)

    init {
        if (!prefs.getBoolean("crossfade_v35_default", false)) {
            prefs.edit()
                .putInt("crossfade_sec", 6)
                .putBoolean("crossfade_v35_default", true)
                .apply()
        }
    }

    var themeMode: String
        get() = prefs.getString("theme_mode", THEME_SYSTEM) ?: THEME_SYSTEM
        set(v) = prefs.edit().putString("theme_mode", v).apply()

    var pureBlack: Boolean
        get() = prefs.getBoolean("pure_black", false)
        set(v) = prefs.edit().putBoolean("pure_black", v).apply()

    var minDurationSec: Int
        get() = prefs.getInt("min_duration_sec", 30)
        set(v) = prefs.edit().putInt("min_duration_sec", v).apply()

    var defaultSpeed: Float
        get() = prefs.getFloat("default_speed", 1.0f)
        set(v) = prefs.edit().putFloat("default_speed", v).apply()

    var gapless: Boolean
        get() = prefs.getBoolean("gapless", true)
        set(v) = prefs.edit().putBoolean("gapless", v).apply()

    // Phase 5 catalog source toggles.
    var sourceLocal: Boolean
        get() = prefs.getBoolean("src_local", true)
        set(v) = prefs.edit().putBoolean("src_local", v).apply()
    var sourceArchive: Boolean
        get() = prefs.getBoolean("src_archive", true)
        set(v) = prefs.edit().putBoolean("src_archive", v).apply()
    var sourceAudius: Boolean
        get() = prefs.getBoolean("src_audius", true)
        set(v) = prefs.edit().putBoolean("src_audius", v).apply()
    var sourceJamendo: Boolean
        get() = prefs.getBoolean("src_jamendo", true)
        set(v) = prefs.edit().putBoolean("src_jamendo", v).apply()
    var sourceSaavn: Boolean
        get() = prefs.getBoolean("src_saavn", true)
        set(v) = prefs.edit().putBoolean("src_saavn", v).apply()

    /**
     * v1.1.18 (Workstream D): the Home suggestion language key
     * (SonoraLogic.SUGGESTION_LANGUAGES). Defaults to Telugu — the
     * pre-v1.1.18 behaviour — on first launch.
     */
    var suggestionLanguageKey: String
        get() = prefs.getString("suggestion_language", "telugu") ?: "telugu"
        set(v) = prefs.edit().putString("suggestion_language", v).apply()

    var audiusHost: String?
        get() = prefs.getString("audius_host", null)
        set(v) = prefs.edit().putString("audius_host", v).apply()
    var saavnMirror: String?
        get() = prefs.getString("saavn_mirror", null)
        set(v) = prefs.edit().putString("saavn_mirror", v).apply()

    // ---- Phase 6: audio engine / DSP ----
    var floatOutput: Boolean
        get() = prefs.getBoolean("float_output", true)
        set(v) = prefs.edit().putBoolean("float_output", v).apply()
    var skipSilence: Boolean
        get() = prefs.getBoolean("skip_silence", false)
        set(v) = prefs.edit().putBoolean("skip_silence", v).apply()
    var crossfadeSec: Int
        get() = prefs.getInt("crossfade_sec", 6)
        set(v) = prefs.edit().putInt("crossfade_sec", v).apply()
    var bitPerfectEnabled: Boolean
        get() = prefs.getBoolean("bitperfect_enabled", false)
        set(v) = prefs.edit().putBoolean("bitperfect_enabled", v).apply()

    var eqEnabled: Boolean
        get() = prefs.getBoolean("eq_enabled", false)
        set(v) = prefs.edit().putBoolean("eq_enabled", v).apply()
    /**
     * v1.1.19: the Equalizer page's overall effects switch, stored
     * per output route. Absent storage uses the route default
     * (Speaker OFF, every other output ON). The legacy eq_enabled
     * key above remains the first card's own 10-band EQ switch, so
     * an upgrade keeps the user's existing card state while the new
     * overall gate starts from the route defaults.
     */
    fun effectsEnabled(route: String): Boolean {
        val key = "eq_effects_enabled_$route"
        val stored = if (prefs.contains(key)) {
            prefs.getBoolean(key, DspLogic.defaultEffectsEnabled(route))
        } else {
            null
        }
        return DspLogic.effectsEnabledForRoute(route, stored)
    }

    fun setEffectsEnabled(route: String, enabled: Boolean) =
        prefs.edit().putBoolean("eq_effects_enabled_$route", enabled).apply()
    /** Current band gains as "g0,g1,..." dB floats (10 values). */
    var eqBandsCsv: String
        get() = prefs.getString("eq_bands", "") ?: ""
        set(v) = prefs.edit().putString("eq_bands", v).apply()
    var eqPresetName: String
        get() = prefs.getString("eq_preset_name", "Flat") ?: "Flat"
        set(v) = prefs.edit().putString("eq_preset_name", v).apply()
    // v1.1.30 Sound Tuner controls (profile + intensity + 3-band tilt).
    var tunerProfile: String
        get() = prefs.getString("tuner_profile", "Flat") ?: "Flat"
        set(v) = prefs.edit().putString("tuner_profile", v).apply()
    var tunerIntensity: Float
        get() = prefs.getFloat("tuner_intensity", 1f)
        set(v) = prefs.edit().putFloat("tuner_intensity", v).apply()
    var tunerBassDb: Float
        get() = prefs.getFloat("tuner_bass", 0f)
        set(v) = prefs.edit().putFloat("tuner_bass", v).apply()
    var tunerMidDb: Float
        get() = prefs.getFloat("tuner_mid", 0f)
        set(v) = prefs.edit().putFloat("tuner_mid", v).apply()
    var tunerTrebleDb: Float
        get() = prefs.getFloat("tuner_treble", 0f)
        set(v) = prefs.edit().putFloat("tuner_treble", v).apply()
    var eqPreampDb: Float
        get() = prefs.getFloat("eq_preamp", 0f)
        set(v) = prefs.edit().putFloat("eq_preamp", v).apply()
    var eqAutoPreamp: Boolean
        get() = prefs.getBoolean("eq_auto_preamp", true)
        set(v) = prefs.edit().putBoolean("eq_auto_preamp", v).apply()
    var eqBassBoost: Int
        get() = prefs.getInt("eq_bass", 0)
        set(v) = prefs.edit().putInt("eq_bass", v).apply()
    var eqVirtualizer: Int
        get() = prefs.getInt("eq_virt", 0)
        set(v) = prefs.edit().putInt("eq_virt", v).apply()
    // v1.1.5 (EQ3 Cards): stereo-stage settings — crossfeed %,
    // limiter on/off (default OFF: preserves the pre-v1.1.5 sound
    // exactly), L/R balance −1..+1 (0 = centre).
    var eqCrossfeed: Int
        get() = prefs.getInt("eq_crossfeed", 0)
        set(v) = prefs.edit().putInt("eq_crossfeed", v).apply()
    var eqLimiter: Boolean
        get() = prefs.getBoolean("eq_limiter", false)
        set(v) = prefs.edit().putBoolean("eq_limiter", v).apply()
    var eqBalance: Float
        get() = prefs.getFloat("eq_balance", 0f)
        set(v) = prefs.edit().putFloat("eq_balance", v).apply()
    var autoSwitchEqRoute: Boolean
        get() = prefs.getBoolean("eq_auto_route", false)
        set(v) = prefs.edit().putBoolean("eq_auto_route", v).apply()
    /** Preset name saved per route ("SPEAKER", "WIRED_HEADSET", "BLUETOOTH", "USB_DAC"); "" = none. */
    fun routePresetName(route: String): String = prefs.getString("eq_route_$route", "") ?: ""
    fun setRoutePresetName(route: String, name: String) =
        prefs.edit().putString("eq_route_$route", name).apply()

    var replayGainMode: String
        get() = prefs.getString("rg_mode", "off") ?: "off"
        set(v) = prefs.edit().putString("rg_mode", v).apply()

    // ---- v1.1.18: Adaptive Hearing + Tone, persisted PER ROUTE ----
    // Keys are suffixed with the route (hearing_SPEAKER_enabled, …)
    // exactly like the per-route preset names above; every save also
    // mirrors to the un-suffixed keys, and a read for a route with
    // nothing stored yet falls back to that mirror — so the profile
    // the user just built is never "lost" on the first route switch,
    // while each route can still diverge afterwards.
    /** v1.1.18 one-time migration: Bass & Stage controls zeroed (see DspRuntime.loadFrom). */
    var bassStageMigratedV1118: Boolean
        get() = prefs.getBoolean("bass_stage_migrated_v1118", false)
        set(v) = prefs.edit().putBoolean("bass_stage_migrated_v1118", v).apply()

    fun hearingState(route: String): HearingProfileState {
        fun bool(key: String, def: Boolean) =
            if (prefs.contains("hearing_${route}_$key")) prefs.getBoolean("hearing_${route}_$key", def)
            else prefs.getBoolean("hearing_$key", def)
        fun str(key: String, def: String) =
            if (prefs.contains("hearing_${route}_$key")) {
                prefs.getString("hearing_${route}_$key", def) ?: def
            } else prefs.getString("hearing_$key", def) ?: def
        fun int(key: String, def: Int) =
            if (prefs.contains("hearing_${route}_$key")) prefs.getInt("hearing_${route}_$key", def)
            else prefs.getInt("hearing_$key", def)
        fun long(key: String, def: Long) =
            if (prefs.contains("hearing_${route}_$key")) prefs.getLong("hearing_${route}_$key", def)
            else prefs.getLong("hearing_$key", def)
        fun bands(key: String, count: Int): List<Float> {
            val csv = str(key, "")
            val parts = csv.split(",").mapNotNull { it.toFloatOrNull() }
            return List(count) { i -> parts.getOrElse(i) { 0f } }
        }
        return HearingProfileState(
            enabled = bool("enabled", false),
            source = str("source", ""),
            leftBands = bands("left", 10),
            rightBands = bands("right", 10),
            leftLifts = bands("llifts", 7),
            rightLifts = bands("rlifts", 7),
            clearSoft = str("clearsoft", DspLogic.CLEAR_SOFT_NONE),
            testLeftLifts = bands("tllifts", 7),
            testRightLifts = bands("trlifts", 7),
            testTakenMs = long("date", 0L),
            toneBassTreble = int("tone_bt", 0).coerceIn(-50, 50),
            toneInstrumentVocal = int("tone_iv", 0).coerceIn(-50, 50),
            strengthPct = int("strength", 100).coerceIn(25, 100),
        )
    }

    fun saveHearingState(route: String, s: HearingProfileState) {
        val e = prefs.edit()
        fun put(suffix: String) {
            e.putBoolean("hearing_${suffix}enabled", s.enabled)
            e.putString("hearing_${suffix}source", s.source)
            e.putString("hearing_${suffix}left", s.leftBands.joinToString(",") { it.toString() })
            e.putString("hearing_${suffix}right", s.rightBands.joinToString(",") { it.toString() })
            e.putString("hearing_${suffix}llifts", s.leftLifts.joinToString(",") { it.toString() })
            e.putString("hearing_${suffix}rlifts", s.rightLifts.joinToString(",") { it.toString() })
            e.putString("hearing_${suffix}clearsoft", s.clearSoft)
            e.putString("hearing_${suffix}tllifts", s.testLeftLifts.joinToString(",") { it.toString() })
            e.putString("hearing_${suffix}trlifts", s.testRightLifts.joinToString(",") { it.toString() })
            e.putLong("hearing_${suffix}date", s.testTakenMs)
            e.putInt("hearing_${suffix}tone_bt", s.toneBassTreble.coerceIn(-50, 50))
            e.putInt("hearing_${suffix}tone_iv", s.toneInstrumentVocal.coerceIn(-50, 50))
            e.putInt("hearing_${suffix}strength", s.strengthPct.coerceIn(25, 100))
        }
        put("${route}_")
        put("") // mirror: the fallback copy for routes never saved
        e.apply()
    }
    var replayGainPreampDb: Float
        get() = prefs.getFloat("rg_preamp", 0f)
        set(v) = prefs.edit().putFloat("rg_preamp", v).apply()

    fun eqBands(): FloatArray {
        val parts = eqBandsCsv.split(",").mapNotNull { it.toFloatOrNull() }
        val out = FloatArray(10)
        parts.forEachIndexed { i, v -> if (i < 10) out[i] = v }
        return out
    }
    fun setEqBands(bands: FloatArray) {
        eqBandsCsv = bands.joinToString(",") { it.toString() }
    }

    // ---- Phase 7/8: library, cache, appearance ----
    var ignoreShortFolders: Boolean
        get() = prefs.getBoolean("ignore_short_folders", false)
        set(v) = prefs.edit().putBoolean("ignore_short_folders", v).apply()
    var offlineOnly: Boolean
        get() = prefs.getBoolean("offline_only", false)
        set(v) = prefs.edit().putBoolean("offline_only", v).apply()
    var wifiOnlyCache: Boolean
        get() = prefs.getBoolean("wifi_only_cache", true)
        set(v) = prefs.edit().putBoolean("wifi_only_cache", v).apply()
    // v1.1.31 gap-fix settings.
    var dataSaver: Boolean
        get() = prefs.getBoolean("data_saver", false)
        set(v) = prefs.edit().putBoolean("data_saver", v).apply()
    var autoplaySimilar: Boolean
        get() = prefs.getBoolean("autoplay_similar", true)
        set(v) = prefs.edit().putBoolean("autoplay_similar", v).apply()
    var librarySort: String
        get() = prefs.getString("library_sort", "az") ?: "az"
        set(v) = prefs.edit().putString("library_sort", v).apply()
    // v1.1.32: pull-to-refresh count feeding the trending
    // rotation seed; persisted so rotation keeps advancing
    // across restarts instead of repeating the same sequence.
    var trendingRefreshCount: Int
        get() = prefs.getInt("trending_refresh_count", 0)
        set(v) = prefs.edit().putInt("trending_refresh_count", v).apply()
    var streamCacheLimitMb: Int
        get() = prefs.getInt("stream_cache_mb", 250)
        set(v) = prefs.edit().putInt("stream_cache_mb", v).apply()
    /** v1.1.3 (item 13): wipe true caches when the app task is swiped away. Default OFF. */
    var clearCacheOnClose: Boolean
        get() = prefs.getBoolean("clear_cache_on_close", false)
        set(v) = prefs.edit().putBoolean("clear_cache_on_close", v).apply()
    /**
     * v1.1.12 (BUG 1): a clear-on-close wipe was started but its
     * completion was never recorded (process died mid-wipe). Set
     * when a wipe launches, cleared when it finishes; the next
     * PlaybackService.onCreate completes an interrupted wipe.
     */
    var cacheWipePending: Boolean
        get() = prefs.getBoolean("cache_wipe_pending", false)
        set(v) = prefs.edit().putBoolean("cache_wipe_pending", v).apply()
    var accentName: String
        get() = prefs.getString("accent", "green") ?: "green"
        set(v) = prefs.edit().putString("accent", v).apply()
    var showFormatBadges: Boolean
        get() = prefs.getBoolean("show_badges", true)
        set(v) = prefs.edit().putBoolean("show_badges", v).apply()
    /** v1.1.21: app motion style — "smooth", "reduced", or "off". */
    var motionMode: String
        get() = prefs.getString("motion_mode", MOTION_SMOOTH) ?: MOTION_SMOOTH
        set(v) = prefs.edit().putString("motion_mode", v).apply()
    /** v1.1.21: compact track rows in lists. */
    var compactLists: Boolean
        get() = prefs.getBoolean("compact_lists", false)
        set(v) = prefs.edit().putBoolean("compact_lists", v).apply()
    /** v1.1.21: show the thin progress bar under the mini player. */
    var miniPlayerProgress: Boolean
        get() = prefs.getBoolean("mini_player_progress", true)
        set(v) = prefs.edit().putBoolean("mini_player_progress", v).apply()
    /** v1.1.21: keep the screen awake while music is playing. */
    var keepScreenOnWhilePlaying: Boolean
        get() = prefs.getBoolean("keep_screen_on_playing", false)
        set(v) = prefs.edit().putBoolean("keep_screen_on_playing", v).apply()
    /** v1.1.22: tab shown on app start — "home", "search", or "library". */
    var startupTab: String
        get() = prefs.getString("startup_tab", "home") ?: "home"
        set(v) = prefs.edit().putString("startup_tab", v).apply()
    /** v1.1.22: app text size — "small", "default", or "large". */
    var textSizeMode: String
        get() = prefs.getString("text_size_mode", "default") ?: "default"
        set(v) = prefs.edit().putString("text_size_mode", v).apply()
    /** v1.1.22: list/card artwork shape — "rounded", "square", or "circle". */
    var artworkShape: String
        get() = prefs.getString("artwork_shape", "rounded") ?: "rounded"
        set(v) = prefs.edit().putString("artwork_shape", v).apply()
    /** v1.1.22: show the suggestion-language chips on Home. */
    var showLanguageChips: Boolean
        get() = prefs.getBoolean("show_language_chips", true)
        set(v) = prefs.edit().putBoolean("show_language_chips", v).apply()
    /** v1.1.22: playlist grid columns — "2" or "3". */
    var gridColumnsMode: String
        get() = prefs.getString("grid_columns", "2") ?: "2"
        set(v) = prefs.edit().putString("grid_columns", v).apply()
    /** v1.1.22: Library opens on — "songs" or "offline". */
    var libraryStartSection: String
        get() = prefs.getString("library_start_section", "songs") ?: "songs"
        set(v) = prefs.edit().putString("library_start_section", v).apply()
    /** v1.1.22: show the Recently played rail on Home. */
    var showRecentOnHome: Boolean
        get() = prefs.getBoolean("show_recent_home", true)
        set(v) = prefs.edit().putBoolean("show_recent_home", v).apply()
    /** v1.1.22: show the Liked Songs rail on Home. */
    var showLikedOnHome: Boolean
        get() = prefs.getBoolean("show_liked_home", true)
        set(v) = prefs.edit().putBoolean("show_liked_home", v).apply()
    /** v1.1.22: app font family — "sans", "serif", or "mono". */
    var fontFamilyMode: String
        get() = prefs.getString("font_family_mode", "sans") ?: "sans"
        set(v) = prefs.edit().putString("font_family_mode", v).apply()
    /** v1.1.22: show text labels under the bottom-bar icons. */
    var showBottomLabels: Boolean
        get() = prefs.getBoolean("show_bottom_labels", true)
        set(v) = prefs.edit().putBoolean("show_bottom_labels", v).apply()
    /** v1.1.22: show the Offline songs rail on Home. */
    var showOfflineOnHome: Boolean
        get() = prefs.getBoolean("show_offline_home", true)
        set(v) = prefs.edit().putBoolean("show_offline_home", v).apply()
    /** v1.1.23: show the Your playlists section on Home. */
    var showYourPlaylistsOnHome: Boolean
        get() = prefs.getBoolean("show_your_playlists_home", true)
        set(v) = prefs.edit().putBoolean("show_your_playlists_home", v).apply()
    /** v1.1.23: show the Trending Songs rail on Home. */
    var showTrendingOnHome: Boolean
        get() = prefs.getBoolean("show_trending_home", true)
        set(v) = prefs.edit().putBoolean("show_trending_home", v).apply()
    /** v1.1.23: show Playlists by Mood on Home. */
    var showMoodsOnHome: Boolean
        get() = prefs.getBoolean("show_moods_home", true)
        set(v) = prefs.edit().putBoolean("show_moods_home", v).apply()
    /** v1.1.23: show recent searches on Search. */
    var showRecentSearches: Boolean
        get() = prefs.getBoolean("show_recent_searches", true)
        set(v) = prefs.edit().putBoolean("show_recent_searches", v).apply()
    /** v1.1.23: show the artist name in list rows. */
    var showArtistInLists: Boolean
        get() = prefs.getBoolean("show_artist_lists", true)
        set(v) = prefs.edit().putBoolean("show_artist_lists", v).apply()
    /** v1.1.23: show the duration in list rows. */
    var showDurationInLists: Boolean
        get() = prefs.getBoolean("show_duration_lists", true)
        set(v) = prefs.edit().putBoolean("show_duration_lists", v).apply()
    /** v1.1.23: show text labels under the player action icons. */
    var showPlayerActionLabels: Boolean
        get() = prefs.getBoolean("show_player_action_labels", true)
        set(v) = prefs.edit().putBoolean("show_player_action_labels", v).apply()
    /** v1.1.23: swipe artwork / mini-player sideways to skip. */
    var artworkSwipeEnabled: Boolean
        get() = prefs.getBoolean("artwork_swipe", true)
        set(v) = prefs.edit().putBoolean("artwork_swipe", v).apply()
    /** v1.1.23: show artwork in the mini player. */
    var showMiniPlayerArtwork: Boolean
        get() = prefs.getBoolean("show_mini_player_artwork", true)
        set(v) = prefs.edit().putBoolean("show_mini_player_artwork", v).apply()
    /** Pro UI: glass card finish — "frosted", "subtle", or "crystal". */
    var glassStyle: String
        get() = prefs.getString("glass_style", "frosted") ?: "frosted"
        set(v) = prefs.edit().putString("glass_style", v).apply()
    /** Pro UI: glass card surface opacity multiplier (0.25f..0.92f). */
    var glassOpacity: Float
        get() = prefs.getFloat("glass_opacity", 0.58f).coerceIn(0.25f, 0.92f)
        set(v) = prefs.edit().putFloat("glass_opacity", v.coerceIn(0.25f, 0.92f)).apply()
    /** Pro UI: subtle ambient accent backdrop glow behind screens. */
    var ambientGlowEnabled: Boolean
        get() = prefs.getBoolean("ambient_glow", true)
        set(v) = prefs.edit().putBoolean("ambient_glow", v).apply()
    /** Pro UI: navigation bar style — "pill" (floating glass pill) or "docked". */
    var navBarStyle: String
        get() = prefs.getString("nav_bar_style", "pill") ?: "pill"
        set(v) = prefs.edit().putString("nav_bar_style", v).apply()
    /** Pro UI: card corner style — "rounded", "soft", or "sharp". */
    var cardCornerStyle: String
        get() = prefs.getString("card_corner_style", "rounded") ?: "rounded"
        set(v) = prefs.edit().putString("card_corner_style", v).apply()
    /** Pro UI: Now Playing screen backdrop — "dynamic", "glass", or "minimal". */
    var nowPlayingBackdrop: String
        get() = prefs.getString("np_backdrop", "dynamic") ?: "dynamic"
        set(v) = prefs.edit().putString("np_backdrop", v).apply()
    /** Pro UI: tactile haptic feedback on sliders, toggles, and player actions. */
    var hapticsEnabled: Boolean
        get() = prefs.getBoolean("haptics_enabled", true)
        set(v) = prefs.edit().putBoolean("haptics_enabled", v).apply()
    /** v1.1.6 (forensic bisect): when ON, PlaybackService builds its player with the
     * default Media3 audio sink (custom DSP chain + audiofx skipped). Read once at
     * service onCreate — restart the app after changing. Default OFF. */
    var dspDiagBypass: Boolean
        get() = prefs.getBoolean("dsp_diag_bypass", false)
        set(v) = prefs.edit().putBoolean("dsp_diag_bypass", v).apply()

    // ---- v1.1.10: Home name badge (Settings → Name Badge) ----
    // Every option of the badge sub-screen persists here; the
    // defaults reproduce the shipped v1.1.9 M2 look exactly, so an
    // untouched install renders identically.
    var badgeText: String
        get() = prefs.getString("badge_text", "Sai Teja") ?: "Sai Teja"
        set(v) = prefs.edit().putString("badge_text", v).apply()
    var badgeFontKey: String
        get() = prefs.getString("badge_font", "sans") ?: "sans"
        set(v) = prefs.edit().putString("badge_font", v).apply()
    var badgeWeightKey: String
        get() = prefs.getString("badge_weight", "bold") ?: "bold"
        set(v) = prefs.edit().putString("badge_weight", v).apply()
    var badgeItalic: Boolean
        get() = prefs.getBoolean("badge_italic", false)
        set(v) = prefs.edit().putBoolean("badge_italic", v).apply()
    var badgeSizeSp: Float
        get() = prefs.getFloat("badge_size_sp", 22f)
        set(v) = prefs.edit().putFloat("badge_size_sp", v).apply()
    var badgeLetterSpacingSp: Float
        get() = prefs.getFloat("badge_spacing_sp", 0f)
        set(v) = prefs.edit().putFloat("badge_spacing_sp", v).apply()
    var badgeColorMode: String
        get() = prefs.getString("badge_color_mode", SonoraLogic.BADGE_COLOR_RAINBOW)
            ?: SonoraLogic.BADGE_COLOR_RAINBOW
        set(v) = prefs.edit().putString("badge_color_mode", v).apply()
    var badgeSingleArgb: Long
        get() = prefs.getLong("badge_color_single", 0xFFFFCA28)
        set(v) = prefs.edit().putLong("badge_color_single", v).apply()
    var badgeGradStartArgb: Long
        get() = prefs.getLong("badge_grad_start", 0xFFFF7043)
        set(v) = prefs.edit().putLong("badge_grad_start", v).apply()
    var badgeGradEndArgb: Long
        get() = prefs.getLong("badge_grad_end", 0xFFAB47BC)
        set(v) = prefs.edit().putLong("badge_grad_end", v).apply()
    var badgeGlowEnabled: Boolean
        get() = prefs.getBoolean("badge_glow_on", true)
        set(v) = prefs.edit().putBoolean("badge_glow_on", v).apply()
    var badgeGlowIntensity: Float
        get() = prefs.getFloat("badge_glow_intensity", 1.0f)
        set(v) = prefs.edit().putFloat("badge_glow_intensity", v).apply()
    var badgeGlowRadius: Float
        get() = prefs.getFloat("badge_glow_radius", 18f)
        set(v) = prefs.edit().putFloat("badge_glow_radius", v).apply()
    var badgeGlowColorMode: String
        get() = prefs.getString("badge_glow_color_mode", SonoraLogic.BADGE_GLOW_MATCH)
            ?: SonoraLogic.BADGE_GLOW_MATCH
        set(v) = prefs.edit().putString("badge_glow_color_mode", v).apply()
    var badgeGlowArgb: Long
        get() = prefs.getLong("badge_glow_color", 0xFFFFCA28)
        set(v) = prefs.edit().putLong("badge_glow_color", v).apply()
    var badgeAnimMode: String
        get() = prefs.getString("badge_anim_mode", SonoraLogic.BADGE_ANIM_BREATHE)
            ?: SonoraLogic.BADGE_ANIM_BREATHE
        set(v) = prefs.edit().putString("badge_anim_mode", v).apply()
    var badgeAnimDurationMs: Int
        get() = prefs.getInt("badge_anim_ms", 2600)
        set(v) = prefs.edit().putInt("badge_anim_ms", v).apply()

    // ---- v1.1.18 (Workstream C): badge expansion keys ----
    // Defaults in every getter reproduce the pre-v1.1.18 look, so
    // an untouched install renders identically.
    var badgeCaseMode: String
        get() = prefs.getString("badge_case", SonoraLogic.BADGE_CASE_ASIS)
            ?: SonoraLogic.BADGE_CASE_ASIS
        set(v) = prefs.edit().putString("badge_case", v).apply()
    var badgeRainbowPalette: String
        get() = prefs.getString("badge_palette", SonoraLogic.BADGE_PALETTE_CLASSIC)
            ?: SonoraLogic.BADGE_PALETTE_CLASSIC
        set(v) = prefs.edit().putString("badge_palette", v).apply()
    var badgeRainbowReverse: Boolean
        get() = prefs.getBoolean("badge_reverse", false)
        set(v) = prefs.edit().putBoolean("badge_reverse", v).apply()
    var badgeGradDirection: String
        get() = prefs.getString("badge_grad_dir", SonoraLogic.BADGE_GRAD_HORIZONTAL)
            ?: SonoraLogic.BADGE_GRAD_HORIZONTAL
        set(v) = prefs.edit().putString("badge_grad_dir", v).apply()
    var badgeOutlineEnabled: Boolean
        get() = prefs.getBoolean("badge_outline_on", false)
        set(v) = prefs.edit().putBoolean("badge_outline_on", v).apply()
    var badgeOutlineWidth: Float
        get() = prefs.getFloat("badge_outline_w", 1.5f)
        set(v) = prefs.edit().putFloat("badge_outline_w", v).apply()
    var badgeShadowEnabled: Boolean
        get() = prefs.getBoolean("badge_shadow_on", false)
        set(v) = prefs.edit().putBoolean("badge_shadow_on", v).apply()
    var badgeShadowStrength: Float
        get() = prefs.getFloat("badge_shadow_s", 0.5f)
        set(v) = prefs.edit().putFloat("badge_shadow_s", v).apply()
    var badgeHomeAlign: String
        get() = prefs.getString("badge_align", SonoraLogic.BADGE_ALIGN_CENTRE)
            ?: SonoraLogic.BADGE_ALIGN_CENTRE
        set(v) = prefs.edit().putString("badge_align", v).apply()
    var badgeUnderline: Boolean
        get() = prefs.getBoolean("badge_underline", false)
        set(v) = prefs.edit().putBoolean("badge_underline", v).apply()
    var badgeOpacity: Float
        get() = prefs.getFloat("badge_opacity", 1.0f)
        set(v) = prefs.edit().putFloat("badge_opacity", v).apply()

    /** The badge configuration as one value (Home + preview read this). */
    fun badgeConfig(): SonoraLogic.BadgeConfig = SonoraLogic.BadgeConfig(
        text = badgeText,
        fontKey = badgeFontKey,
        weightKey = badgeWeightKey,
        italic = badgeItalic,
        sizeSp = badgeSizeSp,
        letterSpacingSp = badgeLetterSpacingSp,
        colorMode = badgeColorMode,
        singleArgb = badgeSingleArgb,
        gradStartArgb = badgeGradStartArgb,
        gradEndArgb = badgeGradEndArgb,
        glowEnabled = badgeGlowEnabled,
        glowIntensity = badgeGlowIntensity,
        glowRadius = badgeGlowRadius,
        glowColorMode = badgeGlowColorMode,
        glowArgb = badgeGlowArgb,
        animMode = badgeAnimMode,
        animDurationMs = badgeAnimDurationMs,
        caseMode = badgeCaseMode,
        rainbowPalette = badgeRainbowPalette,
        rainbowReverse = badgeRainbowReverse,
        gradDirection = badgeGradDirection,
        outlineEnabled = badgeOutlineEnabled,
        outlineWidth = badgeOutlineWidth,
        shadowEnabled = badgeShadowEnabled,
        shadowStrength = badgeShadowStrength,
        homeAlign = badgeHomeAlign,
        underline = badgeUnderline,
        opacity = badgeOpacity,
    )

    /** Persists a whole badge configuration in a single SharedPreferences transaction. */
    fun saveBadgeConfig(c: SonoraLogic.BadgeConfig) {
        prefs.edit()
            .putString("badge_text", c.text)
            .putString("badge_font", c.fontKey)
            .putString("badge_weight", c.weightKey)
            .putBoolean("badge_italic", c.italic)
            .putFloat("badge_size_sp", c.sizeSp)
            .putFloat("badge_spacing_sp", c.letterSpacingSp)
            .putString("badge_color_mode", c.colorMode)
            .putLong("badge_color_single", c.singleArgb)
            .putLong("badge_grad_start", c.gradStartArgb)
            .putLong("badge_grad_end", c.gradEndArgb)
            .putBoolean("badge_glow_on", c.glowEnabled)
            .putFloat("badge_glow_intensity", c.glowIntensity)
            .putFloat("badge_glow_radius", c.glowRadius)
            .putString("badge_glow_color_mode", c.glowColorMode)
            .putLong("badge_glow_color", c.glowArgb)
            .putString("badge_anim_mode", c.animMode)
            .putInt("badge_anim_ms", c.animDurationMs)
            .putString("badge_case", c.caseMode)
            .putString("badge_palette", c.rainbowPalette)
            .putBoolean("badge_reverse", c.rainbowReverse)
            .putString("badge_grad_dir", c.gradDirection)
            .putBoolean("badge_outline_on", c.outlineEnabled)
            .putFloat("badge_outline_w", c.outlineWidth)
            .putBoolean("badge_shadow_on", c.shadowEnabled)
            .putFloat("badge_shadow_s", c.shadowStrength)
            .putString("badge_align", c.homeAlign)
            .putBoolean("badge_underline", c.underline)
            .putFloat("badge_opacity", c.opacity)
            .apply()
    }

    /** "Reset to default" on the badge sub-screen: drops every badge key. */
    fun resetBadge() {
        prefs.edit()
            .remove("badge_text").remove("badge_font").remove("badge_weight")
            .remove("badge_italic").remove("badge_size_sp").remove("badge_spacing_sp")
            .remove("badge_color_mode").remove("badge_color_single")
            .remove("badge_grad_start").remove("badge_grad_end")
            .remove("badge_glow_on").remove("badge_glow_intensity")
            .remove("badge_glow_radius").remove("badge_glow_color_mode")
            .remove("badge_glow_color").remove("badge_anim_mode")
            .remove("badge_anim_ms")
            .remove("badge_case").remove("badge_palette").remove("badge_reverse")
            .remove("badge_grad_dir").remove("badge_outline_on")
            .remove("badge_outline_w").remove("badge_shadow_on")
            .remove("badge_shadow_s").remove("badge_align")
            .remove("badge_underline").remove("badge_opacity")
            .apply()
    }

    companion object {
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        const val THEME_SYSTEM = "system"
        const val MOTION_SMOOTH = "smooth"
        const val MOTION_REDUCED = "reduced"
        const val MOTION_OFF = "off"
    }
}
