package com.sonora.audio.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.sonora.audio.MainActivity
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground playback service: a MediaSessionService hosting a single
 * ExoPlayer instance — the queue lives in that one player so
 * transitions are gapless and the player is never recreated between
 * tracks.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var settings: SettingsStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var playerRef: ExoPlayer? = null
    private var heartbeatJob: kotlinx.coroutines.Job? = null
    private var diagBypassDsp: Boolean = false

    override fun onCreate() {
        super.onCreate()
        DiagLog.log("player", "PlaybackService onCreate")
        settings = SettingsStore(this)
        if (settings.cacheWipePending && settings.clearCacheOnClose) {
            DiagLog.log("cache", "clear-on-close: completing interrupted wipe from previous close")
            val streamDir = File(cacheDir, "stream_cache")
            if (streamDir.exists()) {
                streamDir.renameTo(File(cacheDir, "stream_cache_old_${System.currentTimeMillis()}"))
            }
            clearCachesOnClose()
        } else {
            cleanupScope.launch {
                try {
                    cacheDir.listFiles()?.forEach { child ->
                        if (child.name.startsWith("stream_cache_old_")) {
                            try { child.deleteRecursively() } catch (_: Throwable) {}
                        }
                    }
                } catch (_: Throwable) {}
            }
        }
        DspRuntime.loadFrom(settings)

        diagBypassDsp = settings.dspDiagBypass
        DiagLog.log("svc", "sink=${if (diagBypassDsp) "default-bypass" else "custom-dsp"}")
        val dspProcessor = SonoraAudioProcessor()
        val bypassDsp = diagBypassDsp
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val builder = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(settings.floatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                if (!bypassDsp) builder.setAudioProcessors(arrayOf(dspProcessor))
                return builder.build()
            }
        }
        renderersFactory.setEnableAudioFloatOutput(settings.floatOutput)
        renderersFactory.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                SonoraLogic.BUFFER_MIN_MS,
                SonoraLogic.BUFFER_MAX_MS,
                SonoraLogic.BUFFER_FOR_PLAYBACK_MS,
                SonoraLogic.BUFFER_AFTER_REBUFFER_MS,
            )
            .build()
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streamDataSourceFactory()))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.skipSilenceEnabled = settings.skipSilence
        playerRef = player
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                DiagLog.log("svc", "onPlaybackStateChanged state=${stateName(state)}")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                DiagLog.log("svc", "onPlayWhenReadyChanged playWhenReady=$playWhenReady reason=$reason")
                if (playWhenReady) startHeartbeat()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val causeChain = generateSequence<Throwable>(error) { it.cause }
                    .take(4)
                    .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
                DiagLog.log("svc", "onPlayerError code=${error.errorCodeName} cause=$causeChain")
                DiagLog.log("player", "Playback error: ${error.errorCodeName} — ${error.message}")
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                DiagLog.log("svc", "onAudioSessionIdChanged id=$audioSessionId")
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                DiagLog.log(
                    "svc",
                    "onPositionDiscontinuity reason=$reason " +
                        "old=${oldPosition.positionMs}ms new=${newPosition.positionMs}ms " +
                        "oldIdx=${oldPosition.mediaItemIndex} newIdx=${newPosition.mediaItemIndex}",
                )
            }
        })
        scope.launch {
            DspRuntime.revision.collect {
                player.skipSilenceEnabled = settings.skipSilence
            }
        }

        val sessionActivity = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
            override fun seekToPrevious() {
                seekToPreviousMediaItem()
            }

            override fun play() {
                when (SonoraLogic.playRecoveryAction(playbackState, mediaItemCount)) {
                    SonoraLogic.PlayRecovery.PREPARE -> prepare()
                    SonoraLogic.PlayRecovery.RESTART_CURRENT ->
                        seekTo(currentMediaItemIndex, C.TIME_UNSET)
                    SonoraLogic.PlayRecovery.NONE -> Unit
                }
                super.play()
            }

            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()

            override fun hasNextMediaItem(): Boolean =
                if (NotificationNavBridge.lastSingleItem) NotificationNavBridge.lastCanNext
                else super.hasNextMediaItem()

            override fun hasPreviousMediaItem(): Boolean =
                if (NotificationNavBridge.lastSingleItem) NotificationNavBridge.lastCanPrevious
                else super.hasPreviousMediaItem()

            override fun seekToNext() {
                seekToNextMediaItem()
            }

            override fun seekToNextMediaItem() {
                if (NotificationNavBridge.lastSingleItem) {
                    val handler = NotificationNavBridge.onNext
                    if (handler != null) {
                        handler.invoke()
                        return
                    }
                }
                super.seekToNextMediaItem()
            }

            override fun seekToPreviousMediaItem() {
                if (NotificationNavBridge.lastSingleItem) {
                    val handler = NotificationNavBridge.onPrevious
                    if (handler != null) {
                        handler.invoke()
                        return
                    }
                }
                super.seekToPreviousMediaItem()
            }
        }
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivity)
            .setCallback(SessionCallback())
            .build()
        NotificationNavBridge.singleItemSink = {
            mediaSession?.setCustomLayout(emptyList())
        }
        NotificationNavBridge.singleItemSink?.invoke(NotificationNavBridge.lastSingleItem)
    }

    private fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($state)"
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        val player = playerRef ?: return
        heartbeatJob = scope.launch {
            repeat(10) {
                kotlinx.coroutines.delay(2_000)
                try {
                    DiagLog.log(
                        "svc",
                        "heartbeat state=${stateName(player.playbackState)} " +
                            "playWhenReady=${player.playWhenReady} isPlaying=${player.isPlaying} " +
                            "pos=${player.currentPosition}ms buffered=${player.bufferedPosition}ms " +
                            "audioSessionId=${player.audioSessionId}",
                    )
                } catch (t: Throwable) {
                    DiagLog.log("svc", "heartbeat failed: ${t.javaClass.simpleName}: ${t.message}")
                    return@launch
                }
            }
        }
    }

    private inner class SessionCallback : MediaSession.Callback {
        private fun externalPlayerCommands(): Player.Commands =
            Player.Commands.Builder()
                .add(Player.COMMAND_PLAY_PAUSE)
                .add(Player.COMMAND_STOP)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
                .add(Player.COMMAND_SET_REPEAT_MODE)
                .add(Player.COMMAND_SET_SHUFFLE_MODE)
                .add(Player.COMMAND_SET_SPEED_AND_PITCH)
                .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_GET_TIMELINE)
                .add(Player.COMMAND_GET_METADATA)
                .add(Player.COMMAND_GET_AUDIO_ATTRIBUTES)
                .build()

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val ownApp = controller.packageName == packageName
            return try {
                val playerCommands = if (ownApp) {
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                } else {
                    externalPlayerCommands()
                }
                val sessionCommands = if (ownApp) {
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(SessionCommand(NotificationNavBridge.CMD_PREVIOUS, Bundle.EMPTY))
                        .add(SessionCommand(NotificationNavBridge.CMD_NEXT, Bundle.EMPTY))
                        .build()
                } else {
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                }
                val accepted = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailablePlayerCommands(playerCommands)
                    .setAvailableSessionCommands(sessionCommands)
                    .build()
                DiagLog.log(
                    "player",
                    "onConnect accepted: controller=${controller.packageName} ownApp=$ownApp " +
                        "playerCommands=${accepted.availablePlayerCommands.size()} " +
                        "setMediaItem=${accepted.availablePlayerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM)} " +
                        "changeItems=${accepted.availablePlayerCommands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS)} " +
                        "prepare=${accepted.availablePlayerCommands.contains(Player.COMMAND_PREPARE)} " +
                        "playPause=${accepted.availablePlayerCommands.contains(Player.COMMAND_PLAY_PAUSE)}",
                )
                accepted
            } catch (t: Throwable) {
                DiagLog.log(
                    "player",
                    "onConnect augmentation failed, restricted fallback used: " +
                        "${t.javaClass.simpleName}: ${t.message}",
                )
                MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                    if (ownApp) MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS else externalPlayerCommands(),
                )
            }
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            val keyEvent = if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT)
            } ?: return false
            if (keyEvent.repeatCount > 0) return false
            DiagLog.log("player", "media button: keyCode=${keyEvent.keyCode} action=${keyEvent.action}")
            val nav = SonoraLogic.mediaButtonNav(keyEvent.keyCode, keyEvent.action)
                ?: return false
            val handler = when (nav) {
                SonoraLogic.MediaButtonNav.NEXT -> NotificationNavBridge.onNext
                SonoraLogic.MediaButtonNav.PREVIOUS -> NotificationNavBridge.onPrevious
            } ?: return false
            handler.invoke()
            return true
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val handler = when (customCommand.customAction) {
                NotificationNavBridge.CMD_NEXT -> NotificationNavBridge.onNext
                NotificationNavBridge.CMD_PREVIOUS -> NotificationNavBridge.onPrevious
                else -> null
            }
            if (handler == null) {
                DiagLog.log(
                    "player",
                    "custom command not handled: action=${customCommand.customAction} " +
                        "handler=${if (customCommand.customAction == NotificationNavBridge.CMD_NEXT ||
                            customCommand.customAction == NotificationNavBridge.CMD_PREVIOUS)
                            "missing" else "unknown"}",
                )
                return Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_NOT_SUPPORTED),
                )
            }
            return try {
                handler.invoke()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            } catch (t: Throwable) {
                DiagLog.log(
                    "player",
                    "nav command ${customCommand.customAction} failed: " +
                        "${t.javaClass.simpleName}: ${t.message}",
                )
                Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_UNKNOWN),
                )
            }
        }
    }

    /** Routes local URIs directly without touching SimpleCache; remote HTTP(S) uses lazy SimpleCache + redirects. */
    private fun streamDataSourceFactory(): DataSource.Factory {
        val appCtx = applicationContext
        val limitMb = settings.streamCacheLimitMb
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent("SonoraPro/1.2 (Android)")
        val upstreamFactory = DefaultDataSource.Factory(appCtx, httpFactory)
        val localOnlyFactory = DefaultDataSource.Factory(appCtx)
        return DataSource.Factory {
            val localSource = localOnlyFactory.createDataSource()
            object : DataSource {
                private var active: DataSource? = null
                private val listeners = ArrayList<TransferListener>(2)

                override fun addTransferListener(transferListener: TransferListener) {
                    listeners += transferListener
                    localSource.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    val scheme = dataSpec.uri.scheme?.lowercase()
                    val chosen = if (scheme == "http" || scheme == "https") {
                        val cache = sharedStreamCache(appCtx, limitMb)
                        CacheDataSource.Factory()
                            .setCache(cache)
                            .setUpstreamDataSourceFactory(upstreamFactory)
                            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                            .createDataSource()
                            .also { ds -> listeners.forEach { ds.addTransferListener(it) } }
                    } else {
                        localSource
                    }
                    active = chosen
                    return chosen.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

                override fun getUri(): Uri? = active?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    active?.responseHeaders ?: emptyMap()

                override fun close() {
                    try {
                        active?.close()
                    } finally {
                        active = null
                    }
                }
            }
        }
    }

    private var sessionServed = false

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        if (!sessionServed) {
            sessionServed = true
            DiagLog.log(
                "player",
                "PlaybackService onGetSession (package=${controllerInfo.packageName}) " +
                    "session=${if (mediaSession != null) "ready" else "NULL"}",
            )
        }
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DiagLog.log("player", "PlaybackService onStartCommand action=${intent?.action}")
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        swipedAway = true
        val player = mediaSession?.player
        val wasPlaying = player?.playWhenReady == true
        DiagLog.log(
            "player",
            "onTaskRemoved — FULL STOP (was ${if (wasPlaying) "playing" else "paused/idle"})",
        )
        player?.let {
            it.playWhenReady = false
            it.stop()
            it.clearMediaItems()
        }
        androidx.core.app.ServiceCompat.stopForeground(
            this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE,
        )
        var cleanup: kotlinx.coroutines.Job? = null
        if (SonoraLogic.taskRemovedAction(settings.clearCacheOnClose) ==
            SonoraLogic.TaskRemovedAction.WIPE_THEN_STOP
        ) {
            settings.cacheWipePending = true
            cleanup = clearCachesOnClose()
        }
        if (cleanup != null) {
            cleanup.invokeOnCompletion {
                mainHandler.post {
                    if (swipedAway && playerRef?.playWhenReady != true) {
                        stopSelf()
                    }
                }
            }
        } else {
            stopSelf()
        }
    }

    private fun clearCachesOnClose(): kotlinx.coroutines.Job =
        cleanupScope.launch {
            try {
                val cacheDir = applicationContext.cacheDir
                val streamDir = File(cacheDir, "stream_cache")
                fun bytesOf(dir: File): Long =
                    if (dir.exists()) dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    else 0L
                val streamBefore = bytesOf(streamDir)
                val totalBefore = bytesOf(cacheDir)
                clearSharedStreamCacheBlocking()
                cacheDir.listFiles()?.forEach { child ->
                    if (child.name != "stream_cache") {
                        try { child.deleteRecursively() } catch (_: Throwable) { }
                    }
                }
                com.sonora.audio.ui.ArtworkCache.clear()
                DiagLog.log(
                    "cache",
                    "clear-on-close: stream cache $streamBefore -> ${bytesOf(streamDir)} bytes; " +
                        "cacheDir $totalBefore -> ${bytesOf(cacheDir)} bytes",
                )
                settings.cacheWipePending = false
            } catch (t: Throwable) {
                DiagLog.log("cache", "clear-on-close failed: ${t.message}")
            }
        }

    override fun onDestroy() {
        NotificationNavBridge.singleItemSink = null
        heartbeatJob?.cancel()
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        @Volatile var swipedAway: Boolean = false

        @Volatile private var streamCache: SimpleCache? = null

        private fun clearSharedStreamCacheBlocking() {
            val cache = streamCache ?: return
            cache.keys.toList().forEach { key ->
                try { cache.removeResource(key) } catch (_: Throwable) { }
            }
        }

        /** Empties the shared stream cache off the Main thread through the Cache API. */
        fun clearSharedStreamCache() {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                CoroutineScope(Dispatchers.IO).launch { clearSharedStreamCacheBlocking() }
            } else {
                clearSharedStreamCacheBlocking()
            }
        }

        /** One SimpleCache per directory per process (SimpleCache locks its directory). */
        fun sharedStreamCache(context: Context, limitMb: Int): SimpleCache =
            streamCache ?: synchronized(this) {
                streamCache ?: SimpleCache(
                    File(context.applicationContext.cacheDir, "stream_cache"),
                    LeastRecentlyUsedCacheEvictor(limitMb.coerceIn(50, 2048) * 1024L * 1024L),
                    StandaloneDatabaseProvider(context.applicationContext),
                ).also { streamCache = it }
            }
    }
}

object NotificationNavBridge {
    const val CMD_NEXT = "com.sonora.pro.NEXT"
    const val CMD_PREVIOUS = "com.sonora.pro.PREVIOUS"

    @Volatile var onNext: (() -> Unit)? = null
    @Volatile var onPrevious: (() -> Unit)? = null
    @Volatile var singleItemSink: ((Boolean) -> Unit)? = null

    @Volatile var lastSingleItem: Boolean = false
    @Volatile var lastCanNext: Boolean = true
    @Volatile var lastCanPrevious: Boolean = true

    fun setSingleItemTimeline(single: Boolean, canNext: Boolean = true, canPrevious: Boolean = true) {
        lastSingleItem = single
        lastCanNext = canNext
        lastCanPrevious = canPrevious
        singleItemSink?.invoke(single)
    }
}
