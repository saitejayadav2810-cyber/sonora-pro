package com.sonora.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.sync.withLock
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.LocalStore
import com.sonora.audio.data.MediaStoreScanner
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import com.sonora.audio.player.PlayerController
import com.sonora.audio.remote.ArchiveSource
import com.sonora.audio.remote.AudiusSource
import com.sonora.audio.remote.JamendoSource
import com.sonora.audio.remote.LocalSource
import com.sonora.audio.remote.MusicRepository
import com.sonora.audio.remote.SaavnSource
import com.sonora.audio.ui.AlbumDetailScreen
import com.sonora.audio.ui.AmbientGlowBackdrop
import com.sonora.audio.ui.ArtistDetailScreen
import com.sonora.audio.ui.AudioInfoDialog
import com.sonora.audio.ui.EmptyErrorState
import com.sonora.audio.ui.GlassSurface
import com.sonora.audio.ui.HomeScreen
import com.sonora.audio.ui.SectionHeader
import com.sonora.audio.ui.ShimmerList
import com.sonora.audio.ui.LibraryScreen
import com.sonora.audio.ui.MiniPlayer
import com.sonora.audio.ui.NowPlayingScreen
import com.sonora.audio.ui.PlaylistDetailScreen
import com.sonora.audio.ui.QueueSheet
import com.sonora.audio.ui.SearchScreen
import com.sonora.audio.ui.SettingsScreen
import com.sonora.audio.ui.So
import com.sonora.audio.ui.SonoraTheme
import com.sonora.audio.ui.SonoraUi
import com.sonora.audio.ui.TrackOptionsSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.1.9 (AUDIT P1-1): refreshes every Saavn track's stream URL in
 * [tracks] concurrently (signed CDN links go stale); all other
 * sources pass through untouched. A failed refresh keeps the
 * original track — the error-time retry in PlayerController is the
 * second line of defence.
 */
private suspend fun refreshAllSaavnTracks(
    repository: MusicRepository,
    tracks: List<AudioTrack>,
): List<AudioTrack> = coroutineScope {
    tracks.map { track ->
        async {
            if (track.sourceType == com.sonora.audio.data.SourceTypes.SAAVN) {
                runCatching { repository.refreshStreamTrack(track) }.getOrDefault(track)
            } else {
                track
            }
        }
    }.awaitAll()
}

/** Hand-wired dependency container (no Hilt — see README deviations). */
class AppContainer private constructor(context: Context) {
    private val appContext = context.applicationContext
    val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate,
    )
    val settings = SettingsStore(appContext)
    val store = LocalStore.get(appContext)
    val localSource = LocalSource()
    val repository = MusicRepository(
        local = localSource,
        archive = ArchiveSource(),
        jamendo = JamendoSource(),
        audius = AudiusSource(settings),
        saavn = SaavnSource(settings),
        settings = settings,
    )
    val controller = PlayerController(appContext, settings)
    val cacheManager = com.sonora.audio.data.CacheManager(appContext, store, settings)
    val routeMonitor = com.sonora.audio.player.AudioRouteMonitor(appContext, settings, store)

    private val savedPayloadUris = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val persistMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile var onUiRefresh: (() -> Unit)? = null

    fun persistQueue() {
        val q = controller.queue.value
        val idx = controller.currentIndex.value
        val pos = controller.currentPositionMs()
        val explicitClear = q.isEmpty() && controller.consumeQueueCleared()
        appScope.launch(Dispatchers.IO) {
            persistMutex.withLock {
                if (q.isEmpty()) {
                    if (explicitClear) {
                        store.clearQueue()
                        savedPayloadUris.clear()
                    }
                    return@withLock
                }
                store.saveQueue(SonoraLogic.serializeQueue(q.map { it.id }, idx, pos))
                val toSave = q.filter { savedPayloadUris[it.id] != it.mediaUri }
                if (toSave.isNotEmpty()) {
                    store.saveTrackPayloads(toSave)
                    toSave.forEach { savedPayloadUris[it.id] = it.mediaUri }
                }
            }
        }
    }

    init {
        com.sonora.audio.player.DspRuntime.loadFrom(settings)
        // Downloaded tracks play from their local file (Phase 7).
        controller.cachedUriFor = { track -> cacheManager.cachedUri(track) }
        // v1.1.9 (AUDIT P1-1): the controller re-resolves stale
        // Saavn stream URLs at single-item start and at playback
        // error time through the repository.
        // v1.1.17: the plain refresher is freshness-aware (a URL
        // fetched within the window returns with no network call);
        // the error path gets the FORCED variant, so a link that
        // just failed is re-resolved even when its stamp is young.
        com.sonora.audio.data.DtoMappers.dataSaver = settings.dataSaver
        controller.trackRefresher = { track -> repository.refreshStreamTrack(track) }
        controller.trackForceRefresher = { track -> repository.refreshStreamTrack(track, force = true) }
        controller.onTrackStarted = { track ->
            // v1.1.9 (AUDIT P1-8): history writes leave the main thread.
            appScope.launch(Dispatchers.IO) { store.recordPlay(track) }
            persistQueue()
            // ReplayGain tags for the DSP chain (local files only).
            appScope.launch {
                val rg = withContext(Dispatchers.IO) {
                    com.sonora.audio.data.TagReader.readReplayGain(appContext, track)
                }
                com.sonora.audio.player.DspRuntime.currentReplayGain = rg
                com.sonora.audio.data.DiagLog.log(
                    "playback",
                    "Now playing ${track.title} (${track.sourceType})" +
                        (rg?.let { " RG track ${it.trackGainDb} dB" } ?: ""),
                )
            }
            onUiRefresh?.invoke()
        }
        controller.onQueueChanged = { persistQueue() }
        // v1.1.31: autoplay similar — at true queue end, append
        // trending songs and continue (Settings toggle, default ON).
        controller.onQueueEnded = {
            appScope.launch {
                val trending = runCatching {
                    repository.trendingCarousel(SourceTypes.SAAVN)
                }.getOrNull().orEmpty()
                val existing = controller.queue.value.map { it.id }.toSet()
                val fresh = trending.filter { it.id !in existing }.take(20)
                if (fresh.isNotEmpty()) {
                    controller.addAllToQueue(fresh)
                    controller.setContextLabel("Autoplay · Trending")
                    controller.next()
                    com.sonora.audio.data.DiagLog.log(
                        "player", "autoplay similar: appended ${fresh.size} trending songs",
                    )
                }
            }
        }
    }

    companion object {
        @Volatile private var instance: AppContainer? = null
        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context.applicationContext).also { instance = it }
            }
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // v1.1.10: a genuine launch clears the swipe-stop latch, so
        // the controller may start/connect the service again. (The
        // latch exists only to stop the disconnect auto-reconnect
        // from reviving the service after a Recents swipe.)
        com.sonora.audio.player.PlaybackService.swipedAway = false
        val container = AppContainer.get(this)
        setContent { SonoraRoot(container) }
    }

    override fun onDestroy() {
        val container = AppContainer.get(this)
        if (isFinishing && !container.controller.hasActivePlayback()) {
            container.controller.release()
            container.routeMonitor.stop()
        }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND ||
            level == TRIM_MEMORY_RUNNING_LOW ||
            level == TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            com.sonora.audio.ui.ArtworkCache.clear()
        }
    }
}

private fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun audioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT < 29) {
        arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
    } else {
        arrayOf(audioPermission())
    }

@Composable
private fun MainActivity.SonoraRoot(container: AppContainer) {
    val settings = container.settings
    val store = container.store
    val controller = container.controller
    val scope = rememberCoroutineScope()
    // v1.1.18 (Workstream B): the onPlay background URL-refresh pass
    // is a single owned job — a newer play tap cancels the old pass.
    var bgRefreshJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val snackbar = remember { SnackbarHostState() }

    var themeMode by remember { mutableStateOf(settings.themeMode) }
    var pureBlack by remember { mutableStateOf(settings.pureBlack) }
    val systemDark = isSystemInDarkTheme()
    // Pure resolution (unit-tested): mode wins over system; "system"
    // follows the live system value, so a system flip while the app
    // is open recolours instantly.
    val darkTheme = SonoraLogic.resolveDarkTheme(themeMode, systemDark)

    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var allTracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val bump = { version++ }

    val localTracks = remember(allTracks, version) {
        val byDuration = SonoraLogic.filterByDuration(allTracks, settings.minDurationSec)
        if (settings.ignoreShortFolders) {
            byDuration.filter {
                !com.sonora.audio.data.DspLogic.isShortContentFolder(it.folderPath)
            }
        } else {
            byDuration
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        permissionGranted = grants[audioPermission()] == true ||
            ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED
    }

    // v1.1.25: ask for the notification permission once on
    // Android 13+. Without it the media notification — and with
    // it the lockscreen / shade playback controls — never shows
    // on a fresh install, even though playback itself works.
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this@SonoraRoot, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    fun scan() {
        if (!permissionGranted || scanning) return
        scanning = true
        scope.launch {
            val found = withContext(Dispatchers.IO) { MediaStoreScanner.scan(this@SonoraRoot) }
            allTracks = found
            container.localSource.updateTracks(
                SonoraLogic.filterByDuration(found, settings.minDurationSec),
            )
            scanning = false
            bump()
        }
    }

    var searchTrendingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    LaunchedEffect(Unit) {
        val appFilesDir = this@SonoraRoot.applicationContext.filesDir
        // v1.1.9 (AUDIT P2-8): an interrupted download leaves a
        // DOWNLOADING record + a .part file behind; reconcile both
        // once at startup.
        container.appScope.launch(Dispatchers.IO) { container.cacheManager.reconcileStaleDownloads() }
        // v1.1.17: karaoke was REMOVED — reclaim any leftover karaoke dir once on IO.
        container.appScope.launch(Dispatchers.IO) {
            val dir = java.io.File(appFilesDir, "karaoke")
            if (dir.exists()) {
                val bytes = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                if (dir.deleteRecursively()) {
                    com.sonora.audio.data.DiagLog.log(
                        "cleanup",
                        "karaoke removed in v1.1.17: leftover karaoke data deleted, $bytes bytes reclaimed",
                    )
                }
            }
        }
        container.routeMonitor.start()
        com.sonora.audio.data.DiagLog.log("app", "Sonora Pro ${BuildConstants.VERSION_NAME} started")
        controller.connect()
        scope.launch {
            controller.messages.collect { msg -> snackbar.showSnackbar(msg) }
        }
        while (true) {
            delay(5_000)
            if (controller.isPlaying.value) container.persistQueue()
        }
    }

    // v1.1.9 (AUDIT P1-3): queue restore is keyed on BOTH the saved
    // payload being resolvable AND a live controller connection
    // (connectedGeneration) — whichever lands last triggers it.
    // No local-scan precondition (saved payloads alone can restore),
    // no fixed retry loop, and the saved index is remapped by track
    // ID after unresolvable ids drop out, so the restored current
    // song is the saved one, not a positional neighbour.
    var restoreAttempted by remember { mutableStateOf(false) }
    val connectedGen by controller.connectedGeneration.collectAsState()
    LaunchedEffect(connectedGen, allTracks, scanning) {
        if (restoreAttempted || connectedGen == 0) return@LaunchedEffect
        if (controller.queue.value.isNotEmpty()) {
            restoreAttempted = true
            return@LaunchedEffect
        }
        val saved = withContext(Dispatchers.IO) {
            SonoraLogic.parseQueue(store.queuePayload())
        }
        if (saved == null || saved.trackIds.isEmpty()) {
            restoreAttempted = true
            return@LaunchedEffect
        }
        if (allTracks.isEmpty() && scanning) return@LaunchedEffect
        restoreAttempted = true
        val byId = allTracks.associateBy { it.id }
        val resolved = withContext(Dispatchers.IO) {
            saved.trackIds.mapNotNull { id -> byId[id] ?: store.trackPayload(id) }
        }
        if (resolved.isEmpty()) return@LaunchedEffect
        val newIndex = SonoraLogic.remapRestoredIndex(
            saved.trackIds, saved.currentIndex, resolved.map { it.id },
        )
        if (newIndex < 0) return@LaunchedEffect
        // Every Saavn track in the restored queue may carry a stale
        // signed URL — refresh them all, concurrently (P1-1).
        val finalTracks = refreshAllSaavnTracks(container.repository, resolved)
        com.sonora.audio.data.DiagLog.log(
            "app",
            "queue restore: ${finalTracks.size} of ${saved.trackIds.size} tracks, " +
                "index ${saved.currentIndex} -> $newIndex",
        )
        controller.restoreQueue(finalTracks, newIndex, saved.positionMs)
    }

    DisposableEffect(Unit) {
        container.cacheManager.onChanged = { bump() }
        container.onUiRefresh = { bump() }
        controller.onConnected = { controller.flushPending() }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> container.persistQueue()
                // v1.1.9 (AUDIT P0-1 fix shape 3): returning to the
                // app validates the session — a controller that died
                // while backgrounded is rebuilt here, not discovered
                // dead at the next play tap.
                Lifecycle.Event.ON_START -> controller.ensureConnected("ON_START")
                Lifecycle.Event.ON_RESUME -> {
                    controller.ensureConnected("ON_RESUME")
                    bump()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            container.cacheManager.onChanged = null
            container.onUiRefresh = null
            controller.onConnected = null
        }
    }

    LaunchedEffect(permissionGranted) { if (permissionGranted && allTracks.isEmpty()) scan() }

    var accent by remember { mutableStateOf(settings.accentName) }
    var textSizeMode by remember { mutableStateOf(settings.textSizeMode) }
    var fontFamilyMode by remember { mutableStateOf(settings.fontFamilyMode) }
    fun syncUiTokens() {
        So.showFormatBadges = settings.showFormatBadges
        So.motionMode = settings.motionMode
        So.compactLists = settings.compactLists
        So.miniPlayerProgress = settings.miniPlayerProgress
        So.artworkShape = settings.artworkShape
        So.showLanguageChips = settings.showLanguageChips
        So.gridColumns = SonoraLogic.gridColumnsFor(settings.gridColumnsMode)
        So.showRecentOnHome = settings.showRecentOnHome
        So.showLikedOnHome = settings.showLikedOnHome
        So.showBottomLabels = settings.showBottomLabels
        So.showOfflineOnHome = settings.showOfflineOnHome
        So.showYourPlaylistsOnHome = settings.showYourPlaylistsOnHome
        So.showTrendingOnHome = settings.showTrendingOnHome
        So.showMoodsOnHome = settings.showMoodsOnHome
        So.showRecentSearches = settings.showRecentSearches
        So.showArtistInLists = settings.showArtistInLists
        So.showDurationInLists = settings.showDurationInLists
        So.showPlayerActionLabels = settings.showPlayerActionLabels
        So.artworkSwipeEnabled = settings.artworkSwipeEnabled
        So.showMiniPlayerArtwork = settings.showMiniPlayerArtwork
        So.glassStyle = settings.glassStyle
        So.glassOpacity = settings.glassOpacity
        So.ambientGlow = settings.ambientGlowEnabled
        So.navBarStyle = settings.navBarStyle
        So.cardCornerStyle = settings.cardCornerStyle
        So.nowPlayingBackdrop = settings.nowPlayingBackdrop
        So.hapticsEnabled = settings.hapticsEnabled
        textSizeMode = settings.textSizeMode
        fontFamilyMode = settings.fontFamilyMode
    }
    remember(Unit) { syncUiTokens(); true }
    LaunchedEffect(version) { syncUiTokens() }
    val playingNow by controller.isPlaying.collectAsState()
    LaunchedEffect(version, playingNow) {
        if (settings.keepScreenOnWhilePlaying && playingNow) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    DisposableEffect(Unit) {
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
            baseDensity.density,
            baseDensity.fontScale * SonoraLogic.textScaleFor(textSizeMode),
        ),
    ) {
    SonoraTheme(
        darkTheme = darkTheme, pureBlack = pureBlack, accentName = accent,
        fontFamilyMode = fontFamilyMode,
    ) {
        // v1.1.9 (AUDIT P2-3): cheap navigation/sheet state survives
        // process death via rememberSaveable. Track/album/artist
        // objects have no cheap saver and stay plain remember.
        // v1.1.22: first creation lands on the user's startup tab.
        var tab by rememberSaveable {
            mutableIntStateOf(
                SonoraLogic.startupTabIndex(settings.startupTab, settings.sourceLocal),
            )
        }
        var showNowPlaying by rememberSaveable { mutableStateOf(false) }
        var showEqualizer by rememberSaveable { mutableStateOf(false) }
        // v1.1.18: the Adaptive Hearing test sits ABOVE the EQ page.
        var showHearingTest by rememberSaveable { mutableStateOf(false) }
        var optionsTrack by remember { mutableStateOf<AudioTrack?>(null) }
        var showQueue by rememberSaveable { mutableStateOf(false) }
        var audioInfoTrack by remember { mutableStateOf<AudioTrack?>(null) }
        // v1.1.12 (sweep): showSleep is GONE — the sleep sheet had
        // no opener left anywhere in the UI (the user removed the
        // Timer from the player in v1.1.8 and nothing ever set it
        // again), so its state, back handler and sheet were dead
        // wiring. The PlayerController sleep ENGINE stays, dormant
        // by that same user order and verified sound in v1.1.9.

        // ---- v1.1.13: ONE unified back stack PER TAB ----
        // v1.1.12 kept TWO stacks: this root detailStack (album /
        // artist / playlist) and a string-key homeStack inside
        // HomeScreen (browse / category / mood / trending / local
        // search). The split was the defect in the user's screen
        // recording on v1.1.12: Home → All Playlists browse → folk
        // playlist → Back landed on the Home ROOT, skipping browse.
        // Two compounding causes, both removed here:
        //  (1) Opening the detail replaced the whole tab subtree in
        //      the AnimatedContent below, destroying HomeScreen's
        //      composition — the internal-page stack lived and died
        //      with that composition.
        //  (2) On its return, HomeScreen's reset LaunchedEffect —
        //      guarded only by `resetToken > 0`, a counter that
        //      stays positive forever after any earlier Home re-tap
        //      — wiped the restored internal stack on the very
        //      frame HomeScreen came back.
        // Now internal pages and detail pages are entries of ONE
        // ordered stack per tab (SonoraLogic.NavPage), owned HERE
        // at the root, where neither tab switches nor the detail
        // layer can destroy it. Opening anything pushes onto the
        // owning tab's stack; Back pops exactly one entry and the
        // new top renders; an empty stack renders the tab root.
        // Switching tabs preserves every tab's stack; re-tapping
        // the current tab clears that tab's stack (onNavTap).
        val tabStacks = remember {
            androidx.compose.runtime.mutableStateMapOf<Int, List<SonoraLogic.NavPage>>()
        }
        fun stackOf(tabId: Int): List<SonoraLogic.NavPage> = tabStacks[tabId].orEmpty()
        fun pushPageOn(tabId: Int, page: SonoraLogic.NavPage) {
            tabStacks[tabId] = SonoraLogic.stackPush(stackOf(tabId), page)
        }
        fun popPageOn(tabId: Int) {
            tabStacks[tabId] = SonoraLogic.stackPop(stackOf(tabId))
        }
        fun pushPage(page: SonoraLogic.NavPage) = pushPageOn(tab, page)
        fun popPage() = popPageOn(tab)
        val topPage: SonoraLogic.NavPage? = stackOf(tab).lastOrNull()
        // The root detail layer renders only when the TOP entry is
        // a detail page. Internal entries can only ever sit BELOW
        // detail entries — they are pushed from a tab's root/feed,
        // which is composed only while no detail covers it — so the
        // top entry alone decides which layer renders.
        val topDetail: SonoraLogic.NavPage? = topPage?.takeIf { it.isDetail }

        // ---- v1.1.12 (BUG 2): retained feed holders ----
        // Home/Search feed DATA lives in these activity-scoped
        // holders, remembered ONCE at the root — NOT in the tab
        // compositions, which AnimatedContent destroys on every
        // tab switch. That destruction was the reload bug: feeds
        // reset to null, effects refetched, rails rendered empty
        // and repopulated. With the data here, a tab return renders
        // the loaded content on its first frame; loading states
        // exist only for the first load after app open and for an
        // explicit pull-to-refresh.
        val homeFeeds = remember { com.sonora.audio.ui.HomeFeedState() }
        val searchFeeds = remember { com.sonora.audio.ui.SearchFeedState() }
        // Remote album/playlist tracks, cached per album key so a
        // Back step onto an already-visited detail page renders its
        // tracks instantly instead of refetching them.
        val albumTracksCache = remember { mutableMapOf<String, List<AudioTrack>>() }

        // ---- central nav handling ----
        // v1.1.10 fixed "in playlist, tap Home, nothing happens"
        // by making EVERY nav tap a full reset. v1.1.12 (BUG 3)
        // refines that into the reconciled contract, because a
        // full reset on every tap also destroyed legitimate page
        // chains on a simple tab detour:
        //  - RE-TAP of the current tab = full reset of that tab:
        //    its detail stack clears and its reset token bumps so
        //    the tab clears its own internal pages to its root.
        //    (The user's original scenario — playlist open ON the
        //    Home tab, tap Home — is a re-tap, and still lands on
        //    the Home root in one tap.)
        //  - SWITCH to a different tab = switch only: every tab's
        //    stack and internal pages are preserved, so Home →
        //    Settings → Home returns to the exact chain left open.
        // The player/EQ collapse on ANY tap (v1.1.10 audit): they
        // are global surfaces, and a nav tap always lands on a tab.
        var homeResetToken by rememberSaveable { mutableIntStateOf(0) }
        var searchResetToken by rememberSaveable { mutableIntStateOf(0) }
        var libraryResetToken by rememberSaveable { mutableIntStateOf(0) }
        var settingsResetToken by rememberSaveable { mutableIntStateOf(0) }

        fun onNavTap(target: Int) {
            showNowPlaying = false
            showEqualizer = false
            showHearingTest = false
            if (SonoraLogic.navTapResets(tab, target)) {
                // v1.1.13: a re-tap clears the target tab's ONE
                // unified stack IMPERATIVELY, here — no effect
                // inside a tab screen interprets a token for stack
                // purposes anymore (that indirection was half of
                // the v1.1.12 defect). The tokens below now only
                // reset tab-INTERNAL widget state (Library's
                // section/filter, Settings' sub-screen, Home's
                // create dialog), each behind a last-seen guard in
                // its screen so a stale token can never re-fire on
                // a fresh composition entry.
                tabStacks[target] = emptyList()
                when (target) {
                    SonoraLogic.TAB_HOME -> homeResetToken++
                    SonoraLogic.TAB_SEARCH -> searchResetToken++
                    SonoraLogic.TAB_LIBRARY -> libraryResetToken++
                    SonoraLogic.TAB_SETTINGS -> settingsResetToken++
                }
            }
            tab = target
        }

        // ---- Library follows the local source (v1.1.10) ----
        // Read during composition; the Settings toggle's bump()
        // recomposes the root (ui is keyed on version), so this
        // re-reads the moment the toggle flips.
        val localSourceOn = settings.sourceLocal
        LaunchedEffect(localSourceOn) {
            if (!localSourceOn) {
                // Local DETAIL entries leave every tab's unified
                // stack; internal pages and online details are
                // untouched (pure filter, tested).
                for (id in tabStacks.keys.toList()) {
                    tabStacks[id] = SonoraLogic.stackWithoutLocal(stackOf(id))
                }
                if (tab == SonoraLogic.TAB_LIBRARY) {
                    // Sitting ON Library: land on the Home ROOT —
                    // a forced reset, not a tab switch.
                    tabStacks[SonoraLogic.TAB_HOME] = emptyList()
                    homeResetToken++
                    tab = SonoraLogic.TAB_HOME
                }
            }
        }

        val favorites by androidx.compose.runtime.produceState<Set<String>>(
            initialValue = emptySet(), version,
        ) {
            value = withContext(Dispatchers.IO) { store.favoriteIds() }
        }

        val ui = remember(localTracks, favorites, version, scanning) {
            SonoraUi(
                store = store,
                settings = settings,
                repository = container.repository,
                controller = controller,
                cache = container.cacheManager,
                localTracks = localTracks,
                favorites = favorites,
                version = version,
                scanning = scanning,
                onPlay = { tracks, index ->
                    // v1.1.17 (Workstream A): the tap plays NOW.
                    // v1.1.9 refreshed EVERY Saavn track in the
                    // queue before playQueue — concurrently, but the
                    // tap still waited for the slowest mirror round
                    // trip (up to the 4 s refresh timeout) before
                    // the player was even told to start; that wait
                    // is the "songs take time to select" report.
                    // The URLs a list fetch produced were resolved
                    // seconds ago and the repository now stamps and
                    // trusts them inside the freshness window, so
                    // the queue goes out exactly as tapped. The
                    // refresh survives as a BACKGROUND pass: any
                    // track the repository still considers stale is
                    // re-resolved concurrently and applied to the
                    // live queue (PlayerController.applyRefreshedTracks)
                    // without ever gating the tap — and a link that
                    // dies anyway is force-refreshed at error time.
                    // v1.1.34: every list tap loops its list in
                    // displayed order (last -> first).
                    controller.playQueue(
                        tracks, index,
                        loopContext = true, loopStartIndex = 0,
                        contextLabel = "",
                    )
                    // v1.1.18 (Workstream B): the background pass is
                    // OWNED — a newer tap cancels the previous pass
                    // outright (they used to stack: every tap added
                    // a full-queue concurrent refresh, saturating
                    // the network layer under a tap burst), and the
                    // pass presents the queue generation it was
                    // launched for; a stale pass is dropped whole.
                    bgRefreshJob?.cancel()
                    val gen = controller.queueGeneration
                    bgRefreshJob = scope.launch {
                        val refreshed = refreshAllSaavnTracks(container.repository, tracks)
                        controller.applyRefreshedTracks(refreshed, gen)
                    }
                },
                onPlayContext = { tracks, index, label ->
                    controller.playQueue(
                        tracks, index,
                        loopContext = true, loopStartIndex = 0,
                        contextLabel = label,
                    )
                    bgRefreshJob?.cancel()
                    val gen = controller.queueGeneration
                    bgRefreshJob = scope.launch {
                        val refreshed = refreshAllSaavnTracks(container.repository, tracks)
                        controller.applyRefreshedTracks(refreshed, gen)
                    }
                },
                // v1.1.34: Search tap = tapped song, then Trending
                // loop (see onSearchPlay below). No fallback queue.
                onSearchPlay = { track, _ ->
                    // v1.1.34 (user order 24 Dec 2026): tapped song
                    // plays first, NEXT jumps to the Trending list
                    // and continues through it in displayed order,
                    // looping last trending -> first trending.
                    // Previous from the first trending song returns
                    // to the tapped song. NEVER the search results
                    // in order.
                    //
                    // Root causes of the old unreliable loop, fixed:
                    // (1) the queue was built async and swapped in
                    // later — any generation bump or timeline
                    // desync silently dropped the extension;
                    // (2) an empty holder waited 3 s then fell back
                    // to the search-context queue (search order!);
                    // (3) no wrap existed at the trending end, so
                    // autoplay-similar jumped elsewhere.
                    // Now: holder trending present -> the FULL
                    // [tapped] + trending loop queue is built
                    // synchronously in the tap itself. Cold holder
                    // -> tapped plays now, ONE trending fetch runs,
                    // and the loop queue swaps in (no fallback).
                    val feed = homeFeeds.teluguTrending.value
                    val queue = feed?.let {
                        com.sonora.audio.data.SonoraLogic.searchPlayQueue(track, it)
                    }
                    if (queue != null) {
                        controller.playQueue(
                            queue, 0,
                            loopContext = true, loopStartIndex = 1,
                            contextLabel = "Search · then Trending",
                        )
                        com.sonora.audio.data.DiagLog.log(
                            "search",
                            "search play: tapped + ${queue.size - 1} trending loop (sync)",
                        )
                        bgRefreshJob?.cancel()
                        val gen = controller.queueGeneration
                        bgRefreshJob = scope.launch {
                            val refreshed = refreshAllSaavnTracks(
                                container.repository, queue,
                            )
                            controller.applyRefreshedTracks(refreshed, gen)
                        }
                    } else {
                        controller.playQueue(
                            listOf(track), 0,
                            loopContext = true, loopStartIndex = 0,
                            contextLabel = "Search · then Trending",
                        )
                        val searchGen = controller.queueGeneration
                        scope.launch {
                            try {
                                val trending = container.repository
                                    .trendingCarousel(SourceTypes.SAAVN)
                                if (trending.isNotEmpty()) {
                                    homeFeeds.teluguTrending.value = trending
                                }
                                val extended = com.sonora.audio.data.SonoraLogic
                                    .searchPlayQueue(track, trending)
                                if (extended != null &&
                                    controller.queueGeneration == searchGen
                                ) {
                                    controller.replaceQueueKeepingCurrent(
                                        extended, track.id,
                                        loopContext = true, loopStartIndex = 1,
                                    )
                                    com.sonora.audio.data.DiagLog.log(
                                        "search",
                                        "search play: cold holder, tapped + " +
                                            "${extended.size - 1} trending loop swapped in",
                                    )
                                } else {
                                    com.sonora.audio.data.DiagLog.log(
                                        "search",
                                        "search play: trending unavailable, " +
                                            "tapped song loops alone",
                                    )
                                }
                            } catch (t: Throwable) {
                                com.sonora.audio.data.DiagLog.log(
                                    "search",
                                    "trending fetch failed for ${track.id} " +
                                        "(song keeps playing): " +
                                        "${t.javaClass.simpleName}: ${t.message}",
                                )
                            }
                        }
                    }
                },
                onOptions = { track -> optionsTrack = track },
                // v1.1.13: detail opens PUSH onto the current tab's
                // ONE unified stack — on top of whatever internal
                // page opened them, so Back returns into that page.
                onAlbum = { album ->
                    showNowPlaying = false
                    showEqualizer = false
                    showHearingTest = false
                    showQueue = false
                    optionsTrack = null
                    audioInfoTrack = null
                    pushPage(SonoraLogic.NavPage.Album(album))
                },
                onArtist = { artist ->
                    showNowPlaying = false
                    showEqualizer = false
                    showHearingTest = false
                    showQueue = false
                    optionsTrack = null
                    audioInfoTrack = null
                    pushPage(SonoraLogic.NavPage.Artist(artist))
                },
                onPlaylist = { id ->
                    showNowPlaying = false
                    showEqualizer = false
                    showHearingTest = false
                    showQueue = false
                    optionsTrack = null
                    audioInfoTrack = null
                    pushPage(SonoraLogic.NavPage.Playlist(id))
                },
                onChanged = { bump() },
                onScan = { scan() },
            )
        }

        // v1.1.4 back model — exactly ONE level per press, topmost
        // first. While any sheet is up these screen handlers stay
        // disabled and the sheet handlers further below (composed
        // later, so they win the dispatcher) take the press; a back
        // press can therefore never pop a sheet AND the screen
        // under it, or fall through to closing the app.
        val anySheetOpen = optionsTrack != null || showQueue || audioInfoTrack != null
        // v1.1.18: Back from the hearing test returns to the EQ page
        // (this handler is composed first, so it wins over the EQ one).
        BackHandler(enabled = showHearingTest && !anySheetOpen) { showHearingTest = false }
        BackHandler(enabled = showEqualizer && !showHearingTest && !anySheetOpen) {
            showEqualizer = false
        }
        BackHandler(enabled = showNowPlaying && !showEqualizer && !showHearingTest && !anySheetOpen) {
            showNowPlaying = false
        }
        // v1.1.13: Back pops exactly ONE level of the current
        // tab's unified stack — the top entry — never more. When
        // the top entry is a DETAIL page this handler takes the
        // press (the tab subtree is not composed under the detail
        // layer). When the top entry is a Home-INTERNAL page, the
        // page's own handler (composed inside HomeScreen, which the
        // detail layer is not covering) takes it and pops the same
        // stack through onClosePage. Either way exactly one handler
        // ever sees a given press, and it pops exactly one level.
        BackHandler(enabled = !showNowPlaying && !showEqualizer && !showHearingTest && !anySheetOpen && topDetail != null) {
            popPage()
        }
        BackHandler(enabled = !showNowPlaying && !showEqualizer && !showHearingTest && !anySheetOpen && topPage == null &&
            tab != SonoraLogic.TAB_HOME) {
            // At another tab's root (its stack empty): Back switches
            // to Home — a switch, not a reset: a chain left open on
            // Home is still there. At the Home root with an empty
            // stack, no handler is enabled and the system default
            // applies (the activity finishes) — the stack can never
            // resurrect a stale page.
            tab = SonoraLogic.TAB_HOME
        }

        // v1.1.12 (ITEM 3): the app's transitions honour the
        // system animator duration scale — 0 means the user turned
        // animations off, and the detail-layer transition renders
        // instantly. (The pre-existing root/tab transitions predate
        // this flag; the new detail transition and Home's section
        // fades consult it.)
        val systemAnimationsOn = remember {
            android.provider.Settings.Global.getFloat(
                contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) != 0f
        }
        val motion = SonoraLogic.motionDurations(settings.motionMode, systemAnimationsOn)
        val animationsOn = motion.enterMs > 0
        val proHaptic = com.sonora.audio.ui.rememberProHaptic()

        val rootScreen = when {
            showHearingTest -> "hearing"
            showEqualizer -> "eq"
            showNowPlaying -> "player"
            else -> "main"
        }
        AmbientGlowBackdrop(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                Column {
                    if (rootScreen == "main") {
                        MiniPlayer(controller = controller, onOpen = { showNowPlaying = true })
                    }
                    // v1.1.10: the bar renders the VISIBLE tab set
                    // (Library only while the local source is ON —
                    // SonoraLogic.visibleTabs) with logical ids, and
                    // EVERY item routes through the central onNavTap
                    // reset handler.
                    val navItemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = So.Accent,
                        selectedTextColor = So.Accent,
                        indicatorColor = So.Accent.copy(alpha = 0.16f),
                        unselectedIconColor = So.Muted,
                        unselectedTextColor = So.Muted,
                    )
                    val navItems: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                        SonoraLogic.visibleTabs(localSourceOn).forEach { id ->
                            when (id) {
                                SonoraLogic.TAB_HOME -> NavigationBarItem(
                                    selected = tab == id,
                                    onClick = {
                                        proHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                        onNavTap(id)
                                    },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = "Home") },
                                    label = if (So.showBottomLabels) ({ Text("Home") }) else null,
                                    colors = navItemColors,
                                )
                                SonoraLogic.TAB_SEARCH -> NavigationBarItem(
                                    selected = tab == id,
                                    onClick = {
                                        proHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                        onNavTap(id)
                                    },
                                    icon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                                    label = if (So.showBottomLabels) ({ Text("Search") }) else null,
                                    colors = navItemColors,
                                )
                                SonoraLogic.TAB_LIBRARY -> NavigationBarItem(
                                    selected = tab == id,
                                    onClick = {
                                        proHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                        onNavTap(id)
                                    },
                                    icon = { Icon(Icons.Filled.List, contentDescription = "Library") },
                                    label = if (So.showBottomLabels) ({ Text("Library") }) else null,
                                    colors = navItemColors,
                                )
                                else -> NavigationBarItem(
                                    selected = tab == id,
                                    onClick = {
                                        proHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                        onNavTap(id)
                                    },
                                    icon = { Icon(Icons.Filled.Settings, contentDescription = "Settings") },
                                    label = if (So.showBottomLabels) ({ Text("Settings") }) else null,
                                    colors = navItemColors,
                                )
                            }
                        }
                    }
                    if (So.navBarStyle == "pill") {
                        GlassSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.navigationBars)
                                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(26.dp),
                            strong = true,
                        ) {
                            NavigationBar(
                                windowInsets = WindowInsets(0, 0, 0, 0),
                                containerColor = Color.Transparent,
                            ) { navItems() }
                        }
                    } else {
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                            strong = true,
                        ) {
                            NavigationBar(containerColor = Color.Transparent) { navItems() }
                        }
                    }
                }
            },
        ) { padding ->
            Box(
                Modifier
                    .padding(padding)
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            ) {
        androidx.compose.animation.AnimatedContent(
            targetState = rootScreen,
            transitionSpec = {
                if (!animationsOn) {
                    androidx.compose.animation.EnterTransition.None togetherWith
                        androidx.compose.animation.ExitTransition.None
                } else if (targetState == "player") {
                    // Opaque slide-up: the player covers the main
                    // screen instead of cross-fading through it.
                    androidx.compose.animation.slideInVertically(
                        androidx.compose.animation.core.tween(motion.enterMs),
                    ) { h -> h } togetherWith
                        androidx.compose.animation.ExitTransition.None
                } else if (initialState == "player") {
                    // Opaque slide-down: main is already solid
                    // underneath; the player leaves without fading
                    // its text/artwork through the page below.
                    androidx.compose.animation.EnterTransition.None togetherWith
                        androidx.compose.animation.slideOutVertically(
                            androidx.compose.animation.core.tween(motion.exitMs),
                        ) { h -> h }
                } else if (targetState == "main") {
                    androidx.compose.animation.EnterTransition.None togetherWith
                        androidx.compose.animation.slideOutHorizontally(
                            androidx.compose.animation.core.tween(motion.exitMs),
                        ) { w -> w / 3 }
                } else {
                    androidx.compose.animation.slideInHorizontally(
                        androidx.compose.animation.core.tween(motion.enterMs),
                    ) { w -> w / 3 } togetherWith
                        androidx.compose.animation.ExitTransition.None
                }
            },
            label = "rootScreen",
        ) { screen ->
            when (screen) {
                "hearing" -> AmbientGlowBackdrop(Modifier.fillMaxSize()) {
                    com.sonora.audio.ui.HearingTestScreen(
                        ui = ui,
                        onBack = { showHearingTest = false },
                    )
                }
                "eq" -> Box(
                    Modifier.fillMaxSize().background(So.Background),
                ) {
                    com.sonora.audio.ui.EqualizerScreen(
                        ui = ui,
                        onBack = { showEqualizer = false },
                        onOpenHearingTest = { showHearingTest = true },
                    )
                }
                "player" -> Box(
                    Modifier.fillMaxSize().background(So.Background),
                ) {
                    NowPlayingScreen(
                        ui = ui,
                        controller = controller,
                        onCollapse = { showNowPlaying = false },
                        onShowQueue = { showQueue = true },
                        // v1.1.8: the player no longer surfaces the sleep
                        // timer (user order). v1.1.12 (sweep): the
                        // dormant sheet wiring is removed entirely;
                        // the controller's sleep engine stays, unused.
                        onShowAudioInfo = { audioInfoTrack = it },
                        onOptions = { optionsTrack = it },
                        onShowEqualizer = { showEqualizer = true },
                    )
                }
                else -> {
                    // v1.1.13 (ITEM 3 motion, kept): the detail layer
                    // is an AnimatedContent over the current tab's
                    // stack TOP when that entry is a detail page.
                    // A push/pop cross-fades with a short slide in
                    // the same language as the tab transition; the
                    // page underneath a pop renders from retained
                    // state (album tracks are cached per key, Home's
                    // feeds live in their root holder, and the stack
                    // itself is root state), so a Back step lands
                    // instantly on the exact page that was left.
                    // Instant when the system animator scale is 0.
                    androidx.compose.animation.AnimatedContent(
                        targetState = topDetail,
                        transitionSpec = {
                            if (animationsOn) {
                                androidx.compose.animation.slideInHorizontally(
                                    androidx.compose.animation.core.tween(motion.enterMs),
                                ) { w -> if (targetState == null) -w / 6 else w / 6 } togetherWith
                                    androidx.compose.animation.slideOutHorizontally(
                                        androidx.compose.animation.core.tween(motion.exitMs),
                                    ) { w -> if (targetState == null) w / 6 else -w / 6 }
                            } else {
                                androidx.compose.animation.EnterTransition.None togetherWith
                                    androidx.compose.animation.ExitTransition.None
                            }
                        },
                        label = "navStack",
                    ) { page ->
                        if (page is SonoraLogic.NavPage.Album || page is SonoraLogic.NavPage.Artist || page is SonoraLogic.NavPage.Playlist) {
                            AmbientGlowBackdrop(Modifier.fillMaxSize()) {
                        when (page) {
                            is SonoraLogic.NavPage.Album -> {
                                val album = page.album
                                val isRemoteAlbum = album.key.startsWith("archive_") ||
                                    album.key.startsWith("audius_") ||
                                    album.key.startsWith("saavn_")
                                // v1.1.12 (BUG 3): tracks come from
                                // the per-key cache first — a Back
                                // step onto this page never refetches.
                                var remoteTracks by remember(album.key) {
                                    mutableStateOf<List<com.sonora.audio.data.AudioTrack>?>(
                                        albumTracksCache[album.key],
                                    )
                                }
                                var remoteAttempt by remember(album.key) {
                                    mutableIntStateOf(0)
                                }
                                LaunchedEffect(album.key, remoteAttempt) {
                                    if (isRemoteAlbum && remoteTracks == null) {
                                        val loaded = container.repository.albumTracksFor(album)
                                        remoteTracks = loaded
                                        if (loaded.isNotEmpty()) {
                                            albumTracksCache[album.key] = loaded
                                        }
                                    }
                                }
                                when {
                                    isRemoteAlbum && remoteTracks == null -> {
                                        Column {
                                            SectionHeader(album.name)
                                            ShimmerList(5)
                                        }
                                    }
                                    // v1.1.3 (item 9): a failed/empty
                                    // remote fetch is NEVER a silent
                                    // "0 track(s)" — clear error +
                                    // working Retry.
                                    isRemoteAlbum && remoteTracks!!.isEmpty() -> {
                                        Column {
                                            SectionHeader(album.name)
                                            EmptyErrorState(
                                                title = "Couldn't load songs",
                                                message = "This " +
                                                    (if (album.key.contains("playlist")) "playlist" else "album") +
                                                    " didn't load. Check your connection and try again.",
                                                actionLabel = "Retry",
                                                onAction = {
                                                    albumTracksCache.remove(album.key)
                                                    remoteTracks = null
                                                    remoteAttempt++
                                                },
                                            )
                                            androidx.compose.material3.TextButton(
                                                onClick = { popPage() },
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                            ) { Text("Back", color = So.Muted) }
                                        }
                                    }
                                    else -> {
                                        AlbumDetailScreen(
                                            ui = ui,
                                            album = album,
                                            tracks = if (isRemoteAlbum) remoteTracks ?: emptyList()
                                            else ui.albumTracks(album),
                                            onBack = { popPage() },
                                        )
                                    }
                                }
                            }
                            is SonoraLogic.NavPage.Artist -> ArtistDetailScreen(
                                ui = ui,
                                artist = page.artist,
                                tracks = ui.artistTracks(page.artist),
                                onBack = { popPage() },
                            )
                            is SonoraLogic.NavPage.Playlist -> {
                                val playlistState by androidx.compose.runtime.produceState<Triple<Boolean, com.sonora.audio.data.PlaylistInfo?, List<AudioTrack>>>(
                                    initialValue = Triple(false, null, emptyList()),
                                    version, page.playlistId, localTracks,
                                ) {
                                    value = withContext(Dispatchers.IO) {
                                        val pl = store.playlists().firstOrNull { it.id == page.playlistId }
                                        val tr = if (pl != null) ui.resolve(store.playlistTrackIds(pl.id)) else emptyList()
                                        Triple(true, pl, tr)
                                    }
                                }
                                val (loaded, playlist, playlistTracks) = playlistState
                                if (!loaded) {
                                    ShimmerList(4)
                                } else if (playlist == null) {
                                    EmptyErrorState(
                                        title = "Playlist not found",
                                        message = "This playlist no longer exists.",
                                        actionLabel = "Back",
                                        onAction = { popPage() },
                                    )
                                } else {
                                    PlaylistDetailScreen(
                                        ui = ui,
                                        playlist = playlist,
                                        tracks = playlistTracks,
                                        onBack = { popPage() },
                                    )
                                }
                            }
                            else -> Unit
                        }
                            }
                        } else {
                        when (page) {
                            // Internal entries (browse, category,
                            // mood, trending, local search) never
                            // reach this layer — targetState is
                            // topDetail, which filters to detail
                            // entries only; HomeScreen renders the
                            // internal ones in the null branch below.
                            is SonoraLogic.NavPage.Category,
                            is SonoraLogic.NavPage.Mood,
                            SonoraLogic.NavPage.Browse,
                            SonoraLogic.NavPage.Trending,
                            SonoraLogic.NavPage.Movies,
                            SonoraLogic.NavPage.LocalSearch -> Unit
                            null -> {
                                // v1.1.3: tab switches cross-fade with
                                // a slight slide (220ms, no overshoot)
                                // instead of a hard cut.
                                // v1.1.12 (BUG 2): the tab screens
                                // receive the retained feed holders —
                                // their data survives this
                                // AnimatedContent recreating them.
                                val tabStateHolder = rememberSaveableStateHolder()
                                androidx.compose.animation.AnimatedContent(
                                    targetState = tab,
                                    transitionSpec = {
                                        if (animationsOn) {
                                            androidx.compose.animation.slideInHorizontally(
                                                androidx.compose.animation.core.tween(motion.enterMs),
                                            ) { w -> if (targetState > initialState) w / 8 else -w / 8 } togetherWith
                                                androidx.compose.animation.slideOutHorizontally(
                                                    androidx.compose.animation.core.tween(motion.exitMs),
                                                ) { w -> if (targetState > initialState) -w / 8 else w / 8 }
                                        } else {
                                            androidx.compose.animation.EnterTransition.None togetherWith
                                                androidx.compose.animation.ExitTransition.None
                                        }
                                    },
                                    label = "tabTransition",
                                ) { currentTab ->
                                    tabStateHolder.SaveableStateProvider(key = currentTab) {
                                    Box(Modifier.fillMaxSize()) {
                                    when (currentTab) {
                                        SonoraLogic.TAB_HOME -> HomeScreen(
                                            ui = ui,
                                            feeds = homeFeeds,
                                            permissionGranted = permissionGranted,
                                            onGrantPermission = { permissionLauncher.launch(audioPermissions()) },
                                            resetToken = homeResetToken,
                                            // v1.1.13: Home renders the
                                            // HOME stack's top entry and
                                            // pushes/pops on that stack —
                                            // it owns no stack itself.
                                            page = stackOf(SonoraLogic.TAB_HOME).lastOrNull(),
                                            onOpenPage = { p ->
                                                pushPageOn(SonoraLogic.TAB_HOME, p)
                                            },
                                            onClosePage = { popPageOn(SonoraLogic.TAB_HOME) },
                                        )
                                        SonoraLogic.TAB_SEARCH -> SearchScreen(
                                            ui, feeds = searchFeeds, resetToken = searchResetToken,
                                        )
                                        SonoraLogic.TAB_LIBRARY -> LibraryScreen(
                                            ui, resetToken = libraryResetToken,
                                        )
                                        else -> SettingsScreen(
                                            ui = ui,
                                            onThemeChanged = {
                                                themeMode = settings.themeMode
                                                pureBlack = settings.pureBlack
                                                accent = settings.accentName
                                                syncUiTokens()
                                                bump()
                                            },
                                            onLibraryChanged = {
                                                container.localSource.updateTracks(
                                                    SonoraLogic.filterByDuration(allTracks, settings.minDurationSec),
                                                )
                                                bump()
                                            },
                                            onOpenEqualizer = { showEqualizer = true },
                                            onBitPerfectChanged = { container.routeMonitor.refresh() },
                                            resetToken = settingsResetToken,
                                        )
                                    }
                                    }
                                    }
                                }
                            }
                        }
                    }
                }
            }
                }
            }
        }
        }
        }

        // Sheet-level back handlers (v1.1.4): composed after the
        // screen handlers above, so the dispatcher reaches them
        // first — one press dismisses only the topmost sheet and
        // nothing underneath it. Priority: audioInfo > options > queue.
        BackHandler(enabled = showQueue && optionsTrack == null && audioInfoTrack == null) { showQueue = false }
        BackHandler(enabled = optionsTrack != null && audioInfoTrack == null) { optionsTrack = null }
        BackHandler(enabled = audioInfoTrack != null) { audioInfoTrack = null }

        optionsTrack?.let { track ->
            TrackOptionsSheet(
                ui = ui,
                track = track,
                onDismiss = { optionsTrack = null },
                onShowAudioInfo = { audioInfoTrack = it },
            )
        }
        if (showQueue) {
            QueueSheet(ui = ui, onDismiss = { showQueue = false })
        }
        audioInfoTrack?.let { track ->
            var info by remember(track.id) {
                mutableStateOf<com.sonora.audio.data.AudioFormatInfo?>(null)
            }
            LaunchedEffect(track.id) {
                var loaded = withContext(Dispatchers.IO) {
                    MediaStoreScanner.audioInfo(this@SonoraRoot.applicationContext, track)
                }
                // v1.1.3: for the currently-playing stream, fill rate /
                // channels / bitrate from the player's real Format —
                // catalog payloads often lack them (e.g. Saavn AAC).
                if (controller.currentTrack?.id == track.id) {
                    val live = controller.liveFormat.value
                    loaded = loaded.copy(
                        sampleRateHz = if (loaded.sampleRateHz > 0) loaded.sampleRateHz else live.sampleRateHz,
                        bitrateKbps = if (loaded.bitrateKbps > 0) loaded.bitrateKbps else live.bitrateKbps,
                        channels = if (loaded.channels > 0) loaded.channels else live.channelCount,
                    )
                }
                info = loaded
            }
            if (info != null) {
                AudioInfoDialog(track = track, info = info!!, onDismiss = { audioInfoTrack = null })
            }
        }
    }
    }
}
