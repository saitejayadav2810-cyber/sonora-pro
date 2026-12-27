package com.sonora.audio.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.os.Bundle
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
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
 *
 * Phase 6 wiring: the renderers factory builds a DefaultAudioSink with
 * [SonoraAudioProcessor] in its chain (float output per settings), and
 * remote streams run through a SimpleCache whose evictor cap is the
 * user's Stream Cache Size Limit setting.
 *
 * Audiofx safety (spec bug rule 2): LoudnessEnhancer is constructed
 * ONLY in onAudioSessionIdChanged with a non-zero session id, and
 * released on session change/destroy. (BassBoost / Virtualizer were
 * removed in v1.1.18 with the Bass & Stage card — see attachEffects.)
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var settings: SettingsStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /**
     * v1.1.12 (BUG 1): the clear-on-close wipe runs on THIS scope —
     * never on [scope]. onDestroy cancels [scope]; a wipe launched
     * there can be cancelled before its IO block ever runs (the
     * v1.1.10 failure — see onTaskRemoved). This scope is cancelled
     * by nothing; it dies with the process, which is exactly the
     * lifetime a close-time wipe needs.
     */
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var loudness: LoudnessEnhancer? = null

    // v1.1.6 forensic bisect: raw player reference for the [svc]
    // heartbeat, the heartbeat job itself, and the DSP-bypass branch
    // chosen at onCreate (SettingsStore.dspDiagBypass).
    private var playerRef: ExoPlayer? = null
    private var heartbeatJob: kotlinx.coroutines.Job? = null
    private var diagBypassDsp: Boolean = false

    override fun onCreate() {
        super.onCreate()
        // v1.1.5 instrumentation: if this line is missing from the
        // Diagnostics log after a play tap, the service never started
        // — the failure is in service startup, not the player.
        DiagLog.log("player", "PlaybackService onCreate")
        settings = SettingsStore(this)
        // v1.1.12 (BUG 1): self-heal an interrupted clear-on-close
        // wipe — the previous close set the pending flag but the
        // process died before the wipe recorded completion. The
        // wipe is idempotent (it empties whatever the stream cache
        // currently holds; nothing has streamed yet this process).
        if (settings.cacheWipePending && settings.clearCacheOnClose) {
            DiagLog.log("cache", "clear-on-close: completing interrupted wipe from previous close")
            val streamDir = File(cacheDir, "stream_cache")
            if (streamDir.exists()) {
                streamDir.renameTo(File(cacheDir, "stream_cache_old_${System.currentTimeMillis()}"))
            }
            clearCachesOnClose()
        }
        DspRuntime.loadFrom(settings)

        // v1.1.6 forensic bisect: clean build-time branch. With the
        // Diagnostics bypass toggle ON, the player is built with the
        // DEFAULT Media3 audio sink — SonoraAudioProcessor is never
        // installed and attachEffects() is skipped — so a phone test
        // exonerates or indicts the custom DSP chain in one run.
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

        // v1.1.17 (Workstream A): fast-start LoadControl. Until now
        // the player ran on DefaultLoadControl's stock values —
        // bufferForPlaybackMs 2_500 and after-rebuffer 5_000, sized
        // for video — so every streamed tap sat silent until 2.5 s
        // of audio had buffered, on top of any URL work. The values
        // below split the two jobs the defaults conflate:
        //  - START speed is governed by bufferForPlaybackMs alone:
        //    500 ms of audio (~20 KB at 320 kbps, the first HTTP
        //    chunk or two) is enough to begin; the stream keeps
        //    filling ahead while it plays.
        //  - MID-PLAYBACK protection stays generous: a 15 s floor
        //    and the stock 50 s ceiling of buffered audio, so a
        //    network dip mid-song still rides through.
        //  - After an actual rebuffer, 2_000 ms resumes audibly
        //    sooner than the stock 5_000 without thrashing.
        // Local files and cache hits are unaffected in practice —
        // their "buffering" completes near-instantly either way.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs */ com.sonora.audio.data.SonoraLogic.BUFFER_MIN_MS,
                /* maxBufferMs */ com.sonora.audio.data.SonoraLogic.BUFFER_MAX_MS,
                /* bufferForPlaybackMs */ com.sonora.audio.data.SonoraLogic.BUFFER_FOR_PLAYBACK_MS,
                /* bufferForPlaybackAfterRebufferMs */
                com.sonora.audio.data.SonoraLogic.BUFFER_AFTER_REBUFFER_MS,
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
                true, // handle audio focus (duck/pause on calls)
            )
            .setHandleAudioBecomingNoisy(true) // pause on headphone disconnect
            // v1.1.25: keep the CPU awake for network streams so
            // screen-off playback does not stall when the device
            // sleeps (WAKE_LOCK permission already declared).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.skipSilenceEnabled = settings.skipSilence
        playerRef = player
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEffects(audioSessionId)
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                DiagLog.log("player", "Playback error: ${error.errorCodeName} — ${error.message}")
            }
        })
        // v1.1.6 forensic bisect: [svc] listener attached DIRECTLY to
        // the raw ExoPlayer in this service. The v1.1.5 phone trail
        // showed the controller-side listener never saw one state
        // change after play(); this trail separates "service player
        // stuck" from "controller link not forwarding state".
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
        // Re-apply settings-driven player/effect state when the UI changes it.
        scope.launch {
            DspRuntime.revision.collect {
                player.skipSilenceEnabled = settings.skipSilence
                applyEffectStrengths()
            }
        }

        val sessionActivity = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // v1.1.18 (Workstream E — user order): Previous must ALWAYS
        // go to the previous song, on EVERY surface. The app's own
        // buttons route through PlayerController.previous(), but
        // notification / headset / Bluetooth surfaces reach the
        // player through this session and would otherwise get
        // ExoPlayer's stock seekToPrevious() — the Media3/Spotify
        // 3-second rule (mid-song Previous restarts the song). The
        // session therefore sits on a ForwardingPlayer whose
        // seekToPrevious() delegates to seekToPreviousMediaItem():
        // no surface can restart the current song on a Previous
        // press. Queue edge (ExoPlayer's own semantics, matching
        // the app's repeat model): at the first item, Previous
        // wraps to the last under REPEAT_MODE_ALL and restarts the
        // first item otherwise. The raw player stays unwrapped for
        // everything internal (listeners, effects, DSP revisions).
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(player) {
            override fun seekToPrevious() {
                seekToPreviousMediaItem()
            }

            // v1.1.25: a play press must never land dead. After
            // an external stop the player is IDLE (play alone
            // does nothing — prepare first); after the queue
            // ends it is ENDED (seek back to the current item's
            // start first). Covers the app button, earbuds,
            // notification and lockscreen alike.
            override fun play() {
                when (SonoraLogic.playRecoveryAction(playbackState, mediaItemCount)) {
                    SonoraLogic.PlayRecovery.PREPARE -> prepare()
                    SonoraLogic.PlayRecovery.RESTART_CURRENT ->
                        seekTo(currentMediaItemIndex, C.TIME_UNSET)
                    SonoraLogic.PlayRecovery.NONE -> Unit
                }
                super.play()
            }

            // v1.1.24 (earbud fix): earbud / Bluetooth next and
            // previous reach this session player directly, never
            // the notification's custom buttons. In single-item
            // mode the timeline holds one item, so the raw player
            // advertises no seek-to-next/previous and the taps
            // were dropped. Advertise the nav commands always and
            // route them through the app queue logic (bridge) in
            // single-item mode; gapless mode keeps the player's
            // own seeks.
            override fun getAvailableCommands(): Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()

            override fun hasNextMediaItem(): Boolean =
                if (NotificationNavBridge.lastSingleItem) true else super.hasNextMediaItem()

            override fun hasPreviousMediaItem(): Boolean =
                if (NotificationNavBridge.lastSingleItem) true else super.hasPreviousMediaItem()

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
        // v1.1.29: no pinned custom buttons. The session player
        // advertises the nav commands in both timeline shapes
        // and routes single-item seeks through the bridge, so
        // the standard Previous/Next buttons cover every mode.
        // The pinned session-command buttons duplicated them
        // on the right side of the media card.
        NotificationNavBridge.singleItemSink = {
            mediaSession?.setCustomLayout(emptyList())
        }
        NotificationNavBridge.singleItemSink?.invoke(NotificationNavBridge.lastSingleItem)
    }

    // v1.1.6 forensic bisect: heartbeat for 20 s after each play()
    // reaches the service player — one [svc] line every 2 s with the
    // raw player's own view of itself. If these lines show READY /
    // advancing positions while the controller trail stays silent,
    // the session forwarding is broken; if they show BUFFERING/IDLE
    // frozen, the player/sink layer is stuck.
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

    /**
     * Session callback: advertises the two nav session commands to
     * every controller (including the notification provider) and
     * routes them to the PlayerController bridge.
     */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // v1.1.7 ROOT-CAUSE FIX — the v1.1.3→v1.1.6 "nothing
            // plays" defect. In Media3 1.11.1 the deprecated
            // synchronous Callback.onConnect DEFAULT (what
            // super.onConnect returns) is a stub: it builds a result
            // whose availablePlayerCommands is Player.Commands.EMPTY
            // and whose sessionExtras carry CALLBACK_NOT_IMPLEMENTED,
            // which tells MediaSessionImpl to discard it and use
            // onConnectAsync's real defaults instead. The v1.1.3
            // augmentation copied that EMPTY player-command set into
            // a fresh AcceptedResultBuilder — dropping the marker —
            // so the session accepted our controller with ZERO
            // player commands, and every MediaController
            // setMediaItem/prepare/play silently no-opped
            // client-side (the commands are gated on
            // availableCommands): no callbacks, no errors, exactly
            // the phone symptom. NEVER pass super.onConnect's
            // command sets through again. Build the accepted result
            // from the real defaults: the FULL
            // ConnectionResult.DEFAULT_PLAYER_COMMANDS untouched,
            // with the two nav commands ADDED to
            // DEFAULT_SESSION_COMMANDS — session commands only.
            return try {
                // v1.1.25: only Sonora's own controller may set or
                // change media items. An external controller
                // (Android Auto, Assistant, another app) replacing
                // the timeline would desync PlayerController's
                // queue — the same bypass class as the earbud
                // gap. External controllers get transport commands
                // only: play, pause, stop, seeks, repeat, shuffle,
                // speed, and state reads.
                val ownApp = controller.packageName == packageName
                val playerCommands = if (ownApp) {
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                } else {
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
                    "onConnect augmentation failed, plain default accept used: " +
                        "${t.javaClass.simpleName}: ${t.message}",
                )
                MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
                )
            }
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            // v1.1.24 (earbud fix): route earbud / Bluetooth
            // next and previous through the same app logic as
            // the on-screen buttons (queue steps, wrap rules,
            // single-item advance). Media3's default handling
            // calls the session player only, which cannot move
            // in single-item mode. Play/pause and every other
            // key keep the default handling (return false).
            val keyEvent = if (android.os.Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<android.view.KeyEvent>(Intent.EXTRA_KEY_EVENT)
            } ?: return false
            DiagLog.log(
                "player",
                "media button: keyCode=${keyEvent.keyCode} action=${keyEvent.action}",
            )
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
            // v1.1.9 (AUDIT P1-7): honest results. An unknown action
            // or a missing bridge handler is NOT a success — the
            // caller (and the log) must see that nothing happened.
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
                    SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED),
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
                    SessionResult(SessionResult.RESULT_ERROR_UNKNOWN),
                )
            }
        }
    }

    /** Remote streams cached on disk, capped by the user's stream-cache limit. */
    private fun streamDataSourceFactory(): CacheDataSource.Factory {
        val cache = sharedStreamCache(this, settings.streamCacheLimitMb)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    // ---------- audiofx (session-id safe) ----------

    private fun attachEffects(audioSessionId: Int) {
        releaseEffects()
        // v1.1.6 forensic bisect: bypass mode skips the audiofx
        // attach entirely (LoudnessEnhancer).
        if (diagBypassDsp) return
        if (audioSessionId == 0) return // spec bug rule 2: never construct with session 0
        // v1.1.18: BassBoost / Virtualizer are GONE — they were the
        // Bass & Stage card's effects, the card was removed at the
        // user's order, and an effect with no control must not
        // survive invisibly. Their DspRuntime values are pinned at
        // 0 by the v1.1.18 migration; nothing constructs them here.
        try {
            loudness = LoudnessEnhancer(audioSessionId)
        } catch (_: Throwable) { loudness = null }
        applyEffectStrengths()
        DiagLog.log("dsp", "Audio effects attached to session $audioSessionId")
    }

    private fun applyEffectStrengths() {
        try {
            // LoudnessEnhancer is attached session-safely but deliberately
            // left DISABLED: all gain staging (preamp / ReplayGain) already
            // happens in the PCM processor chain, and enabling both would
            // apply the same gain twice. See README Phase 6 notes.
            loudness?.enabled = false
        } catch (_: Throwable) { }
    }

    private fun releaseEffects() {
        try { loudness?.release() } catch (_: Throwable) { }
        loudness = null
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
        // v1.1.10 (user order — SUPERSEDES the v1.1.3/v1.1.4
        // behaviour): swiping the app from Recents is a FULL STOP,
        // always — playing or paused. The old contract stopped only
        // when paused and let playback + the foreground service run
        // on after a swipe (Spotify-style); the user explicitly
        // rejects that ("songs won't stop even I close from
        // background apps; this can drain battery").
        //
        // The latch is set FIRST: PlayerController's disconnect
        // listener auto-reconnects 300 ms after a disconnect, which
        // would otherwise revive this service moments after the
        // stop below. The latch blocks that path until the next
        // genuine app launch (MainActivity.onCreate clears it).
        swipedAway = true
        val player = mediaSession?.player
        val wasPlaying = player?.playWhenReady == true
        DiagLog.log(
            "player",
            "onTaskRemoved — FULL STOP (was ${if (wasPlaying) "playing" else "paused/idle"})",
        )
        // 1) Stop playback and clear the session's active state.
        //    onDestroy (via stopSelf) releases player + session,
        //    which also releases the ExoPlayer wakelock.
        player?.let {
            it.playWhenReady = false
            it.stop()
            it.clearMediaItems()
        }
        // 2) Tear down the foreground state + notification now.
        androidx.core.app.ServiceCompat.stopForeground(
            this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE,
        )
        // 3) The clear-cache-on-close wipe (toggle ON) still runs —
        //    playback is stopped first, so the v1.1.4 "never wipe
        //    under a live track" guard no longer applies — and
        //    stopSelf keeps the v1.1.9 (AUDIT P2-7) ordering: it
        //    WAITS for the IO cleanup to finish, then stops. Nothing
        //    in this path restarts the service afterwards.
        //
        // v1.1.12 (BUG 1 — THE ROOT CAUSE of "cache not clearing"):
        // the v1.1.10 code launched this wipe on the service
        // [scope] and then called super.onTaskRemoved(). Media3
        // 1.11.1's MediaSessionService.onTaskRemoved (bytecode-
        // verified against the shipped jar) is:
        //   if (!isPlaybackOngoing() || !isAnySessionPlaying())
        //       pauseAllPlayersAndStopSelf();
        // Step 1 above stops the player FIRST, so by the time super
        // ran, playback was by construction "not ongoing" — super
        // stopSelf()'d immediately, onDestroy cancelled [scope],
        // and the just-launched IO wipe was cancelled before it
        // could clear a single span (a pure ordering race the wipe
        // essentially always lost). Two fixes, both applied:
        //  (a) the wipe now runs on [cleanupScope], which onDestroy
        //      never cancels, and the pending flag is set BEFORE
        //      launch so an interrupted wipe self-heals at the
        //      next service start (see onCreate);
        //  (b) super.onTaskRemoved() is deliberately NOT called —
        //      its only behaviour is that auto-stop, which this
        //      method already performs explicitly, in the right
        //      order, below.
        var cleanup: kotlinx.coroutines.Job? = null
        if (com.sonora.audio.data.SonoraLogic.taskRemovedAction(settings.clearCacheOnClose) ==
            com.sonora.audio.data.SonoraLogic.TaskRemovedAction.WIPE_THEN_STOP
        ) {
            settings.cacheWipePending = true
            cleanup = clearCachesOnClose()
        }
        if (cleanup != null) {
            cleanup.invokeOnCompletion { stopSelf() }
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
                clearSharedStreamCache()
                cacheDir.listFiles()?.forEach { child ->
                    if (child.name != "stream_cache") {
                        try { child.deleteRecursively() } catch (_: Throwable) { }
                    }
                }
                com.sonora.audio.ui.ArtworkCache.clear()
                // v1.1.12 (BUG 1): the stream cache is reported on
                // its OWN line — it is the number the Settings
                // storage readout shows, so the user's next report
                // is provable from Diagnostics alone.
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
        releaseEffects()
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        /**
         * v1.1.10: set by onTaskRemoved — the user swiped the app
         * away, so the playback stack must stay DOWN. PlayerController
         * checks this before its disconnect auto-reconnect (the one
         * path that could revive the service after a swipe-stop).
         * Cleared only by a genuine app launch (MainActivity.onCreate).
         */
        @Volatile var swipedAway: Boolean = false

        @Volatile private var streamCache: SimpleCache? = null

        /**
         * Empties the shared stream cache through the Cache API
         * (safe while the cache is open — no index corruption).
         * No-op when no stream cache was created this process.
         */
        fun clearSharedStreamCache() {
            val cache = streamCache ?: return
            cache.keys.toList().forEach { key ->
                try { cache.removeResource(key) } catch (_: Throwable) { }
            }
        }

        /** One SimpleCache per directory per process (SimpleCache locks its directory). */
        fun sharedStreamCache(context: Context, limitMb: Int): SimpleCache =
            streamCache ?: synchronized(this) {
                streamCache ?: SimpleCache(
                    File(context.cacheDir, "stream_cache"),
                    LeastRecentlyUsedCacheEvictor(limitMb.coerceIn(50, 2048) * 1024L * 1024L),
                    StandaloneDatabaseProvider(context.applicationContext),
                ).also { streamCache = it }
            }
    }
}

/**
 * v1.1.3 (item 18A): bridge between PlayerController (UI side) and
 * the media session (service side) — same process, wired by hand
 * like the rest of the app's DI.
 *
 * Why this exists: with gapless OFF or crossfade ON, playback runs
 * in single-item mode (the timeline holds ONE media item and the
 * app advances manually). ExoPlayer then does not advertise
 * seek-to-next, so Media3's default media notification shows
 * play/pause only — the user's "no Next in my notch" report. In
 * that mode the service pins Previous/Next as session-command
 * buttons in the session's custom layout, which the default
 * notification provider renders as real actions; the commands
 * route back here to PlayerController.next()/previous().
 */
object NotificationNavBridge {
    const val CMD_NEXT = "com.sonora.pro.NEXT"
    const val CMD_PREVIOUS = "com.sonora.pro.PREVIOUS"

    @Volatile var onNext: (() -> Unit)? = null
    @Volatile var onPrevious: (() -> Unit)? = null
    @Volatile var singleItemSink: ((Boolean) -> Unit)? = null

    /** Last timeline shape reported by the controller; a recreated
     *  service re-applies it in onCreate (AUDIT P1-7). */
    @Volatile var lastSingleItem: Boolean = false

    fun setSingleItemTimeline(single: Boolean) {
        lastSingleItem = single
        singleItemSink?.invoke(single)
    }
}
