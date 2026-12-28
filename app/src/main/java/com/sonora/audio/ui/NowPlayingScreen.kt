package com.sonora.audio.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.palette.graphics.Palette
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import com.sonora.audio.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun NowPlayingScreen(
    ui: SonoraUi,
    controller: PlayerController,
    onCollapse: () -> Unit,
    onShowQueue: () -> Unit,
    onShowAudioInfo: (AudioTrack) -> Unit,
    onOptions: (AudioTrack) -> Unit,
    onShowEqualizer: () -> Unit = {},
) {
    val queue by controller.queue.collectAsState()
    val index by controller.currentIndex.collectAsState()
    val isPlaying by controller.isPlaying.collectAsState()
    val shuffle by controller.shuffle.collectAsState()
    val repeat by controller.repeatMode.collectAsState()
    val liveFormat by controller.liveFormat.collectAsState()
    val track = queue.getOrNull(index)

    if (track == null) {
        AmbientGlowBackdrop(Modifier.fillMaxSize()) {
            EmptyErrorState(
                title = "Nothing playing",
                message = "Pick a track from your library to start listening.",
                actionLabel = "Close",
                onAction = onCollapse,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        return
    }

    val isFavorite = track.id in ui.favorites
    val bitPerfect by com.sonora.audio.player.DspRuntime.bitPerfectActive.collectAsState()
    val haptic = rememberProHaptic()
    val animationsOn = rememberAnimationsEnabled()
    val context = LocalContext.current

    val shuffleTwist = remember { Animatable(0f) }
    val repeatSpin = remember { Animatable(0f) }

    val downloadMotionMs = if (animationsOn) {
        SonoraLogic.motionDurations(So.motionMode, true).enterMs
    } else 0
    val downloadProgress by ui.cache.progress.collectAsState()
    var waitingForWifiTrackId by remember { mutableStateOf<String?>(null) }
    val downloadCached by produceState(false, track.id, ui.version, downloadProgress) {
        value = withContext(Dispatchers.IO) { ui.cache.isCached(track.id) }
    }
    val downloadActive = ui.cache.isDownloading(track.id) || downloadProgress.containsKey(track.id)
    val downloadState = SonoraLogic.downloadIconState(
        cacheAllowed = DspLogic.cacheAllowed(track),
        isRemote = track.sourceType != SourceTypes.LOCAL,
        isCached = downloadCached,
        isDownloading = downloadActive,
        waitingForWifi = waitingForWifiTrackId == track.id,
    )
    val downloadDrop = remember { Animatable(0f) }
    val downloadDoneScale = remember { Animatable(1f) }
    var previousDownloadState by remember(track.id) { mutableStateOf(downloadState) }
    LaunchedEffect(track.id, downloadState) {
        if (previousDownloadState == SonoraLogic.DownloadIconState.DOWNLOADING &&
            downloadState == SonoraLogic.DownloadIconState.DONE &&
            downloadMotionMs > 0
        ) {
            downloadDoneScale.snapTo(0.75f)
            downloadDoneScale.animateTo(1.12f, tween(downloadMotionMs))
            downloadDoneScale.animateTo(1f, tween(downloadMotionMs))
        }
        previousDownloadState = downloadState
        if (downloadState == SonoraLogic.DownloadIconState.DONE ||
            downloadState == SonoraLogic.DownloadIconState.DOWNLOADING
        ) {
            waitingForWifiTrackId = null
        }
    }

    var artDir by remember { mutableIntStateOf(1) }
    fun goNext() {
        haptic(HapticFeedbackType.TextHandleMove)
        artDir = 1
        controller.next()
    }
    fun goPrevious() {
        haptic(HapticFeedbackType.TextHandleMove)
        artDir = -1
        controller.previous()
    }
    fun goPreviousSwipe() {
        haptic(HapticFeedbackType.TextHandleMove)
        artDir = -1
        controller.forcePreviousItem()
    }

    val animScope = rememberCoroutineScope()
    val likeAnim = remember { Animatable(0f) }
    var likeBurst by remember { mutableStateOf(false) }

    var showAddToPlaylist by rememberSaveable { mutableStateOf(false) }
    if (showAddToPlaylist) {
        AddToPlaylistDialog(
            ui = ui,
            track = track,
            onDone = { showAddToPlaylist = false },
            onBack = { showAddToPlaylist = false },
        )
    }

    val chipTrack = remember(track, liveFormat) {
        if (track.sampleRateHz > 0) track
        else track.copy(sampleRateHz = liveFormat.sampleRateHz)
    }

    // Dynamic Palette ambient extraction when Now Playing Backdrop == "dynamic"
    val bmp = rememberArtwork(track.artworkUri, large = true)
    val defaultAccent = So.Accent
    val paletteColor by produceState(initialValue = defaultAccent, bmp, So.nowPlayingBackdrop) {
        value = if (So.nowPlayingBackdrop == "dynamic" && bmp != null) {
            withContext(Dispatchers.Default) {
                runCatching {
                    val p = Palette.from(bmp).maximumColorCount(12).generate()
                    val rgb = p.getVibrantColor(p.getMutedColor(0))
                    if (rgb != 0) Color(rgb) else defaultAccent
                }.getOrDefault(defaultAccent)
            }
        } else {
            defaultAccent
        }
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = if (So.nowPlayingBackdrop == "minimal") So.Background else paletteColor,
        animationSpec = tween(if (animationsOn) 450 else 0),
        label = "npGlow",
    )

    val rootMod = if (So.nowPlayingBackdrop == "minimal") {
        Modifier.fillMaxSize().background(So.Background)
    } else {
        Modifier.fillMaxSize()
    }

    AmbientGlowBackdrop(
        modifier = rootMod,
        glowColor = ambientGlowColor,
        secondaryColor = if (So.nowPlayingBackdrop == "dynamic") So.Accent else ambientGlowColor,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compactHeight = maxHeight < 620.dp
            val artHeight = (maxHeight * 0.45f).coerceIn(190.dp, 400.dp)
            val contentColModifier = if (compactHeight) {
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            } else {
                Modifier.fillMaxSize()
            }

            Column(contentColModifier) {
                // ---------- artwork zone (edge-bleed) ----------
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(artHeight)
                        .pointerInput(track.id, So.artworkSwipeEnabled) {
                            if (!So.artworkSwipeEnabled) return@pointerInput
                            var startX = 0f
                            var lastX = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    startX = offset.x
                                    lastX = offset.x
                                },
                                onDragEnd = {
                                    when (SonoraLogic.swipeAction(lastX - startX)) {
                                        SonoraLogic.SwipeAction.NEXT -> goNext()
                                        SonoraLogic.SwipeAction.PREVIOUS -> goPreviousSwipe()
                                        SonoraLogic.SwipeAction.NONE -> Unit
                                    }
                                },
                            ) { change, _ -> lastX = change.position.x }
                        },
                ) {
                    AnimatedContent(
                        targetState = track,
                        transitionSpec = {
                            if (animationsOn) {
                                (slideInHorizontally(tween(250)) { w -> artDir * w } + fadeIn(tween(250))) togetherWith
                                    (slideOutHorizontally(tween(250)) { w -> -artDir * w } + fadeOut(tween(200)))
                            } else {
                                EnterTransition.None togetherWith ExitTransition.None
                            }
                        },
                        label = "artworkSlide",
                        modifier = Modifier.fillMaxSize(),
                    ) { shownTrack ->
                        ArtworkFill(shownTrack.artworkUri, shownTrack.album)
                    }

                    // Soft gradient melt into ambient backdrop
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(110.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, So.Background.copy(alpha = 0.85f)),
                                ),
                            ),
                    )
                    // Top scrim for legible controls over bright art
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(92.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent),
                                ),
                            ),
                    )
                    // Overlaid glassy top header
                    Row(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.34f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                                .clickable(onClick = onCollapse),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Collapse now playing",
                                tint = Color.White,
                            )
                        }
                        Column(
                            Modifier.weight(1f).padding(horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                "NOW PLAYING",
                                color = Color.White.copy(alpha = 0.86f),
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 2.sp,
                            )
                            Text(
                                SonoraLogic.sourceDisplayName(track.sourceType) + " • " + track.album,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.34f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                                .clickable { onOptions(track) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = "Track options",
                                tint = Color.White,
                            )
                        }
                    }
                }

                // ---------- body: centred and wrapped in glass accents ----------
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (compactHeight) Modifier else Modifier.weight(1f))
                        .padding(horizontal = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(6.dp))
                    val useGlassCard = So.nowPlayingBackdrop == "glass"
                    val titleContainer: @Composable (@Composable () -> Unit) -> Unit = { inner ->
                        if (useGlassCard) {
                            GlassSurface(
                                modifier = Modifier.fillMaxWidth(),
                                content = {
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) { inner() }
                                },
                            )
                        } else {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) { inner() }
                        }
                    }

                    titleContainer {
                        Text(
                            track.title,
                            color = So.Text,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            track.artist,
                            color = So.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                        if (track.album.isNotBlank()) {
                            Text(
                                track.album,
                                color = So.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            if (So.showFormatBadges) {
                                GlassPill(onClick = { onShowAudioInfo(track) }) {
                                    Text(
                                        SonoraLogic.formatBadge(chipTrack),
                                        color = So.Accent,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (bitPerfect) {
                                Spacer(Modifier.width(8.dp))
                                GlassPill(selected = true) {
                                    Text(
                                        "BIT-PERFECT",
                                        color = So.OnAccent,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                        if (downloadState != SonoraLogic.DownloadIconState.HIDDEN) {
                            val downloadDescription = when (downloadState) {
                                SonoraLogic.DownloadIconState.DONE -> "Downloaded"
                                SonoraLogic.DownloadIconState.DOWNLOADING ->
                                    "Downloading ${downloadProgress[track.id] ?: 0} percent, tap to cancel"
                                SonoraLogic.DownloadIconState.WAITING_WIFI -> "Waiting for Wi-Fi"
                                SonoraLogic.DownloadIconState.NOT_ALLOWED -> "Download not allowed for this source"
                                else -> "Download"
                            }
                            IconButton(
                                onClick = {
                                    haptic(HapticFeedbackType.LongPress)
                                    when (downloadState) {
                                        SonoraLogic.DownloadIconState.READY,
                                        SonoraLogic.DownloadIconState.WAITING_WIFI -> {
                                            if (downloadMotionMs > 0) {
                                                animScope.launch {
                                                    downloadDrop.snapTo(0f)
                                                    downloadDrop.animateTo(1f, tween(downloadMotionMs))
                                                    downloadDrop.snapTo(0f)
                                                }
                                            }
                                            val result = ui.cache.enqueue(track)
                                            waitingForWifiTrackId =
                                                if (result == com.sonora.audio.data.CacheManager.EnqueueResult.WIFI_BLOCKED) {
                                                    track.id
                                                } else {
                                                    null
                                                }
                                            ui.onChanged()
                                        }
                                        SonoraLogic.DownloadIconState.DOWNLOADING -> {
                                            ui.cache.cancel(track.id)
                                            ui.onChanged()
                                        }
                                        SonoraLogic.DownloadIconState.NOT_ALLOWED -> {
                                            android.widget.Toast.makeText(
                                                context,
                                                "Online songs are streaming-only",
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                        else -> Unit
                                    }
                                },
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .size(44.dp)
                                    .semantics { contentDescription = downloadDescription },
                            ) {
                                DownloadStateIcon(
                                    state = downloadState,
                                    progress = downloadProgress[track.id],
                                    drop = downloadDrop.value,
                                    doneScale = downloadDoneScale.value,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    SeekBarSection(controller)

                    Spacer(Modifier.height(14.dp))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                haptic(HapticFeedbackType.TextHandleMove)
                                controller.setShuffle(!shuffle)
                                if (animationsOn) {
                                    animScope.launch {
                                        shuffleTwist.snapTo(0f)
                                        shuffleTwist.animateTo(1f, tween(300))
                                    }
                                }
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            val twist = shuffleTwist.value
                            Icon(
                                ShuffleIcon, contentDescription = "Shuffle",
                                tint = if (shuffle) So.Accent else So.Muted,
                                modifier = Modifier.size(20.dp).graphicsLayer {
                                    rotationY = 360f * twist
                                    val pulse = 1f + 0.18f * sin(Math.PI * twist.toDouble()).toFloat()
                                    scaleX = pulse
                                    scaleY = pulse
                                    cameraDistance = 24f
                                },
                            )
                        }
                        IconButton(onClick = { goPrevious() }, modifier = Modifier.size(56.dp)) {
                            Icon(
                                SkipPreviousIcon, contentDescription = "Previous track",
                                tint = So.Text, modifier = Modifier.size(34.dp),
                            )
                        }
                        PlayPauseGlassButton(
                            isPlaying = isPlaying,
                            animationsOn = animationsOn,
                            onClick = {
                                haptic(HapticFeedbackType.LongPress)
                                controller.togglePlayPause()
                            },
                        )
                        IconButton(onClick = { goNext() }, modifier = Modifier.size(56.dp)) {
                            Icon(
                                SkipNextIcon, contentDescription = "Next track",
                                tint = So.Text, modifier = Modifier.size(34.dp),
                            )
                        }
                        IconButton(
                            onClick = {
                                haptic(HapticFeedbackType.TextHandleMove)
                                controller.cycleRepeat()
                                if (animationsOn) {
                                    animScope.launch {
                                        repeatSpin.snapTo(0f)
                                        repeatSpin.animateTo(1f, tween(300))
                                    }
                                }
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    RepeatIcon, contentDescription = "Repeat mode",
                                    tint = if (repeat != Player.REPEAT_MODE_OFF) So.Accent else So.Muted,
                                    modifier = Modifier.size(20.dp).graphicsLayer {
                                        rotationZ = 360f * repeatSpin.value
                                    },
                                )
                                if (repeat == Player.REPEAT_MODE_ONE) {
                                    Text("1", color = So.Accent, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    if (!compactHeight) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(14.dp))

                    // ---------- glassy action dock: Like / EQ / Queue / Info ----------
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerAction(
                                label = "Like",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptic(HapticFeedbackType.LongPress)
                                    val nowFavorite = !isFavorite
                                    ui.store.setFavorite(track, nowFavorite)
                                    ui.onChanged()
                                    if (animationsOn) {
                                        animScope.launch {
                                            likeBurst = nowFavorite
                                            likeAnim.snapTo(0f)
                                            likeAnim.animateTo(1f, tween(450))
                                        }
                                    }
                                },
                            ) {
                                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                    val p = likeAnim.value
                                    if (likeBurst && p > 0f && p < 1f) {
                                        Canvas(Modifier.fillMaxSize()) {
                                            val particles = SonoraLogic.likeBurstParticles(p)
                                            val centre = Offset(size.width / 2f, size.height / 2f)
                                            val dist = particles.firstOrNull()?.distanceFraction ?: 0f
                                            drawCircle(
                                                color = So.Accent.copy(alpha = (1f - p) * 0.55f),
                                                radius = size.minDimension / 2f * (0.45f + 0.55f * dist),
                                                center = centre,
                                                style = Stroke(width = 1.5.dp.toPx()),
                                            )
                                            particles.forEach { particle ->
                                                val rad = Math.toRadians(particle.angleDeg.toDouble())
                                                val r = dist * size.minDimension * 0.46f
                                                drawCircle(
                                                    color = So.Accent.copy(alpha = particle.alpha),
                                                    radius = 2.6.dp.toPx() * particle.scale,
                                                    center = Offset(
                                                        centre.x + (cos(rad) * r).toFloat(),
                                                        centre.y + (sin(rad) * r).toFloat(),
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    val heartScale = if (likeBurst) {
                                        SonoraLogic.likePopScale(likeAnim.value)
                                    } else {
                                        1f - 0.18f * sin(Math.PI * likeAnim.value).toFloat()
                                    }
                                    Icon(
                                        if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        contentDescription = "Like",
                                        tint = if (isFavorite) So.Accent else So.Muted,
                                        modifier = Modifier.graphicsLayer {
                                            scaleX = heartScale
                                            scaleY = heartScale
                                        },
                                    )
                                }
                            }
                            PlayerAction(label = "EQ", modifier = Modifier.weight(1f), onClick = onShowEqualizer) {
                                Icon(EqIcon, contentDescription = "Equalizer", tint = So.Muted)
                            }
                            PlayerAction(label = "Queue", modifier = Modifier.weight(1f), onClick = onShowQueue) {
                                Icon(Icons.Filled.List, contentDescription = "Queue", tint = So.Muted)
                            }
                            PlayerAction(label = "Info", modifier = Modifier.weight(1f), onClick = { onShowAudioInfo(track) }) {
                                Icon(Icons.Filled.Info, contentDescription = "Audio info", tint = So.Muted)
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    GlassSurface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clickable { showAddToPlaylist = true },
                        shape = RoundedCornerShape(14.dp),
                        accentTint = true,
                    ) {
                        Row(
                            Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = null,
                                tint = So.Accent,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Add to Playlist",
                                color = So.Accent,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }
}

@Composable
private fun PlayPauseGlassButton(
    isPlaying: Boolean,
    animationsOn: Boolean = true,
    onClick: () -> Unit,
) {
    val pulsing = isPlaying && animationsOn
    val phase: Float
    val breathe: Float
    if (pulsing) {
        val transition = rememberInfiniteTransition(label = "playPulse")
        val p by transition.animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(
                tween(1800, easing = LinearEasing), RepeatMode.Restart,
            ),
            label = "pulsePhase",
        )
        val b by transition.animateFloat(
            initialValue = 1f, targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                tween(900, easing = LinearEasing), RepeatMode.Reverse,
            ),
            label = "pulseBreathe",
        )
        phase = p
        breathe = b
    } else {
        phase = 0f
        breathe = 1f
    }
    Box(contentAlignment = Alignment.Center) {
        if (pulsing) {
            listOf(phase, (phase + 0.5f) % 1f).forEach { p ->
                Box(
                    Modifier
                        .size(64.dp)
                        .graphicsLayer {
                            val s = 1f + 0.52f * p
                            scaleX = s
                            scaleY = s
                        }
                        .border(
                            2.dp, So.Accent.copy(alpha = (1f - p) * 0.30f),
                            CircleShape,
                        ),
                )
            }
        }
        GlassSurface(
            modifier = Modifier
                .size(64.dp)
                .graphicsLayer {
                    if (pulsing) {
                        scaleX = breathe
                        scaleY = breathe
                    }
                }
                .shadow(10.dp, CircleShape)
                .clickable(onClick = onClick),
            shape = CircleShape,
            strong = true,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.animation.Crossfade(
                    targetState = isPlaying,
                    animationSpec = tween(if (animationsOn) 150 else 0),
                    label = "playPauseMorph",
                ) { playing ->
                    Icon(
                        if (playing) PauseIcon else Icons.Filled.PlayArrow,
                        contentDescription = if (playing) "Pause" else "Play",
                        tint = So.Text,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtworkFill(uri: String?, albumName: String = "") {
    val bmp = rememberArtwork(uri)
    Box(
        Modifier.fillMaxSize().background(So.Elevated),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Album artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(So.Elevated, So.Surface)),
                ),
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 32.dp),
            ) {
                Icon(
                    MusicNoteIcon, contentDescription = null, tint = So.Muted,
                    modifier = Modifier.size(56.dp),
                )
                if (albumName.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        albumName,
                        color = So.Text.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadStateIcon(
    state: SonoraLogic.DownloadIconState,
    progress: Int?,
    drop: Float,
    doneScale: Float,
) {
    Canvas(Modifier.size(22.dp)) {
        val unit = size.minDimension / 24f
        fun px(v: Float): Float = v * unit
        fun py(v: Float): Float = v * unit
        val muted = So.Muted
        val accent = So.Accent
        if (state == SonoraLogic.DownloadIconState.DONE) {
            fun sx(v: Float): Float = 12f + (v - 12f) * doneScale
            fun sy(v: Float): Float = 12f + (v - 12f) * doneScale
            drawLine(
                color = accent,
                start = Offset(px(sx(7f)), py(sy(12.5f))),
                end = Offset(px(sx(11f)), py(sy(16.5f))),
                strokeWidth = 2f * unit,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = accent,
                start = Offset(px(sx(11f)), py(sy(16.5f))),
                end = Offset(px(sx(17.5f)), py(sy(7.5f))),
                strokeWidth = 2f * unit,
                cap = StrokeCap.Round,
            )
            drawRect(
                color = accent,
                topLeft = Offset(px(5f), py(18f)),
                size = Size(px(14f), py(2f)),
            )
        } else {
            val dy = drop * 2f
            val arrowColor = when (state) {
                SonoraLogic.DownloadIconState.DOWNLOADING -> muted.copy(alpha = 0.45f)
                SonoraLogic.DownloadIconState.WAITING_WIFI -> muted.copy(alpha = 0.6f)
                SonoraLogic.DownloadIconState.NOT_ALLOWED -> muted.copy(alpha = 0.35f)
                else -> muted
            }
            val arrow = Path().apply {
                moveTo(px(19f), py(9f + dy))
                lineTo(px(15f), py(9f + dy))
                lineTo(px(15f), py(3f + dy))
                lineTo(px(9f), py(3f + dy))
                lineTo(px(9f), py(9f + dy))
                lineTo(px(5f), py(9f + dy))
                lineTo(px(12f), py(16f + dy))
                close()
            }
            drawPath(arrow, color = arrowColor)
            drawRect(
                color = arrowColor,
                topLeft = Offset(px(5f), py(18f)),
                size = Size(px(14f), py(2f)),
            )
            if (state == SonoraLogic.DownloadIconState.DOWNLOADING ||
                state == SonoraLogic.DownloadIconState.WAITING_WIFI
            ) {
                drawRect(
                    color = muted.copy(alpha = 0.25f),
                    topLeft = Offset(px(5f), py(22.3f)),
                    size = Size(px(14f), py(1.2f)),
                )
                if (state == SonoraLogic.DownloadIconState.DOWNLOADING) {
                    drawRect(
                        color = accent,
                        topLeft = Offset(px(5f), py(22.3f)),
                        size = Size(px(14f * SonoraLogic.downloadProgressFraction(progress)), py(1.2f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerAction(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Box(Modifier.height(42.dp), contentAlignment = Alignment.Center) { content() }
        if (So.showPlayerActionLabels) {
            Spacer(Modifier.height(2.dp))
            Text(label, color = So.Muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SeekBarSection(controller: PlayerController) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val isPlaying by controller.isPlaying.collectAsState()

    LaunchedEffect(isPlaying) {
        while (true) {
            if (!dragging) {
                position = controller.currentPositionMs()
                duration = controller.durationMs()
                buffered = controller.bufferedPositionMs()
            }
            delay(250)
        }
    }
    val dur = if (duration > 0) duration else 1L
    val progress = (position.toFloat() / dur).coerceIn(0f, 1f)
    val shownFraction = if (dragging) dragFraction else progress
    val bufferedFraction = (buffered.toFloat() / dur).coerceIn(0f, 1f)
    val shownPos = if (dragging) (dragFraction * dur).toLong() else position
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.3f else 1f,
        animationSpec = tween(180),
        label = "thumbScale",
    )

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(dur) {
                    detectTapGestures { offset ->
                        val f = (offset.x / size.width).coerceIn(0f, 1f)
                        controller.seekTo((f * dur).toLong())
                    }
                }
                .pointerInput(dur) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / size.width).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            controller.seekTo((dragFraction * dur).toLong())
                            dragging = false
                        },
                        onDragCancel = { dragging = false },
                    ) { change, _ ->
                        dragFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.fillMaxWidth().height(3.dp)
                    .clip(RoundedCornerShape(2.dp)).background(So.Elevated),
            )
            if (bufferedFraction > 0f) {
                Box(
                    Modifier.fillMaxWidth(bufferedFraction).height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(So.Muted.copy(alpha = 0.45f)),
                )
            }
            Box(
                Modifier.fillMaxWidth(shownFraction).height(3.dp)
                    .clip(RoundedCornerShape(2.dp)).background(So.Accent.copy(alpha = 0.85f)),
            )
            Box(
                Modifier.fillMaxWidth(shownFraction).fillMaxHeight(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier
                        .size(24.dp)
                        .graphicsLayer {
                            scaleX = thumbScale
                            scaleY = thumbScale
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape)
                            .background(So.Accent.copy(alpha = 0.16f)),
                    )
                    Box(
                        Modifier.size(12.dp)
                            .shadow(4.dp, CircleShape)
                            .clip(CircleShape)
                            .background(So.Text),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                SonoraLogic.formatDuration(shownPos),
                color = So.Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "-" + SonoraLogic.formatDuration(dur - shownPos),
                color = So.Muted,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.End,
            )
        }
    }
}

/** Persistent Glassy Pro mini player above the bottom bar. */
@Composable
fun MiniPlayer(
    controller: PlayerController,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val queue by controller.queue.collectAsState()
    val index by controller.currentIndex.collectAsState()
    val isPlaying by controller.isPlaying.collectAsState()
    val track = queue.getOrNull(index) ?: return
    val animationsOn = rememberAnimationsEnabled()
    val haptic = rememberProHaptic()

    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(1L) }
    LaunchedEffect(track.id, isPlaying) {
        position = controller.currentPositionMs()
        duration = controller.durationMs().coerceAtLeast(1L)
        while (isPlaying) {
            delay(500)
            position = controller.currentPositionMs()
            duration = controller.durationMs().coerceAtLeast(1L)
        }
    }

    val shape = RoundedCornerShape(16.dp)
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .pointerInput(track.id, So.artworkSwipeEnabled) {
                if (!So.artworkSwipeEnabled) return@pointerInput
                var startX = 0f
                var lastX = 0f
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        startX = offset.x
                        lastX = offset.x
                    },
                    onDragEnd = {
                        when (SonoraLogic.swipeAction(lastX - startX)) {
                            SonoraLogic.SwipeAction.NEXT -> {
                                haptic(HapticFeedbackType.TextHandleMove)
                                controller.next()
                            }
                            SonoraLogic.SwipeAction.PREVIOUS -> {
                                haptic(HapticFeedbackType.TextHandleMove)
                                controller.forcePreviousItem()
                            }
                            SonoraLogic.SwipeAction.NONE -> Unit
                        }
                    },
                ) { change, _ -> lastX = change.position.x }
            },
        shape = shape,
        strong = true,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (So.showMiniPlayerArtwork) {
                    Box(Modifier.clickable { onOpen() }) {
                        ArtworkImage(track.artworkUri, 44.dp)
                    }
                    Spacer(Modifier.width(10.dp))
                }
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                        .padding(vertical = 2.dp)
                        .clickable { onOpen() },
                ) {
                    Text(
                        track.title,
                        color = So.Text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                        modifier = if (animationsOn) Modifier.basicMarquee() else Modifier,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        track.artist,
                        color = So.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                IconButton(
                    onClick = {
                        haptic(HapticFeedbackType.LongPress)
                        controller.togglePlayPause()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    androidx.compose.animation.Crossfade(
                        targetState = isPlaying,
                        animationSpec = tween(if (animationsOn) 150 else 0),
                        label = "miniPlayPauseMorph",
                    ) { playing ->
                        Icon(
                            if (playing) PauseIcon else Icons.Filled.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = So.Text,
                        )
                    }
                }
                IconButton(
                    onClick = {
                        haptic(HapticFeedbackType.TextHandleMove)
                        controller.next()
                    },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(SkipNextIcon, contentDescription = "Next track", tint = So.Text)
                }
            }
            if (So.miniPlayerProgress) {
                LinearProgressIndicator(
                    progress = { (position.toFloat() / duration).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.5.dp),
                    color = So.Accent,
                    trackColor = So.Border.copy(alpha = 0.35f),
                )
            }
        }
    }
}
