package com.sonora.audio.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.PlaybackSnapshot
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * MediaController wrapper exposing playback as StateFlows.
 *
 * Queue model: the controller owns the ordered track list. With
 * Gapless ON the whole list is one ExoPlayer timeline (single player,
 * no recreation between tracks). With Gapless OFF only the current
 * item is loaded and the controller advances manually at track end.
 *
 * Sleep timer, playback errors (missing file -> skip to next with a
 * message instead of stalling) and queue persistence hooks live here.
 */
class PlayerController(
    context: Context,
    private val settings: SettingsStore,
) {
    private val appContext = context.applicationContext
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sleepJob: Job? = null
    private var crossfadeJob: Job? = null
    private var pollJob: Job? = null
    private var watchdogJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private var consecutiveErrors = 0
    private var pausedRestorePending = false

    fun hasActivePlayback(): Boolean =
        _isPlaying.value || (_queue.value.isNotEmpty() && controller?.playWhenReady == true)

    val connectedGeneration = MutableStateFlow(0)
    var trackRefresher: (suspend (AudioTrack) -> AudioTrack)? = null
    var trackForceRefresher: (suspend (AudioTrack) -> AudioTrack)? = null

    private data class PendingPlay(
        val tracks: List<AudioTrack>,
        val index: Int,
        val generation: Int,
        val loopContext: Boolean = false,
        val loopStartIndex: Int = 0,
        val contextLabel: String? = null,
    )

    private var pendingPlayReq: PendingPlay? = null
    private var pendingRecovery: PendingPlay? = null
    private var pendingRestore: Triple<List<AudioTrack>, Int, Long>? = null

    private var playGeneration = 0
    private var recoveryAttempts = 0
    private var positionAtDisconnectMs = 0L

    private var queueGenerationCounter = 0
    val queueGeneration: Int get() = queueGenerationCounter

    private fun queueChanged() {
        queueGenerationCounter++
        onQueueChanged?.invoke()
    }

    @Volatile private var lastCommandAtMs = 0L
    private var transitionCounter = 0

    private fun noteCommand() {
        lastCommandAtMs = android.os.SystemClock.uptimeMillis()
    }

    private val burstGate = SonoraLogic.BurstGate()
    private var burstBaseIndex = -1
    private var burstSteps = 0
    private var burstAbsolute: Int? = null
    private var burstCommandCount = 0
    private var burstDispatchCount = 0
    private var burstDispatchJob: Job? = null
    private var settleJob: Job? = null
    private var errorRetryJob: Job? = null

    private fun cancelBurstWork() {
        burstDispatchJob?.cancel()
        burstDispatchJob = null
        burstGate.reset()
        burstBaseIndex = -1
        burstSteps = 0
        burstAbsolute = null
        burstCommandCount = 0
        burstDispatchCount = 0
        settleJob?.cancel()
        settleJob = null
    }

    private val _loopContext = MutableStateFlow(false)
    val loopContext: StateFlow<Boolean> = _loopContext
    private val _loopStartIndex = MutableStateFlow(0)
    val loopStartIndex: StateFlow<Int> = _loopStartIndex

    private fun wrapAll(): Boolean =
        SonoraLogic.effectiveWrap(_repeatMode.value, _loopContext.value)

    private fun pushEffectiveRepeat() {
        controller?.repeatMode = SonoraLogic.effectivePlayerRepeatMode(
            _repeatMode.value, _loopContext.value, singleMode,
        )
    }

    private val errorRefreshAttempted = mutableSetOf<String>()
    private val _manualBlockEnd = MutableStateFlow(-1)
    val manualBlockEnd: StateFlow<Int> = _manualBlockEnd

    private val _contextLabel = MutableStateFlow("")
    val contextLabel: StateFlow<String> = _contextLabel
    fun setContextLabel(label: String) { _contextLabel.value = label }

    private val playHistory = mutableListOf<Int>()
    private val shufflePlayed = mutableSetOf<Int>()
    private val errorRefreshCounts = mutableMapOf<String, Int>()
    private var stallJob: Job? = null

    var onQueueEnded: (() -> Unit)? = null
    private var queueEndedFiredFor = -1

    @Volatile var queueExplicitlyCleared: Boolean = false
        private set

    fun consumeQueueCleared(): Boolean {
        val was = queueExplicitlyCleared
        queueExplicitlyCleared = false
        return was
    }

    private fun bumpVerification() {
        playGeneration++
        watchdogJob?.cancel()
    }

    private fun invalidateVerification() {
        bumpVerification()
        navigatingHistory = false
        cancelBurstWork()
    }

    /** Health is a LIVE session, never a non-null field (P0-1). */
    fun isConnected(): Boolean = controller?.isConnected() == true

    private fun liveController(): MediaController? {
        val c = controller ?: return null
        if (c.isConnected()) return c
        com.sonora.audio.data.DiagLog.log(
            "player",
            "zombie controller detected (id=${System.identityHashCode(c)}, " +
                "isConnected=false) — tearing down and reconnecting",
        )
        teardownZombie(c)
        connect()
        return null
    }

    fun ensureConnected(reason: String) {
        val c = controller
        when {
            c != null && c.isConnected() -> Unit
            c != null -> {
                com.sonora.audio.data.DiagLog.log(
                    "player", "ensureConnected($reason): existing controller is dead — rebuilding",
                )
                teardownZombie(c)
                connect()
            }
            controllerFuture == null -> {
                com.sonora.audio.data.DiagLog.log(
                    "player", "ensureConnected($reason): no controller — connecting",
                )
                connect()
            }
            else -> Unit
        }
    }

    private fun teardownZombie(c: MediaController) {
        val wasCurrent = controller === c
        positionAtDisconnectMs = runCatching { c.currentPosition }.getOrDefault(0L)
        runCatching { c.removeListener(playerListener) }
        runCatching { c.release() }
        if (wasCurrent) {
            controller = null
            controllerFuture = null
        }
        _isPlaying.value = false
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(c: MediaController) {
            if (released) return
            if (controller !== c && controller != null) return
            com.sonora.audio.data.DiagLog.log(
                "player",
                "MediaController DISCONNECTED (id=${System.identityHashCode(c)}) — " +
                    "clearing controller, _isPlaying reset",
            )
            teardownZombie(c)
            scope.launch {
                delay(300)
                if (!released && controller == null && !PlaybackService.swipedAway) {
                    connect()
                } else if (PlaybackService.swipedAway) {
                    com.sonora.audio.data.DiagLog.log(
                        "player",
                        "auto-reconnect suppressed: app was swiped away (full stop)",
                    )
                }
            }
        }
    }

    private val _queue = MutableStateFlow<List<AudioTrack>>(emptyList())
    val queue: StateFlow<List<AudioTrack>> = _queue

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _pendingTrackId = MutableStateFlow<String?>(null)
    val pendingTrackId: StateFlow<String?> = _pendingTrackId

    private var tapMarkId: String? = null
    private var tapMarkAtMs: Long = 0L

    private fun armTapMark(trackId: String) {
        tapMarkId = trackId
        tapMarkAtMs = android.os.SystemClock.uptimeMillis()
        _pendingTrackId.value = trackId
    }

    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode

    private val _speed = MutableStateFlow(settings.defaultSpeed)
    val speed: StateFlow<Float> = _speed

    private val _sleepDeadline = MutableStateFlow(0L)
    val sleepDeadline: StateFlow<Long> = _sleepDeadline

    private val _sleepAtTrackEnd = MutableStateFlow(false)
    val sleepAtTrackEnd: StateFlow<Boolean> = _sleepAtTrackEnd

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    data class LiveFormat(
        val sampleRateHz: Int = 0,
        val channelCount: Int = 0,
        val bitrateKbps: Int = 0,
    )

    private val _liveFormat = MutableStateFlow(LiveFormat())
    val liveFormat: StateFlow<LiveFormat> = _liveFormat

    private val _playbackSnapshot = MutableStateFlow(PlaybackSnapshot(null, 0L))
    val playbackSnapshot: StateFlow<PlaybackSnapshot> = _playbackSnapshot

    private fun startPollLoop() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                delay(250)
                val c = controller
                val snap = if (c != null &&
                    runCatching { c.isConnected() }.getOrDefault(false)
                ) {
                    PlaybackSnapshot(
                        trackId = currentTrack?.id,
                        positionMs = runCatching { c.currentPosition }.getOrDefault(0L),
                    )
                } else {
                    PlaybackSnapshot(null, 0L)
                }
                if (snap != _playbackSnapshot.value) _playbackSnapshot.value = snap
                val markId = tapMarkId
                if (markId != null) {
                    when {
                        snap.trackId == markId && _isPlaying.value && snap.positionMs > 0L -> {
                            com.sonora.audio.data.DiagLog.log(
                                "player",
                                "tap-to-sound: " +
                                    "${SonoraLogic.tapToSoundMs(tapMarkAtMs, android.os.SystemClock.uptimeMillis())}ms " +
                                    "for $markId (tap -> first sound)",
                            )
                            tapMarkId = null
                            if (_pendingTrackId.value == markId) _pendingTrackId.value = null
                        }
                        snap.trackId != null && snap.trackId != markId -> {
                            tapMarkId = null
                            if (_pendingTrackId.value == markId) _pendingTrackId.value = null
                        }
                    }
                }
            }
        }
    }

    var onTrackStarted: ((AudioTrack) -> Unit)? = null
    var onQueueChanged: (() -> Unit)? = null
    var cachedUriFor: ((AudioTrack) -> String?)? = null

    fun notifyUser(message: String) {
        _messages.tryEmit(message)
    }

    private fun computeSingleMode(): Boolean = !settings.gapless || cachedCrossfadeSec > 0

    private var singleMode: Boolean = !settings.gapless || settings.crossfadeSec > 0

    init {
        NotificationNavBridge.onNext = { next() }
        NotificationNavBridge.onPrevious = { previous() }
        startPollLoop()
    }

    /** Keeps the media notification's button set and availability matched to the queue/timeline shape. */
    private fun pushTimelineMode() {
        val qSize = _queue.value.size
        val idx = _currentIndex.value
        val canNext = qSize > 0 && ((_shuffle.value && qSize > 1) || wrapAll() || idx in 0 until qSize - 1)
        val canPrevious = qSize > 0 && ((_shuffle.value && playHistory.isNotEmpty()) || wrapAll() || idx > 0)
        NotificationNavBridge.setSingleItemTimeline(singleMode, canNext, canPrevious)
    }

    val currentTrack: AudioTrack?
        get() = _queue.value.getOrNull(_currentIndex.value)

    private var connectAttempts = 0
    private var released = false

    fun connect() {
        released = false
        NotificationNavBridge.onNext = { next() }
        NotificationNavBridge.onPrevious = { previous() }
        startPollLoop()
        refreshCrossfadeSetting()
        controller?.let { existing ->
            if (existing.isConnected()) return
            com.sonora.audio.data.DiagLog.log(
                "player", "connect(): existing controller is a zombie — rebuilding",
            )
            teardownZombie(existing)
        }
        if (controllerFuture != null) return
        com.sonora.audio.data.DiagLog.log("player", "MediaController connect attempt")
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token)
            .setListener(controllerListener)
            .buildAsync()
        controllerFuture = future
        connectTimeoutJob?.cancel()
        connectTimeoutJob = scope.launch {
            delay(10_000)
            if (!released && controller == null && controllerFuture === future) {
                com.sonora.audio.data.DiagLog.log(
                    "player", "connect timeout (10s) — releasing stuck future and retrying",
                )
                controllerFuture = null
                MediaController.releaseFuture(future)
                scheduleConnectRetry()
            }
        }
        future.addListener({
            try {
                val c = future.get()
                connectTimeoutJob?.cancel()
                controller = c
                connectAttempts = 0
                com.sonora.audio.data.DiagLog.log("player", "MediaController connected")
                val cmds = c.availableCommands
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "controller id=${System.identityHashCode(c)} " +
                        "availableCommands=${cmds.size()} " +
                        "setMediaItem=${cmds.contains(Player.COMMAND_SET_MEDIA_ITEM)} " +
                        "changeItems=${cmds.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS)} " +
                        "prepare=${cmds.contains(Player.COMMAND_PREPARE)} " +
                        "playPause=${cmds.contains(Player.COMMAND_PLAY_PAUSE)}",
                )
                c.addListener(playerListener)
                c.setPlaybackSpeed(_speed.value)
                c.shuffleModeEnabled = _shuffle.value
                singleMode = computeSingleMode()
                c.repeatMode = SonoraLogic.effectivePlayerRepeatMode(
                    _repeatMode.value, _loopContext.value, singleMode,
                )
                pushTimelineMode()
                startCrossfadeLoop()
                connectedGeneration.value++
                when {
                    pendingPlayReq != null -> flushPending()
                    pendingRecovery != null -> {
                        val recovery = pendingRecovery!!
                        pendingRecovery = null
                        com.sonora.audio.data.DiagLog.log(
                            "player",
                            "replaying watchdog recovery tap for " +
                                recovery.tracks.getOrNull(recovery.index)?.id,
                        )
                        playQueue(
                            recovery.tracks, recovery.index,
                            recovery.loopContext, recovery.loopStartIndex,
                            recovery.contextLabel, isRecovery = true,
                        )
                    }
                    pendingRestore != null -> {
                        val (tracks, index, positionMs) = pendingRestore!!
                        pendingRestore = null
                        restoreQueue(tracks, index, positionMs)
                    }
                    else -> reconcileWithPlayer(c)
                }
                onConnected?.invoke()
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException && controllerFuture !== future) {
                    return@addListener
                }
                controllerFuture = null
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "MediaController connect failed (attempt ${connectAttempts + 1}): " +
                        "${t.javaClass.simpleName}: ${t.message}",
                )
                _messages.tryEmit("Playback service unavailable — retrying")
                scheduleConnectRetry()
            }
        }, MoreExecutors.directExecutor())
    }

    private fun scheduleConnectRetry() {
        if (released || connectAttempts >= 5) {
            if (!released) _messages.tryEmit("Playback service unavailable")
            return
        }
        connectAttempts++
        scope.launch {
            delay(1_000L * connectAttempts)
            if (!released && controller == null) connect()
        }
    }

    var onConnected: (() -> Unit)? = null

    private fun reconcileWithPlayer(c: MediaController) {
        val q = _queue.value
        if (q.isEmpty()) return
        val timelineIds = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        val expectedIds = if (singleMode) {
            listOfNotNull(q.getOrNull(_currentIndex.value)?.id)
        } else {
            q.map { it.id }
        }
        when {
            timelineIds == expectedIds -> {
                if (!singleMode) {
                    _currentIndex.value =
                        c.currentMediaItemIndex.coerceIn(0, q.size - 1)
                }
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "reconcile: service timeline matches queue (${timelineIds.size} items) — adopted",
                )
            }
            else -> {
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "reconcile: service timeline (${timelineIds.size} items) != queue " +
                        "(${q.size}) — restoring queue paused",
                )
                restoreQueue(q, _currentIndex.value, positionAtDisconnectMs)
            }
        }
    }

    fun release() {
        released = true
        sleepJob?.cancel()
        sleepJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
        stallJob?.cancel()
        stallJob = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        pollJob?.cancel()
        pollJob = null
        cancelBurstWork()
        errorRetryJob?.cancel()
        errorRetryJob = null
        prewarmJob?.cancel()
        prewarmJob = null
        controller?.let { runCatching { it.removeListener(playerListener) } }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        _isPlaying.value = false
    }

    // ---------- queue operations ----------

    private fun mediaItem(track: AudioTrack): MediaItem {
        val uri = runCatching {
            Uri.parse(SonoraLogic.playUriFor(cachedUriFor?.invoke(track), track.mediaUri))
        }.getOrDefault(Uri.EMPTY)
        val artUri = runCatching {
            track.artworkUri?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        }.getOrNull()
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaId(track.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .setArtworkUri(artUri)
                    .build(),
            )
            .build()
    }

    fun playQueue(
        tracks: List<AudioTrack>,
        startIndex: Int,
        loopContext: Boolean = false,
        loopStartIndex: Int = 0,
        contextLabel: String? = null,
        isRecovery: Boolean = false,
    ) {
        if (tracks.isEmpty()) return
        // v1.1.5: full-chain instrumentation — every play tap leaves
        // a step trail in the Diagnostics log so a phone failure
        // names the exact step that died.
        val startTrack = tracks[startIndex.coerceIn(0, tracks.size - 1)]
        com.sonora.audio.data.DiagLog.log(
            "player",
            "play tap: id=${startTrack.id} src=${startTrack.sourceType} " +
                "queue=${tracks.size} index=$startIndex connected=${controller != null} " +
                "ctrl=${controller?.let { System.identityHashCode(it) } ?: 0}",
        )
        // v1.1.9 (AUDIT P0-1/P0-3): every tap starts a new
        // verification generation, gets a fresh error-refresh budget
        // and a fresh watchdog recovery attempt.
        playGeneration++
        if (!isRecovery) recoveryAttempts = 0
        errorRefreshAttempted.clear()
        errorRefreshCounts.clear()
        _manualBlockEnd.value = -1
        _loopContext.value = loopContext
        _loopStartIndex.value =
            if (loopContext) loopStartIndex.coerceIn(0, tracks.size - 1) else 0
        if (contextLabel != null) _contextLabel.value = contextLabel
        playHistory.clear()
        shufflePlayed.clear()
        queueEndedFiredFor = -1
        stallJob?.cancel()
        watchdogJob?.cancel()
        // v1.1.18: a fresh queue retires any pending burst dispatch,
        // settle check and error retry from the previous queue.
        cancelBurstWork()
        errorRetryJob?.cancel()
        errorRetryJob = null
        pausedRestorePending = false
        consecutiveErrors = 0
        navigatingHistory = false
        refreshCrossfadeSetting()
        noteCommand()
        noteManualSkip()
        // v1.1.17: the tap is acknowledged NOW — the pending
        // indicator and the tap-to-sound instrument arm at the tap
        // itself, not when sound starts, so even a tap that must
        // wait for a (re)connection shows its row as loading.
        armTapMark(startTrack.id)
        // Health is a LIVE session: a zombie or missing controller
        // stashes this tap (generation-tagged) and the connect
        // success handler replays it exactly once — the tap is
        // never written into a dead object.
        val c = liveController() ?: run {
            pendingPlayReq = PendingPlay(
                tracks, startIndex.coerceIn(0, tracks.size - 1), playGeneration,
                loopContext, _loopStartIndex.value, contextLabel,
            )
            ensureConnected("play tap")
            return
        }
        // v1.1.7: pre-flight the command gate. MediaController's
        // Player methods return void and silently no-op when a
        // command is missing from availableCommands (no future to
        // observe — in Media3 1.11.1 only sendCustomCommand /
        // setRating return ListenableFutures), so a rejection is
        // detected HERE, by name, instead of vanishing.
        run {
            val liveCmds = c.availableCommands
            val missing = buildList {
                if (!liveCmds.contains(Player.COMMAND_SET_MEDIA_ITEM)) add("SET_MEDIA_ITEM")
                if (!liveCmds.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS)) add("CHANGE_MEDIA_ITEMS")
                if (!liveCmds.contains(Player.COMMAND_PREPARE)) add("PREPARE")
                if (!liveCmds.contains(Player.COMMAND_PLAY_PAUSE)) add("PLAY_PAUSE")
            }
            if (missing.isNotEmpty()) {
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "command rejected at play tap: controller lacks " +
                        missing.joinToString(",") +
                        " (available=${liveCmds.size()}) — the session accepted " +
                        "this controller without playback commands",
                )
                _messages.tryEmit("Playback commands unavailable — please restart the app")
            }
        }
        singleMode = computeSingleMode()
        _queue.value = tracks
        _currentIndex.value = startIndex.coerceIn(0, tracks.size - 1)
        pushTimelineMode()
        // v1.1.4: a play tap must never fail silently. Any exception
        // in the player calls is logged with its reason and surfaced
        // to the user; the queue state above stays truthful (the
        // tapped song is shown, paused, ready to retry).
        try {
            if (singleMode) {
                c.setMediaItem(mediaItem(tracks[_currentIndex.value]))
            } else {
                c.setMediaItems(tracks.map { mediaItem(it) }, _currentIndex.value, 0L)
            }
            c.setPlaybackSpeed(_speed.value)
            c.repeatMode = SonoraLogic.effectivePlayerRepeatMode(
                _repeatMode.value, _loopContext.value, singleMode,
            )
            c.prepare()
            c.play()
            com.sonora.audio.data.DiagLog.log(
                "player",
                "setMediaItems(${if (singleMode) 1 else tracks.size}) + prepare + play() " +
                    "issued for ${startTrack.id} (singleMode=$singleMode)",
            )
        } catch (t: Throwable) {
            com.sonora.audio.data.DiagLog.log(
                "player",
                "playQueue failed for ${tracks[_currentIndex.value].id}: " +
                    "${t.javaClass.simpleName}: ${t.message}",
            )
            _messages.tryEmit("Couldn't start playback — tap the song to try again")
            return
        }
        queueChanged()
        prewarmNext(_currentIndex.value)
        armSettleCheck()
        // v1.1.9 (AUDIT P0-1/P0-3): the post-tap watchdog is
        // ACTIONABLE now. 3.2 s after the tap the pure verdict
        // checks the REAL player (live connection, timeline,
        // playWhenReady, index). RECOVER tears the session down,
        // reconnects and replays this tap exactly once via the
        // pending-recovery slot; a second failure rolls the
        // optimistic _isPlaying back and tells the user plainly.
        // Any intentional transport action bumps playGeneration
        // first, so a user pause/skip inside the window is never
        // misread as a failed tap.
        // v1.1.18: the verdict additionally stands down while
        // commands are still flowing or the player has already
        // transitioned since the tap (auto-advance / error skip) —
        // it judges a genuinely dead player, never a busy one.
        val gen = playGeneration
        val tappedIndex = _currentIndex.value
        val transitionsAtArm = transitionCounter
        watchdogJob = scope.launch {
            delay(3_200)
            if (released || gen != playGeneration) return@launch
            val live = controller
            val verdict = SonoraLogic.watchdogVerdict(
                connected = live?.isConnected() == true,
                playbackState = live?.playbackState ?: Player.STATE_IDLE,
                mediaItemCount = live?.mediaItemCount ?: 0,
                currentIndex = live?.currentMediaItemIndex ?: -1,
                expectedIndex = if (singleMode) 0 else tappedIndex,
                playWhenReady = live?.playWhenReady ?: false,
                msSinceLastCommand =
                    android.os.SystemClock.uptimeMillis() - lastCommandAtMs,
                transitionsSinceArm = transitionCounter - transitionsAtArm,
            )
            if (verdict != SonoraLogic.WatchdogVerdict.RECOVER &&
                (transitionCounter != transitionsAtArm ||
                    android.os.SystemClock.uptimeMillis() - lastCommandAtMs <
                    SonoraLogic.WATCHDOG_COMMAND_QUIET_MS)
            ) {
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "watchdog: standing down for ${startTrack.id} — " +
                        "commands/transitions still flowing",
                )
            }
            if (verdict != SonoraLogic.WatchdogVerdict.RECOVER) return@launch
            com.sonora.audio.data.DiagLog.log(
                "player",
                "watchdog: 3.2s after play tap for ${startTrack.id} the player " +
                    "did not start (state=${live?.playbackState} items=${live?.mediaItemCount} " +
                    "pwr=${live?.playWhenReady}) — commands never landed",
            )
            if (recoveryAttempts < 1) {
                recoveryAttempts++
                pendingRecovery = PendingPlay(
                    tracks, tappedIndex, gen,
                    _loopContext.value, _loopStartIndex.value, _contextLabel.value,
                )
                _messages.tryEmit("Playback reconnected — retrying your song")
                live?.let { teardownZombie(it) }
                connect()
            } else {
                _isPlaying.value = false
                if (_pendingTrackId.value == startTrack.id) _pendingTrackId.value = null
                tapMarkId = null
                _messages.tryEmit("Couldn't start playback — tap the song to try again")
            }
        }
    }

    /**
     * v1.1.17: applies the app layer's BACKGROUND stale-link pass
     * to the live queue. Since v1.1.17 a list tap plays immediately
     * with the URLs the list fetch produced; MainActivity then
     * re-resolves any track the repository still considers stale
     * and hands the results here. Only links that actually changed
     * are applied: the queue entry is updated, and in gapless mode
     * a NON-current item is swapped into the timeline so its
     * prefetch uses the live link. The current item is never
     * disturbed — it is already playing from a working link, and
     * if that link dies the error path force-refreshes it.
     * Main thread (the controller's thread) only, like every other
     * queue operation here.
     */
    fun applyRefreshedTracks(refreshed: List<AudioTrack>, forGeneration: Int) {
        if (refreshed.isEmpty()) return
        // v1.1.18 (Workstream B): this pass was launched against an
        // older queue — the user has tapped on since. Applying it
        // would replaceMediaItem items of a queue it no longer
        // describes (the loading item included), restarting loads
        // the player is mid-flight on. Drop it wholesale.
        if (forGeneration != queueGenerationCounter) {
            com.sonora.audio.data.DiagLog.log(
                "player",
                "background URL refresh dropped: stale generation " +
                    "$forGeneration != $queueGenerationCounter (queue moved on)",
            )
            return
        }
        val q = _queue.value
        if (q.isEmpty()) return
        val byId = refreshed.associateBy { it.id }
        val c = if (singleMode) null else liveController()
        var updated: MutableList<AudioTrack>? = null
        var changed = 0
        q.forEachIndexed { idx, old ->
            val fresh = byId[old.id]
            if (fresh != null && fresh.mediaUri != old.mediaUri) {
                val list = updated ?: q.toMutableList().also { updated = it }
                list[idx] = fresh
                changed++
                if (idx != _currentIndex.value && c != null && idx in 0 until c.mediaItemCount) {
                    c.replaceMediaItem(idx, mediaItem(fresh))
                }
            }
        }
        if (changed > 0) {
            _queue.value = updated!!
            com.sonora.audio.data.DiagLog.log(
                "player", "background URL refresh updated $changed queue link(s)",
            )
        }
    }

    private var prewarmJob: Job? = null

    /**
     * v1.1.17 (Workstream A-d): once a song starts, the NEXT queue
     * item's stream URL is resolved in the background if (and only
     * if) the repository considers it stale — the freshness gate
     * inside the refresher makes this a no-op for fresh links.
     * Gapless mode's own prefetch then opens a live link instead
     * of discovering a dead one at the transition; in single-item
     * mode the refreshed queue entry is what the later start reads.
     */
    private fun prewarmNext(afterIndex: Int) {
        val refresher = trackRefresher ?: return
        prewarmJob?.cancel()
        prewarmJob = scope.launch {
            // v1.1.34: in a loop queue the song after the last is
            // the loop-start song — prewarm that link too.
            val nextIndex = if (_loopContext.value) {
                SonoraLogic.loopNextIndex(
                    afterIndex, _queue.value.size, _loopStartIndex.value,
                )
            } else afterIndex + 1
            val next = _queue.value.getOrNull(nextIndex) ?: return@launch
            if (next.sourceType != SourceTypes.SAAVN) return@launch
            val fresh = runCatching { refresher(next) }.getOrNull() ?: return@launch
            if (fresh.mediaUri == next.mediaUri) return@launch
            // v1.1.18: a transition may have landed while the
            // refresh was in flight — the "next" item is now the
            // CURRENT (loading) item, and replaceMediaItem on it
            // would discard its in-flight load. Never touch it.
            if (nextIndex == _currentIndex.value) return@launch
            val q = _queue.value
            if (q.getOrNull(nextIndex)?.id != next.id) return@launch
            val updated = q.toMutableList()
            updated[nextIndex] = fresh
            _queue.value = updated
            if (!singleMode && nextIndex != _currentIndex.value) {
                liveController()?.let { live ->
                    if (nextIndex in 0 until live.mediaItemCount) {
                        live.replaceMediaItem(nextIndex, mediaItem(fresh))
                    }
                }
            }
            com.sonora.audio.data.DiagLog.log(
                "player", "pre-warmed next track's stream URL (${next.id})",
            )
        }
    }

    // ---------- v1.1.18 (Workstream B): coalesced transport dispatch ----------

    /**
     * The bounded self-check armed after every dispatched start:
     * 1.5 s later, if NO newer command has flowed and the player is
     * still IDLE with items loaded and play intent set — the
     * prepare was lost — re-issue prepare + play exactly once.
     * BUFFERING is progress and is never touched; a newer command
     * (generation bump) retires the check silently.
     */
    private fun armSettleCheck() {
        settleJob?.cancel()
        val gen = playGeneration
        settleJob = scope.launch {
            delay(1_500)
            if (released || gen != playGeneration) return@launch
            val c = controller ?: return@launch
            if (!c.isConnected()) return@launch
            if (c.playbackState == Player.STATE_IDLE &&
                c.mediaItemCount > 0 && c.playWhenReady
            ) {
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "settle check: player still IDLE 1.5s after commands settled — " +
                        "re-issuing prepare+play once",
                )
                runCatching { c.prepare(); c.play() }
            }
        }
    }

    /** The index a pending coalesced burst would land on right now; -1 = no-op. */
    private fun pendingTargetIndex(): Int {
        burstAbsolute?.let { return it }
        val q = _queue.value
        if (singleMode && _shuffle.value && q.size > 1) {
            // Single-mode shuffle uses the shuffle bag so every track
            // plays once per cycle without repeats.
            return pickShuffleTarget(q.size, _currentIndex.value)
        }
        val landed = SonoraLogic.burstLandingIndex(
            burstBaseIndex, burstSteps, q.size, wrapAll(),
        )
        // v1.1.34: a forward burst wrapping past the end lands on
        // the loop-start song (Search: first trending), not index 0.
        return if (_loopContext.value && burstSteps > 0 &&
            landed == 0 && _loopStartIndex.value > 0
        ) _loopStartIndex.value else landed
    }

    /**
     * Executes one step-dispatch. A single ±1 step in gapless mode
     * uses the LEGACY ExoPlayer commands (seekToNext/Previous
     * MediaItem), preserving their repeat/shuffle semantics exactly;
     * anything else (single-item mode, a multi-step burst) seeks
     * straight to the computed landing index — one load instead of
     * a chain of abandoned loads.
     */
    private fun executeStepDispatch(steps: Int, target: Int) {
        val q = _queue.value
        if (target !in q.indices) return
        armTapMark(q[target].id)
        if (singleMode) {
            setSingleItemAndPlay(target, autoplay = true)
        } else {
            val c = liveController() ?: return
            // v1.1.34: a loop wrap step (last -> loop-start, or
            // first -> last) seeks straight to the target; the
            // player's own next/previous would land on index 0 /
            // restart at the edge.
            val wrapsEdge = _loopContext.value &&
                ((steps == 1 && _currentIndex.value >= q.size - 1) ||
                    (steps == -1 && _currentIndex.value <= 0))
            when {
                wrapsEdge -> { c.seekTo(target, 0L); c.play() }
                steps == 1 -> { c.seekToNextMediaItem(); c.play() }
                steps == -1 -> { c.seekToPreviousMediaItem(); c.play() }
                else -> { c.seekTo(target, 0L); c.play() }
            }
        }
        armSettleCheck()
    }

    /** Executes an absolute-index dispatch (a queue-row tap). */
    private fun executeTargetIndex(target: Int) {
        val q = _queue.value
        if (target !in q.indices) return
        armTapMark(q[target].id)
        if (singleMode) {
            setSingleItemAndPlay(target, autoplay = true)
        } else {
            val c = liveController() ?: return
            c.seekTo(target, 0L)
            c.play()
        }
        armSettleCheck()
    }

    private fun scheduleBurstDispatch() {
        burstDispatchJob?.cancel()
        burstDispatchJob = scope.launch {
            delay(140)
            if (!burstGate.onTrailingDispatch(android.os.SystemClock.uptimeMillis())) {
                return@launch
            }
            burstDispatchCount++
            val target = pendingTargetIndex()
            val commands = burstCommandCount
            val dispatches = burstDispatchCount
            burstBaseIndex = -1
            burstSteps = 0
            burstAbsolute = null
            burstCommandCount = 0
            burstDispatchCount = 0
            if (commands > 1) {
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "transport burst: $commands commands -> $dispatches dispatches " +
                        "(${commands - dispatches} coalesced), target index $target",
                )
            }
            if (target >= 0) {
                // A coalesced burst dispatches by landing index,
                // never by legacy per-step seeks.
                executeTargetIndex(target)
            }
        }
    }

    /**
     * One next/previous intent. The first intent of a burst
     * dispatches immediately (a lone tap feels instant); intents
     * inside the burst window coalesce into one trailing dispatch
     * to the accumulated landing index.
     *
     * v1.1.18 (Workstream E): there is NO restart rule anymore —
     * the legacy single-mode ">3 s in → restart the song" branch
     * that used to live here is deleted at the user's order.
     * Previous ALWAYS steps to the previous item (see previous()).
     */
    private fun requestStep(delta: Int) {
        noteCommand()
        burstCommandCount++
        val now = android.os.SystemClock.uptimeMillis()
        when (burstGate.onIntent(now)) {
            SonoraLogic.BurstGate.Decision.DISPATCH_NOW -> {
                burstGate.onDispatched(now)
                burstDispatchCount++
                if (burstCommandCount <= 1) {
                    burstCommandCount = 0
                    burstDispatchCount = 0
                }
                var target = SonoraLogic.burstLandingIndex(
                    _currentIndex.value, delta, _queue.value.size, wrapAll(),
                )
                // v1.1.34: Next on the last loop song goes to the
                // loop-start song (Search: first trending).
                if (_loopContext.value && delta > 0 &&
                    _currentIndex.value >= _queue.value.size - 1 &&
                    _queue.value.size > 1
                ) {
                    target = _loopStartIndex.value
                }
                if (target >= 0) {
                    executeStepDispatch(delta, target)
                } else if (delta < 0) {
                    // v1.1.18 (E) queue edge: Previous on the FIRST
                    // item with no repeat-all wrap — there is no
                    // earlier item, so the press restarts the first
                    // song (the same edge rule forcePreviousItem
                    // has always used; repeat-all wraps instead,
                    // via the landing index above).
                    liveController()?.seekTo(0L)
                }
            }
            SonoraLogic.BurstGate.Decision.COALESCE -> {
                if (burstAbsolute != null) {
                    burstBaseIndex = burstAbsolute!!
                    burstAbsolute = null
                    burstSteps = 0
                } else if (burstBaseIndex < 0) {
                    burstBaseIndex = _currentIndex.value
                    burstSteps = 0
                }
                burstSteps += delta
                scheduleBurstDispatch()
            }
        }
    }

    /** One absolute-index intent (playAt): same gate, absolute target. */
    private fun requestAbsolute(index: Int) {
        noteCommand()
        burstCommandCount++
        val now = android.os.SystemClock.uptimeMillis()
        when (burstGate.onIntent(now)) {
            SonoraLogic.BurstGate.Decision.DISPATCH_NOW -> {
                burstGate.onDispatched(now)
                burstDispatchCount++
                if (burstCommandCount <= 1) {
                    burstCommandCount = 0
                    burstDispatchCount = 0
                }
                executeTargetIndex(index)
            }
            SonoraLogic.BurstGate.Decision.COALESCE -> {
                burstAbsolute = index
                burstBaseIndex = index
                burstSteps = 0
                scheduleBurstDispatch()
            }
        }
    }

    /** Restores a persisted queue paused (process-death recovery). */
    fun restoreQueue(tracks: List<AudioTrack>, index: Int, positionMs: Long) {
        if (tracks.isEmpty()) return
        val safePos = positionMs.coerceAtLeast(0L)
        // v1.1.9 (AUDIT P1-3): a restore that arrives before the
        // connection is STASHED and run by the connect handler —
        // never silently dropped.
        val c = liveController() ?: run {
            pendingRestore = Triple(tracks, index, safePos)
            ensureConnected("restoreQueue")
            return
        }
        pausedRestorePending = true
        consecutiveErrors = 0
        navigatingHistory = false
        refreshCrossfadeSetting()
        singleMode = computeSingleMode()
        // v1.1.34: a restored queue is a list context — it loops.
        _loopContext.value = true
        _loopStartIndex.value = 0
        _queue.value = tracks
        _currentIndex.value = index.coerceIn(0, tracks.size - 1)
        pushTimelineMode()
        c.repeatMode = SonoraLogic.effectivePlayerRepeatMode(
            _repeatMode.value, _loopContext.value, singleMode,
        )
        if (singleMode) {
            c.setMediaItem(mediaItem(tracks[_currentIndex.value]), safePos)
        } else {
            c.setMediaItems(tracks.map { mediaItem(it) }, _currentIndex.value, safePos)
        }
        c.setPlaybackSpeed(_speed.value)
        c.prepare()
        c.pause()
        queueChanged()
    }

    /**
     * v1.1.9 (AUDIT P1-1): the single-item-mode start path. A Saavn
     * track's signed URL may have gone stale since the queue was
     * built, so when a refresher is wired the item is re-resolved
     * FIRST and only then loaded — guarded by the tap's generation
     * and the target index/id, so a superseded skip can never load
     * the wrong song. Non-SAAVN tracks (and no-refresher builds)
     * load immediately, exactly as before.
     */
    private var navigatingHistory = false

    private fun setSingleItemAndPlay(index: Int, autoplay: Boolean) {
        val track = _queue.value.getOrNull(index) ?: return
        val c = liveController() ?: return
        // v1.1.31: play history for shuffle Previous (single mode
        // changes the index here, before any transition fires).
        val wasHistoryNav = navigatingHistory
        navigatingHistory = false
        if (!wasHistoryNav && index != _currentIndex.value && _currentIndex.value in _queue.value.indices) {
            playHistory += _currentIndex.value
            if (playHistory.size > 200) playHistory.removeAt(0)
            shufflePlayed += _currentIndex.value
        }
        _currentIndex.value = index
        if (_manualBlockEnd.value in 0..index) _manualBlockEnd.value = -1
        pushTimelineMode()
        val refresher = trackRefresher
        if (track.sourceType != SourceTypes.SAAVN || refresher == null) {
            c.setMediaItem(mediaItem(track))
            c.prepare()
            if (autoplay) c.play()
            return
        }
        if (track.mediaUri.isNotBlank()) {
            c.setMediaItem(mediaItem(track))
            c.prepare()
            if (autoplay) c.play()
            // Keep the queue entry fresh in the background without
            // delaying start; if the current link fails, onPlayerError
            // force-refreshes and retries in place.
            val gen = playGeneration
            scope.launch {
                val fresh = runCatching { refresher(track) }.getOrNull() ?: return@launch
                if (gen != playGeneration) return@launch
                val cur = _queue.value
                if (cur.getOrNull(index)?.id != track.id) return@launch
                if (fresh.mediaUri != track.mediaUri) {
                    val updated = cur.toMutableList()
                    updated[index] = fresh
                    _queue.value = updated
                    com.sonora.audio.data.DiagLog.log(
                        "player", "background-refreshed stream URL for ${track.id}",
                    )
                }
            }
            return
        }
        val gen = playGeneration
        scope.launch {
            val fresh = runCatching { refresher(track) }.getOrNull()
            if (gen != playGeneration) return@launch // a newer action owns the player
            val cur = _queue.value
            if (cur.getOrNull(index)?.id != track.id) return@launch
            val target = if (fresh != null && fresh.mediaUri != track.mediaUri) {
                val updated = cur.toMutableList()
                updated[index] = fresh
                _queue.value = updated
                com.sonora.audio.data.DiagLog.log(
                    "player", "refreshed stale stream URL for ${track.id} before single-item start",
                )
                fresh
            } else {
                track
            }
            val live = liveController() ?: return@launch
            live.setMediaItem(mediaItem(target))
            live.prepare()
            if (autoplay) live.play()
        }
    }

    fun playAt(index: Int) {
        val q = _queue.value
        if (index !in q.indices) return
        noteManualSkip()
        bumpVerification()
        // v1.1.17: a queue-row tap is a play tap — same pending
        // indicator + tap-to-sound instrument as a list tap (the
        // mark is armed at dispatch, in executeTargetIndex).
        // v1.1.18: the tap goes through the burst gate — a lone tap
        // dispatches immediately; taps landing inside a skip burst
        // coalesce into the burst's single trailing dispatch.
        requestAbsolute(index)
    }

    fun addToQueue(track: AudioTrack) {
        // v1.1.31: manual queue priority — the song joins the
        // manual block right after the current song (tap order
        // preserved) and plays before the remaining context,
        // instead of waiting at the very end of the queue.
        invalidateVerification()
        val q = _queue.value.toMutableList()
        if (q.isEmpty()) {
            q.add(track)
            _queue.value = q
            _currentIndex.value = 0
            _manualBlockEnd.value = 1
            pushTimelineMode()
            if (singleMode) {
                setSingleItemAndPlay(0, autoplay = false)
            } else {
                liveController()?.let { c ->
                    c.setMediaItem(mediaItem(track))
                    c.prepare()
                }
            }
            queueChanged()
            _messages.tryEmit("Added to queue")
            return
        }
        val insertAt = SonoraLogic.manualInsertIndex(
            _currentIndex.value, _manualBlockEnd.value, q.size,
        )
        q.add(insertAt, track)
        _queue.value = q
        _manualBlockEnd.value = insertAt + 1
        pushTimelineMode()
        if (!singleMode) {
            liveController()?.let { c ->
                c.addMediaItem(insertAt.coerceIn(0, c.mediaItemCount), mediaItem(track))
            }
        }
        queueChanged()
        _messages.tryEmit("Added to queue")
    }

    fun addAllToQueue(tracks: List<AudioTrack>) {
        if (tracks.isEmpty()) return
        invalidateVerification()
        val q = _queue.value.toMutableList()
        if (q.isEmpty()) {
            q.addAll(tracks)
            _queue.value = q
            _currentIndex.value = 0
            _manualBlockEnd.value = tracks.size
            pushTimelineMode()
            if (singleMode) {
                setSingleItemAndPlay(0, autoplay = false)
            } else {
                liveController()?.let { c ->
                    c.setMediaItems(tracks.map { mediaItem(it) }, 0, 0L)
                    c.prepare()
                }
            }
            queueChanged()
            _messages.tryEmit("Added ${tracks.size} songs to queue")
            return
        }
        val insertAt = SonoraLogic.manualInsertIndex(
            _currentIndex.value, _manualBlockEnd.value, q.size,
        )
        q.addAll(insertAt, tracks)
        _queue.value = q
        _manualBlockEnd.value = insertAt + tracks.size
        pushTimelineMode()
        if (!singleMode) {
            liveController()?.let { c ->
                val safeAt = insertAt.coerceIn(0, c.mediaItemCount)
                c.addMediaItems(safeAt, tracks.map { mediaItem(it) })
            }
        }
        queueChanged()
        _messages.tryEmit("Added ${tracks.size} songs to queue")
    }

    fun playNext(track: AudioTrack) {
        // v1.1.31: repeated Play next keeps tap order — each new
        // song joins the END of the manual block instead of
        // jumping in front of earlier Play next songs.
        invalidateVerification()
        val q = _queue.value.toMutableList()
        if (q.isEmpty()) {
            q.add(track)
            _queue.value = q
            _currentIndex.value = 0
            _manualBlockEnd.value = 1
            pushTimelineMode()
            if (singleMode) {
                setSingleItemAndPlay(0, autoplay = false)
            } else {
                liveController()?.let { c ->
                    c.setMediaItem(mediaItem(track))
                    c.prepare()
                }
            }
            queueChanged()
            _messages.tryEmit("Plays next")
            return
        }
        val insertAt = SonoraLogic.manualInsertIndex(
            _currentIndex.value, _manualBlockEnd.value, q.size,
        )
        q.add(insertAt, track)
        _queue.value = q
        _manualBlockEnd.value = insertAt + 1
        pushTimelineMode()
        if (!singleMode) {
            liveController()?.let { c ->
                c.addMediaItem(insertAt.coerceIn(0, c.mediaItemCount), mediaItem(track))
            }
        }
        queueChanged()
        _messages.tryEmit("Plays next")
    }

    /**
     * v1.1.3 (item 18B): swaps the queue for a Search CONTEXT queue
     * without interrupting the currently playing song. Multi-item
     * mode edits the timeline around the current item (remove tail,
     * append context tail, remove head, insert context head — the
     * current item is never removed, so playback never restarts).
     * Single-item mode only replaces the app-side queue state; the
     * manual advance logic reads it from there.
     */
    fun replaceQueueKeepingCurrent(
        queue: List<AudioTrack>,
        currentTrackId: String,
        loopContext: Boolean = false,
        loopStartIndex: Int = 0,
    ) {
        val target = queue.indexOfFirst { it.id == currentTrackId }
        if (target < 0) return
        invalidateVerification()
        _loopContext.value = loopContext
        _loopStartIndex.value =
            if (loopContext) loopStartIndex.coerceIn(0, queue.size - 1) else 0
        pushEffectiveRepeat()
        if (singleMode) {
            _queue.value = queue
            _currentIndex.value = target
            queueChanged()
            return
        }
        val c = liveController() ?: return
        // v1.1.4: the timeline edit follows the pure, unit-tested
        // plan (SonoraLogic.planContextSwap) — the playing item is
        // never removed, and a stale swap (a newer tap already
        // superseded this one) is refused instead of applied. Any
        // failure leaves the playing song and the old queue intact:
        // the context queue is an enhancement, never a precondition
        // for playback.
        try {
            val timelineIds = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
            val plan = SonoraLogic.planContextSwap(
                timelineIds, c.currentMediaItemIndex, queue.map { it.id }, currentTrackId,
            ) ?: run {
                // v1.1.18 (F): this refusal used to be silent —
                // log it so a dropped queue extension is provable
                // from Diagnostics.
                com.sonora.audio.data.DiagLog.log(
                    "player",
                    "context swap refused for $currentTrackId: timeline no longer matches",
                )
                return
            }
            val byId = queue.associateBy { it.id }
            if (c.mediaItemCount > plan.removeTailFrom) {
                c.removeMediaItems(plan.removeTailFrom, c.mediaItemCount)
            }
            if (plan.tailIds.isNotEmpty()) {
                c.addMediaItems(
                    plan.removeTailFrom,
                    plan.tailIds.mapNotNull { byId[it] }.map { mediaItem(it) },
                )
            }
            if (plan.removeHeadCount > 0) c.removeMediaItems(0, plan.removeHeadCount)
            if (plan.headIds.isNotEmpty()) {
                c.addMediaItems(0, plan.headIds.mapNotNull { byId[it] }.map { mediaItem(it) })
            }
        } catch (t: Throwable) {
            com.sonora.audio.data.DiagLog.log(
                "player",
                "context swap failed for $currentTrackId (song keeps playing): " +
                    "${t.javaClass.simpleName}: ${t.message}",
            )
            return
        }
        _queue.value = queue
        _currentIndex.value = target
        queueChanged()
    }

    fun moveItem(from: Int, to: Int) {
        val q = _queue.value.toMutableList()
        if (from !in q.indices || to !in q.indices || from == to) return
        invalidateVerification()
        val item = q.removeAt(from)
        q.add(to, item)
        _queue.value = q
        _currentIndex.value =
            SonoraLogic.reorderIndexAfterMove(_currentIndex.value, from, to)
        if (_manualBlockEnd.value >= 0) {
            val end = _manualBlockEnd.value
            if (from < end && to >= end) _manualBlockEnd.value = (end - 1).coerceAtLeast(0)
            else if (from >= end && to < end) _manualBlockEnd.value = (end + 1).coerceAtMost(q.size)
        }
        if (!singleMode) liveController()?.moveMediaItem(from, to)
        queueChanged()
    }

    fun removeAt(index: Int) {
        val q = _queue.value.toMutableList()
        if (index !in q.indices) return
        invalidateVerification()
        val wasCurrent = index == _currentIndex.value
        q.removeAt(index)
        _queue.value = q
        if (_manualBlockEnd.value > index) {
            _manualBlockEnd.value = (_manualBlockEnd.value - 1).coerceAtLeast(0)
        }
        val c = liveController()
        if (!singleMode && c != null && index in 0 until c.mediaItemCount) {
            c.removeMediaItem(index)
        }
        if (q.isEmpty()) {
            _currentIndex.value = -1
            _manualBlockEnd.value = -1
            pausedRestorePending = false
            consecutiveErrors = 0
            _loopContext.value = false
            _loopStartIndex.value = 0
            pushEffectiveRepeat()
            // v1.1.9 (AUDIT P1-2): removing the last item IS an
            // explicit clear — persistence must delete the save.
            queueExplicitlyCleared = true
            c?.stop()
            c?.clearMediaItems()
        } else if (wasCurrent) {
            _currentIndex.value = index.coerceAtMost(q.size - 1)
            if (singleMode) {
                setSingleItemAndPlay(_currentIndex.value, autoplay = _isPlaying.value)
            }
        } else if (index < _currentIndex.value) {
            _currentIndex.value -= 1
        }
        pushTimelineMode()
        queueChanged()
    }

    fun clearQueue() {
        invalidateVerification()
        pausedRestorePending = false
        consecutiveErrors = 0
        navigatingHistory = false
        pendingPlayReq = null
        pendingRecovery = null
        pendingRestore = null
        _loopContext.value = false
        _loopStartIndex.value = 0
        pushEffectiveRepeat()
        _queue.value = emptyList()
        _currentIndex.value = -1
        _manualBlockEnd.value = -1
        pushTimelineMode()
        // v1.1.9 (AUDIT P1-2): flag the explicit clear so the
        // persistence layer deletes the saved queue instead of the
        // empty state being skipped (and the old queue resurrecting
        // on the next launch).
        queueExplicitlyCleared = true
        liveController()?.stop()
        liveController()?.clearMediaItems()
        queueChanged()
    }

    /**
     * v1.1.9 (AUDIT P1-6): a gapless/crossfade settings change
     * applies to the LIVE session — the timeline shape and the
     * notification's nav layout are rebuilt at the current
     * index/position, preserving play state. Before this, the
     * change only took effect on the next playQueue.
     */
    fun applyGaplessCrossfadeChanged() {
        refreshCrossfadeSetting()
        val newSingle = computeSingleMode()
        if (newSingle == singleMode) {
            pushTimelineMode()
            return
        }
        singleMode = newSingle
        pushTimelineMode()
        pushEffectiveRepeat()
        val q = _queue.value
        if (q.isEmpty()) return
        val c = liveController() ?: return
        val idx = _currentIndex.value.coerceIn(0, q.size - 1)
        val pos = runCatching { c.currentPosition }.getOrDefault(0L)
        val wasPlaying = c.playWhenReady
        try {
            if (singleMode) {
                c.setMediaItem(mediaItem(q[idx]), pos)
            } else {
                c.setMediaItems(q.map { mediaItem(it) }, idx, pos)
            }
            c.prepare()
            if (wasPlaying) c.play() else c.pause()
            com.sonora.audio.data.DiagLog.log(
                "player", "gapless/crossfade change applied live (singleMode=$singleMode)",
            )
        } catch (t: Throwable) {
            com.sonora.audio.data.DiagLog.log(
                "player",
                "applyGaplessCrossfadeChanged failed: ${t.javaClass.simpleName}: ${t.message}",
            )
        }
    }

    // ---------- transport ----------

    fun togglePlayPause() {
        invalidateVerification()
        noteCommand()
        pausedRestorePending = false
        consecutiveErrors = 0
        val c = liveController() ?: run { ensureConnected("togglePlayPause"); return }
        if (c.isPlaying || c.playWhenReady) {
            c.pause()
            if (c.volume != 1f) c.setVolume(1f)
        } else {
            when (SonoraLogic.playRecoveryAction(c.playbackState, c.mediaItemCount)) {
                SonoraLogic.PlayRecovery.PREPARE -> c.prepare()
                SonoraLogic.PlayRecovery.RESTART_CURRENT ->
                    c.seekTo(c.currentMediaItemIndex, androidx.media3.common.C.TIME_UNSET)
                SonoraLogic.PlayRecovery.NONE -> Unit
            }
            c.play()
        }
    }

    fun play() {
        invalidateVerification()
        noteCommand()
        pausedRestorePending = false
        consecutiveErrors = 0
        val c = liveController() ?: run { ensureConnected("play"); return }
        when (SonoraLogic.playRecoveryAction(c.playbackState, c.mediaItemCount)) {
            SonoraLogic.PlayRecovery.PREPARE -> c.prepare()
            SonoraLogic.PlayRecovery.RESTART_CURRENT ->
                c.seekTo(c.currentMediaItemIndex, androidx.media3.common.C.TIME_UNSET)
            SonoraLogic.PlayRecovery.NONE -> Unit
        }
        c.play()
    }

    fun pause() {
        invalidateVerification()
        noteCommand()
        pausedRestorePending = false
        _pendingTrackId.value = null
        tapMarkId = null
        liveController()?.let {
            it.pause()
            if (it.volume != 1f) it.setVolume(1f)
        }
    }

    fun forcePreviousItem() {
        noteManualSkip()
        invalidateVerification()
        noteCommand()
        pausedRestorePending = false
        consecutiveErrors = 0
        val c = liveController() ?: return
        val wrap = wrapAll()
        if (singleMode) {
            val q = _queue.value
            val target = SonoraLogic.previousItemIndex(_currentIndex.value, q.size, wrap)
            if (target < 0) {
                c.seekTo(0L)
                return
            }
            setSingleItemAndPlay(target, autoplay = true)
        } else {
            val target = SonoraLogic.previousItemIndex(
                c.currentMediaItemIndex, c.mediaItemCount, wrap,
            )
            if (target < 0) {
                c.seekTo(0L)
                return
            }
            c.seekTo(target, 0L)
            c.play()
        }
    }

    private fun pickShuffleTarget(size: Int, current: Int): Int {
        if (size <= 1) return -1
        if (current in 0 until size) shufflePlayed += current
        val pick = SonoraLogic.shuffleBagPick(
            size, current, shufflePlayed,
            kotlin.random.Random.nextInt(1_000_000),
        )
        if (pick >= 0 && shufflePlayed.size >= size - 1) shufflePlayed.clear()
        return pick
    }

    fun next() {
        noteManualSkip()
        bumpVerification()
        pausedRestorePending = false
        consecutiveErrors = 0
        if (!singleMode && _shuffle.value) {
            noteCommand()
            val c = liveController() ?: return
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                c.play()
            } else if (wrapAll() && _queue.value.isNotEmpty()) {
                val wrapIdx = if (_loopContext.value) _loopStartIndex.value.coerceIn(_queue.value.indices) else 0
                c.seekTo(wrapIdx, 0L)
                c.play()
            }
            return
        }
        if (singleMode && _shuffle.value && _queue.value.size > 1) {
            val r = pickShuffleTarget(_queue.value.size, _currentIndex.value)
            if (r >= 0) requestAbsolute(r)
            return
        }
        requestStep(+1)
    }

    fun previous() {
        noteManualSkip()
        bumpVerification()
        pausedRestorePending = false
        consecutiveErrors = 0
        com.sonora.audio.data.DiagLog.log(
            "player",
            "previous pressed: always-item rule (index ${_currentIndex.value})",
        )
        if (_shuffle.value && playHistory.isNotEmpty()) {
            noteCommand()
            val target = playHistory.removeAt(playHistory.lastIndex)
            if (target in _queue.value.indices && target != _currentIndex.value) {
                navigatingHistory = true
                requestAbsolute(target)
                return
            }
        }
        if (!singleMode && _shuffle.value) {
            noteCommand()
            val c = liveController() ?: return
            if (_currentIndex.value <= 0 && wrapAll() && _queue.value.size > 1) {
                c.seekTo(_queue.value.size - 1, 0L)
            } else {
                c.seekToPreviousMediaItem()
            }
            c.play()
            return
        }
        requestStep(-1)
    }

    private fun advanceSingle(wrap: Boolean) {
        invalidateVerification()
        liveController() ?: return
        val q = _queue.value
        if (q.isEmpty()) return
        val pick = if (_shuffle.value && q.size > 1) {
            pickShuffleTarget(q.size, _currentIndex.value)
        } else -1
        var nextIndex = SonoraLogic.singleModeNextIndex(
            _currentIndex.value, q.size, _shuffle.value, wrap, pick,
        )
        if (!_shuffle.value && _loopContext.value &&
            _currentIndex.value >= q.size - 1 && q.size > 1
        ) {
            nextIndex = _loopStartIndex.value
        }
        if (nextIndex < 0) {
            com.sonora.audio.data.DiagLog.log(
                "player", "single-mode advance: queue finished at index ${_currentIndex.value}",
            )
            return
        }
        armFadeIn()
        setSingleItemAndPlay(nextIndex, autoplay = true)
    }

    fun seekTo(positionMs: Long) {
        noteCommand()
        fadeInArmed = false
        controller?.let { if (it.volume != 1f) it.setVolume(1f) }
        controller?.seekTo(positionMs)
    }

    fun currentPositionMs(): Long = controller?.currentPosition ?: 0L
    fun durationMs(): Long = controller?.duration?.takeIf { it > 0 } ?: currentTrack?.durationMs ?: 0L
    fun bufferedPositionMs(): Long = controller?.bufferedPosition ?: 0L

    fun setShuffle(on: Boolean) {
        _shuffle.value = on
        if (!singleMode) controller?.shuffleModeEnabled = on
        pushTimelineMode()
    }

    fun cycleRepeat() {
        val nextMode = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatMode.value = nextMode
        pushEffectiveRepeat()
        pushTimelineMode()
    }

    fun setSpeed(speed: Float) {
        _speed.value = speed
        controller?.setPlaybackSpeed(speed)
    }

    // ---------- crossfade (Phase 6) ----------

    private var wasFadingOut = false
    @Volatile private var lastManualSkipAtMs = 0L
    @Volatile private var fadeInArmed = false
    @Volatile private var fadeStateLogged = ""
    @Volatile private var cachedCrossfadeSec = settings.crossfadeSec

    fun refreshCrossfadeSetting() {
        cachedCrossfadeSec = settings.crossfadeSec
    }

    private fun noteManualSkip() {
        lastManualSkipAtMs = android.os.SystemClock.uptimeMillis()
        wasFadingOut = false
        fadeInArmed = false
        controller?.let { if (it.volume != 1f) it.setVolume(1f) }
    }

    /** Natural song-end advance: next song fades in from near-zero. */
    private fun armFadeIn() {
        if (cachedCrossfadeSec > 0 &&
            _repeatMode.value != Player.REPEAT_MODE_ONE
        ) {
            fadeInArmed = true
            controller?.let { if (it.volume > 0.02f) it.setVolume(0.02f) }
        }
    }

    private fun startCrossfadeLoop() {
        if (crossfadeJob?.isActive == true) return
        crossfadeJob = scope.launch {
            while (true) {
                delay(100)
                val c = controller ?: continue
                val sec = cachedCrossfadeSec
                val fadeMs = sec * 1000L
                val active = SonoraLogic.crossfadeActive(
                    sec, _repeatMode.value,
                    _queue.value.size, _currentIndex.value,
                    _loopContext.value, _shuffle.value,
                )
                if (!active) {
                    if (c.volume != 1f) c.setVolume(1f)
                    wasFadingOut = false
                    continue
                }
                if (!c.isPlaying) {
                    if (c.volume != 1f && !fadeInArmed) c.setVolume(1f)
                    continue
                }
                val dur = if (c.duration > 0L) c.duration
                    else currentTrack?.durationMs ?: 0L
                if (dur <= 0L) {
                    if (c.volume != 1f) c.setVolume(1f)
                    fadeInArmed = false
                    wasFadingOut = false
                    continue
                }
                val pos = c.currentPosition
                val manualSkip = pos < fadeMs &&
                    android.os.SystemClock.uptimeMillis() - lastManualSkipAtMs <
                    fadeMs + 1_000L
                val volume = SonoraLogic.crossfadeVolume(
                    remainingMs = dur - pos,
                    positionMs = pos,
                    fadeMs = fadeMs,
                    repeatOne = _repeatMode.value == Player.REPEAT_MODE_ONE,
                    hasNext = true,
                    manualSkip = manualSkip,
                    durationMs = dur,
                    fadeInArmed = fadeInArmed,
                )
                val eff = SonoraLogic.crossfadeEffectiveMs(fadeMs, dur)
                wasFadingOut = volume < 1f && dur - pos in 1..eff
                val state = when {
                    wasFadingOut -> "out"
                    fadeInArmed && pos < eff -> "in"
                    else -> ""
                }
                if (state != fadeStateLogged) {
                    if (state == "out") com.sonora.audio.data.DiagLog.log(
                        "player", "crossfade out start (${sec}s)",
                    )
                    if (state == "in") com.sonora.audio.data.DiagLog.log(
                        "player", "crossfade in start (${sec}s)",
                    )
                    if (state == "" && fadeStateLogged.isNotEmpty()) com.sonora.audio.data.DiagLog.log(
                        "player", "crossfade done, volume restored",
                    )
                    fadeStateLogged = state
                }
                if (fadeInArmed && pos >= eff) fadeInArmed = false
                if (kotlin.math.abs(c.volume - volume) > 0.005f) {
                    c.setVolume(volume)
                }
            }
        }
    }

    // ---------- sleep timer ----------

    fun setSleepTimerMinutes(minutes: Int) {
        sleepJob?.cancel()
        _sleepAtTrackEnd.value = false
        if (minutes <= 0) {
            _sleepDeadline.value = 0L
            return
        }
        val deadline = SonoraLogic.sleepDeadline(System.currentTimeMillis(), minutes)
        _sleepDeadline.value = deadline
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            controller?.pause()
            _sleepDeadline.value = 0L
            _messages.tryEmit("Sleep timer — playback paused")
        }
    }

    fun setSleepAtTrackEnd() {
        sleepJob?.cancel()
        _sleepDeadline.value = 0L
        _sleepAtTrackEnd.value = true
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        _sleepDeadline.value = 0L
        _sleepAtTrackEnd.value = false
    }

    // ---------- player events ----------

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            if (isPlaying) {
                pausedRestorePending = false
                consecutiveErrors = 0
            }
        }

        @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            var found = LiveFormat()
            for (group in tracks.groups) {
                if (group.type != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    if (!group.isTrackSelected(i)) continue
                    val f = group.getTrackFormat(i)
                    found = LiveFormat(
                        sampleRateHz = f.sampleRate.takeIf { it > 0 } ?: 0,
                        channelCount = f.channelCount.takeIf { it > 0 } ?: 0,
                        bitrateKbps = (f.averageBitrate.takeIf { it > 0 }
                            ?: f.peakBitrate.takeIf { it > 0 } ?: 0) / 1000,
                    )
                }
            }
            _liveFormat.value = found
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val c = controller ?: return
            transitionCounter++
            stallJob?.cancel()
            errorRefreshAttempted.clear()
            errorRefreshCounts.clear()
            val previousIndex = _currentIndex.value
            if (!singleMode) {
                _currentIndex.value = c.currentMediaItemIndex.coerceIn(
                    -1, (_queue.value.size - 1).coerceAtLeast(-1),
                )
            }
            val wasHistoryNav = if (!singleMode) {
                val flag = navigatingHistory
                navigatingHistory = false
                flag
            } else false
            if (!wasHistoryNav &&
                _currentIndex.value != previousIndex &&
                previousIndex in _queue.value.indices
            ) {
                playHistory += previousIndex
                if (playHistory.size > 200) playHistory.removeAt(0)
                shufflePlayed += previousIndex
            }
            if (_manualBlockEnd.value in 0.._currentIndex.value) {
                _manualBlockEnd.value = -1
            }
            pushTimelineMode()
            val track = currentTrack ?: return
            onTrackStarted?.invoke(track)
            prewarmNext(_currentIndex.value)
            if (_sleepAtTrackEnd.value && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                _sleepAtTrackEnd.value = false
                c.pause()
                _messages.tryEmit("Sleep timer — paused at track end")
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            val stateName = when (state) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "STATE_$state"
            }
            val c = controller
            val pos = runCatching { c?.currentPosition ?: -1L }.getOrDefault(-1L)
            com.sonora.audio.data.DiagLog.log(
                "player",
                "state=$stateName pos=${pos}ms idx=${_currentIndex.value} track=${currentTrack?.id}",
            )
            if (state == Player.STATE_READY && c?.playWhenReady == true) {
                consecutiveErrors = 0
                pausedRestorePending = false
            }
            if (state == Player.STATE_BUFFERING && c?.playWhenReady == true) {
                val stallTrackId = currentTrack?.id
                val stallStartPos = pos
                val stallStartMs = android.os.SystemClock.uptimeMillis()
                stallJob?.cancel()
                stallJob = scope.launch {
                    delay(12_500L)
                    val live = liveController() ?: return@launch
                    val nowPos = runCatching { live.currentPosition }.getOrDefault(-1L)
                    val bufferingMs = android.os.SystemClock.uptimeMillis() - stallStartMs
                    if (live.playbackState == Player.STATE_BUFFERING && live.playWhenReady &&
                        currentTrack?.id == stallTrackId &&
                        SonoraLogic.isBufferingStall(bufferingMs, nowPos - stallStartPos)
                    ) {
                        com.sonora.audio.data.DiagLog.log(
                            "player",
                            "buffering stall on $stallTrackId (${bufferingMs}ms) — healing",
                        )
                        val track = currentTrack
                        val refresher = trackForceRefresher ?: trackRefresher
                        val fresh = if (track != null &&
                            track.sourceType == SourceTypes.SAAVN && refresher != null
                        ) {
                            runCatching { refresher(track) }.getOrNull()
                        } else null
                        if (track != null && fresh != null && fresh.mediaUri != track.mediaUri &&
                            currentTrack?.id == track.id
                        ) {
                            val idx = _currentIndex.value
                            val updated = _queue.value.toMutableList()
                            if (idx in updated.indices) {
                                updated[idx] = fresh
                                _queue.value = updated
                            }
                            if (singleMode) {
                                live.setMediaItem(mediaItem(fresh))
                            } else if (idx in 0 until live.mediaItemCount) {
                                live.replaceMediaItem(idx, mediaItem(fresh))
                            }
                            live.prepare()
                            live.play()
                            _messages.tryEmit("Link refreshed — retrying")
                        } else {
                            _messages.tryEmit("Song loading stuck — skipped")
                            skipAfterError()
                        }
                    }
                }
            } else {
                stallJob?.cancel()
            }
            if (state == Player.STATE_ENDED) {
                val atTrueEnd = _repeatMode.value != Player.REPEAT_MODE_ONE &&
                    _currentIndex.value >= _queue.value.size - 1
                if (atTrueEnd && !_loopContext.value && settings.autoplaySimilar &&
                    queueEndedFiredFor != _currentIndex.value
                ) {
                    queueEndedFiredFor = _currentIndex.value
                    onQueueEnded?.invoke()
                }
                if (_sleepAtTrackEnd.value) {
                    _sleepAtTrackEnd.value = false
                    _messages.tryEmit("Sleep timer — track finished")
                } else if (singleMode && _repeatMode.value != Player.REPEAT_MODE_ONE) {
                    advanceSingle(wrap = wrapAll())
                } else if (!singleMode) {
                    val recovery = if (_loopContext.value &&
                        _repeatMode.value != Player.REPEAT_MODE_ONE &&
                        _currentIndex.value >= _queue.value.size - 1 &&
                        _queue.value.size > 1
                    ) {
                        _loopStartIndex.value
                    } else {
                        SonoraLogic.endedRecoveryIndex(
                            _currentIndex.value, _queue.value.size, _repeatMode.value,
                        )
                    }
                    if (recovery >= 0) {
                        com.sonora.audio.data.DiagLog.log(
                            "player",
                            "ended with next available: recovering to queue index $recovery",
                        )
                        val live = controller
                        if (live != null) {
                            if (recovery < live.mediaItemCount) {
                                live.seekTo(recovery, 0L)
                                live.play()
                            } else {
                                playQueue(
                                    _queue.value, recovery,
                                    _loopContext.value, _loopStartIndex.value,
                                    _contextLabel.value,
                                )
                            }
                        }
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            com.sonora.audio.data.DiagLog.log(
                "player",
                "Player error on ${currentTrack?.id}: ${error.errorCodeName} — ${error.message}",
            )
            val track = currentTrack
            if (track != null && _pendingTrackId.value == track.id) {
                _pendingTrackId.value = null
            }
            if (track != null && tapMarkId == track.id) tapMarkId = null
            if (pausedRestorePending) {
                pausedRestorePending = false
                com.sonora.audio.data.DiagLog.log(
                    "player", "suppressed auto-skip/play on paused queue restore error",
                )
                return
            }
            consecutiveErrors++
            val refresher = trackForceRefresher ?: trackRefresher
            val attempts = if (track != null) errorRefreshCounts[track.id] ?: 0 else 0
            if (track != null && track.sourceType == SourceTypes.SAAVN &&
                refresher != null && attempts < 2
            ) {
                errorRefreshCounts[track.id] = attempts + 1
                errorRefreshAttempted.add(track.id)
                val idx = _currentIndex.value
                val gen = playGeneration
                errorRetryJob?.cancel()
                errorRetryJob = scope.launch {
                    val fresh = runCatching { refresher(track) }.getOrNull()
                    if (gen != playGeneration || currentTrack?.id != track.id) {
                        com.sonora.audio.data.DiagLog.log(
                            "player",
                            "error retry for ${track.id} superseded by a newer command — standing down",
                        )
                        return@launch
                    }
                    val c = liveController()
                    if (c != null && fresh != null && fresh.mediaUri != track.mediaUri &&
                        _queue.value.getOrNull(idx)?.id == track.id
                    ) {
                        val updated = _queue.value.toMutableList()
                        updated[idx] = fresh
                        _queue.value = updated
                        com.sonora.audio.data.DiagLog.log(
                            "player", "error-time URL refresh for ${track.id} — retrying in place",
                        )
                        _messages.tryEmit("Link refreshed — retrying")
                        if (singleMode) {
                            c.setMediaItem(mediaItem(fresh))
                        } else if (idx in 0 until c.mediaItemCount) {
                            c.replaceMediaItem(idx, mediaItem(fresh))
                        } else {
                            c.setMediaItem(mediaItem(fresh))
                        }
                        c.prepare()
                        c.play()
                    } else {
                        skipAfterError()
                    }
                }
                return
            }
            _messages.tryEmit("Couldn't play that track — skipped")
            skipAfterError()
        }

        private fun skipAfterError() {
            val c = controller ?: return
            val q = _queue.value
            val errorCap = minOf(q.size, 5).coerceAtLeast(1)
            if (q.size <= 1 || consecutiveErrors >= errorCap) {
                consecutiveErrors = 0
                c.stop()
                if (q.size > 1) _messages.tryEmit("Playback stopped — multiple tracks unavailable")
                return
            }
            when {
                singleMode -> advanceSingle(wrap = wrapAll())
                c.hasNextMediaItem() -> {
                    c.seekToNextMediaItem()
                    c.prepare()
                    c.play()
                }
                wrapAll() -> {
                    val target = if (_loopContext.value) _loopStartIndex.value.coerceIn(q.indices) else 0
                    c.seekTo(target, 0L)
                    c.prepare()
                    c.play()
                }
                else -> {
                    consecutiveErrors = 0
                    c.stop()
                }
            }
        }

        override fun onShuffleModeEnabledChanged(enabled: Boolean) {
            _shuffle.value = enabled
            pushTimelineMode()
        }

        override fun onRepeatModeChanged(mode: Int) {
            if (mode == SonoraLogic.effectivePlayerRepeatMode(
                    _repeatMode.value, _loopContext.value, singleMode,
                )
            ) return
            _repeatMode.value = mode
            pushTimelineMode()
        }
    }

    /** Called once the controller connects, to run a queued play request. */
    fun flushPending() {
        pendingPlayReq?.let { pending ->
            pendingPlayReq = null
            playQueue(
                pending.tracks, pending.index,
                pending.loopContext, pending.loopStartIndex, pending.contextLabel,
            )
        }
    }
}
