package com.sonora.audio.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.remote.Http
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.ResponseBody

private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024

/**
 * In-memory artwork cache (content:// album art + remote https art),
 * byte-bounded to 24 MB with single-flight in-flight network deduplication.
 */
object ArtworkCache {
    private const val MAX_BYTES = 24 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    internal val inflight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()

    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bmp: Bitmap) { cache.put(key, bmp) }
    fun entryCount(): Int = cache.snapshot().size
    fun clear() { cache.evictAll() }
}

private fun decodeSampled(bytes: ByteArray, maxDim: Int = 720): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply {
        inSampleSize = SonoraLogic.artworkSampleSize(bounds.outWidth, bounds.outHeight, maxDim)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun readLimitedBytes(body: ResponseBody?): ByteArray? {
    val stream = body?.byteStream() ?: return null
    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_ARTWORK_BYTES) return null
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
}

@Composable
fun rememberArtwork(uri: String?, large: Boolean = true): Bitmap? {
    val appContext = LocalContext.current.applicationContext
    val cacheKey = if (large) uri else uri?.let { "$it#s" }
    val state = produceState<Bitmap?>(
        initialValue = cacheKey?.let { ArtworkCache.get(it) },
        uri, large,
    ) {
        if (uri == null || cacheKey == null) {
            value = null
            return@produceState
        }
        ArtworkCache.get(cacheKey)?.let {
            value = it
            return@produceState
        }
        val existing = ArtworkCache.inflight[cacheKey]
        if (existing != null) {
            value = runCatching { existing.await() }.getOrNull()
            return@produceState
        }
        val deferred = CompletableDeferred<Bitmap?>()
        val race = ArtworkCache.inflight.putIfAbsent(cacheKey, deferred)
        if (race != null) {
            value = runCatching { race.await() }.getOrNull()
            return@produceState
        }
        val loaded = try {
            withContext(Dispatchers.IO) {
                val bytes = if (uri.startsWith("http", ignoreCase = true)) {
                    val req = runCatching { Request.Builder().url(uri).build() }.getOrNull()
                    if (req != null) {
                        Http.client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) null else readLimitedBytes(resp.body)
                        }
                    } else null
                } else {
                    appContext.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
                }
                val bmp = bytes?.let { decodeSampled(it, if (large) 720 else 192) }
                if (bmp != null) ArtworkCache.put(cacheKey, bmp)
                bmp
            }
        } catch (_: Throwable) {
            null
        } finally {
            ArtworkCache.inflight.remove(cacheKey, deferred)
        }
        deferred.complete(loaded)
        value = loaded
    }
    return state.value
}

// ---------- Pro Motion & Haptics Helpers ----------

@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    val systemOn = remember {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) != 0f
    }
    return SonoraLogic.motionDurations(So.motionMode, systemOn).enterMs > 0
}

@Composable
fun rememberProHaptic(): (HapticFeedbackType) -> Unit {
    val haptic = LocalHapticFeedback.current
    return remember(haptic) {
        { type ->
            if (So.hapticsEnabled) haptic.performHapticFeedback(type)
        }
    }
}

// ---------- Glassy Pro Design Primitives ----------

/**
 * Screen-level GPU-cheap ambient backdrop behind frosted glass layers.
 * Draws a zero-allocation dual radial gradient when [So.ambientGlow] is ON.
 */
@Composable
fun AmbientGlowBackdrop(
    modifier: Modifier = Modifier,
    glowColor: Color = So.Accent,
    secondaryColor: Color = Color(0xFF4F46E5),
    content: @Composable BoxScope.() -> Unit,
) {
    val bg = So.Background
    val glowOn = So.ambientGlow
    val isDark = So.isDark
    val pureBlack = So.pureBlack
    Box(
        modifier = modifier.drawBehind {
            drawRect(bg)
            if (glowOn && (!pureBlack || isDark)) {
                val primaryAlpha = when {
                    pureBlack -> 0.10f
                    isDark -> 0.16f
                    else -> 0.08f
                }
                val secAlpha = when {
                    pureBlack -> 0.05f
                    isDark -> 0.08f
                    else -> 0.04f
                }
                val r1 = size.maxDimension * 0.72f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor.copy(alpha = primaryAlpha), Color.Transparent),
                        center = Offset(size.width * 0.18f, size.height * 0.10f),
                        radius = r1,
                    ),
                    center = Offset(size.width * 0.18f, size.height * 0.10f),
                    radius = r1,
                )
                val r2 = size.maxDimension * 0.65f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(secondaryColor.copy(alpha = secAlpha), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.78f),
                        radius = r2,
                    ),
                    center = Offset(size.width * 0.88f, size.height * 0.78f),
                    radius = r2,
                )
            }
        },
        content = content,
    )
}

/**
 * Translucent glass panel with a specular top-to-bottom hairline border.
 * Safe inside LazyColumn/LazyRow/LazyVerticalGrid (no heavy RenderEffect blur).
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(So.CardCorner),
    strong: Boolean = false,
    accentTint: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val fill = when {
        accentTint -> So.Accent.copy(alpha = if (So.isDark) 0.16f else 0.12f)
        strong -> So.SurfaceGlassStrong
        else -> So.SurfaceGlass
    }
    val topEdge = if (accentTint) So.Accent.copy(alpha = 0.45f) else So.GlassHighlight
    val bottomEdge = if (accentTint) So.Accent.copy(alpha = 0.18f) else So.GlassBorder
    Box(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(
                BorderStroke(0.85.dp, Brush.verticalGradient(listOf(topEdge, bottomEdge))),
                shape,
            ),
        content = content,
    )
}

@Composable
fun GlassSectionCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(So.CardCorner),
    strong: Boolean = false,
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassSurface(modifier = modifier.fillMaxWidth(), shape = shape, strong = strong) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = CircleShape
    val fill = if (selected) {
        So.Accent
    } else {
        So.SurfaceGlass
    }
    val borderBrush = if (selected) {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), So.Accent))
    } else {
        Brush.verticalGradient(listOf(So.GlassHighlight, So.GlassBorder))
    }
    Row(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(BorderStroke(0.8.dp, borderBrush), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

// ---------- Artwork & Grids ----------

@Composable
fun ArtworkImage(uri: String?, size: Dp, corner: Dp = 8.dp, modifier: Modifier = Modifier) {
    val bmp = rememberArtwork(uri, large = size >= 100.dp)
    val shape = RoundedCornerShape(
        SonoraLogic.artworkCornerDp(So.artworkShape, size.value, corner.value).dp,
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(So.Elevated)
            .border(0.6.dp, So.GlassBorder, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Album artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        } else {
            Icon(
                MusicNoteIcon, contentDescription = null, tint = So.Muted,
                modifier = Modifier.size(size / 2),
            )
        }
    }
}

object GridSpec {
    val PagePadding = 16.dp
    val ColumnSpacing = 12.dp
    val RowSpacing = 16.dp
    const val COLUMNS = 2
}

@Composable
fun ArtworkImageFill(uri: String?, corner: Dp = 12.dp, modifier: Modifier = Modifier) {
    val bmp = rememberArtwork(uri)
    val shape = when (So.artworkShape) {
        "square" -> RoundedCornerShape(0.dp)
        "circle" -> CircleShape
        else -> RoundedCornerShape(corner)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .background(So.Elevated)
            .border(0.75.dp, So.GlassBorder, shape),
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
            Icon(
                MusicNoteIcon, contentDescription = null, tint = So.Muted,
                modifier = Modifier.size(48.dp),
            )
        }
    }
}

@Composable
fun Modifier.screenEnter(): Modifier {
    val context = LocalContext.current
    val systemAnimationsOn = remember {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) != 0f
    }
    val motion = SonoraLogic.motionDurations(So.motionMode, systemAnimationsOn)
    val progress = remember { Animatable(if (motion.enterMs == 0) 1f else 0f) }
    LaunchedEffect(motion.enterMs) {
        if (motion.enterMs > 0) progress.animateTo(1f, tween(motion.enterMs))
    }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 32f
    }
}

@Composable
fun SonoraUi.playingState(): Pair<String?, Boolean> {
    val queue by controller.queue.collectAsState()
    val index by controller.currentIndex.collectAsState()
    val playing by controller.isPlaying.collectAsState()
    return queue.getOrNull(index)?.id to playing
}

@Composable
fun SonoraUi.pendingState(): String? {
    val pending by controller.pendingTrackId.collectAsState()
    return pending
}

@Composable
fun PlayingIndicator(playing: Boolean, modifier: Modifier = Modifier) {
    val animationsOn = rememberAnimationsEnabled()
    val fractions = listOf(0.45f, 0.95f, 0.65f)
    val delays = listOf(0, 130, 260)
    val animatedFractions = if (playing && animationsOn) {
        val transition = rememberInfiniteTransition(label = "playingBars")
        fractions.mapIndexed { i, peak ->
            val anim by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = peak,
                animationSpec = infiniteRepeatable(
                    tween(durationMillis = 420, delayMillis = delays[i]),
                    RepeatMode.Reverse,
                ),
                label = "bar$i",
            )
            anim
        }
    } else if (playing) {
        listOf(0.6f, 0.95f, 0.7f)
    } else {
        listOf(0.35f, 0.6f, 0.45f)
    }
    Row(
        modifier = modifier.height(16.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        animatedFractions.forEach { fraction ->
            Box(
                Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .graphicsLayer {
                        scaleY = fraction
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .clip(RoundedCornerShape(2.dp))
                    .background(So.Accent),
            )
        }
    }
}

private enum class RowStatus { NONE, PENDING, PLAYING }

@Composable
fun TrackRow(
    track: AudioTrack,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    isPending: Boolean = false,
    isFavorite: Boolean = false,
    onClick: () -> Unit,
    onOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animationsOn = rememberAnimationsEnabled()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && animationsOn) 0.985f else 1f,
        animationSpec = tween(120),
        label = "rowPressScale",
    )
    val status = when {
        isPending -> RowStatus.PENDING
        isCurrent -> RowStatus.PLAYING
        else -> RowStatus.NONE
    }
    val rowCorner = (So.CardCorner.value * 0.7f).coerceIn(6f, 14f).dp
    val rowShape = RoundedCornerShape(rowCorner)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(rowShape)
            .background(
                when {
                    isCurrent -> So.Accent.copy(alpha = if (So.isDark) 0.13f else 0.10f)
                    else -> Color.Transparent
                },
            )
            .then(
                if (isCurrent) Modifier.border(0.75.dp, So.Accent.copy(alpha = 0.35f), rowShape)
                else Modifier,
            )
            .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = if (So.compactLists) 5.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(track.artworkUri, if (So.compactLists) 40.dp else 48.dp)
        Spacer(Modifier.width(if (So.compactLists) 10.dp else 12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isCurrent) So.Accent else So.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val subtitleParts = buildList {
                if (So.showArtistInLists) add(track.artist)
                if (So.showDurationInLists) add(SonoraLogic.formatDuration(track.durationMs))
            }
            if (subtitleParts.isNotEmpty()) {
                Text(
                    subtitleParts.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = So.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AnimatedContent(
            targetState = status,
            transitionSpec = {
                if (animationsOn) {
                    fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                } else {
                    EnterTransition.None togetherWith ExitTransition.None
                }
            },
            label = "rowStatus",
        ) { s ->
            Box(
                Modifier.size(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                when (s) {
                    RowStatus.PENDING ->
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = So.Accent,
                            strokeWidth = 2.dp,
                        )
                    RowStatus.PLAYING -> PlayingIndicator(playing = isPlaying)
                    RowStatus.NONE -> Unit
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        if (isFavorite) {
            Text("♥", color = So.Accent, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(4.dp))
        }
        if (track.hiResFlac) {
            Text(
                "Hi-Res FLAC",
                style = MaterialTheme.typography.labelSmall,
                color = So.OnAccent,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(So.Accent)
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        IconButton(onClick = onOptions, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Options for ${track.title}", tint = So.Muted)
        }
    }
}

@Composable
fun ShimmerBox(modifier: Modifier = Modifier, height: Dp = 56.dp) {
    val animationsOn = rememberAnimationsEnabled()
    val alpha = if (animationsOn) {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val a by transition.animateFloat(
            initialValue = 0.38f, targetValue = 0.78f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "shimmerAlpha",
        )
        a
    } else 0.52f
    val shape = RoundedCornerShape((So.CardCorner.value * 0.7f).coerceIn(8f, 16f).dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(So.SurfaceGlass.copy(alpha = alpha))
            .border(0.6.dp, So.GlassBorder, shape),
    )
}

@Composable
fun ShimmerList(count: Int = 5) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(count) { ShimmerBox() }
    }
}

@Composable
fun EmptyErrorState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    GlassSectionCard(modifier = modifier.padding(24.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(HeadphonesIcon, contentDescription = null, tint = So.Accent, modifier = Modifier.size(56.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, color = So.Text, fontWeight = FontWeight.Bold)
            Text(message, style = MaterialTheme.typography.bodySmall, color = So.Muted)
            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = So.Accent, contentColor = So.OnAccent),
                ) { Text(actionLabel, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = MaterialTheme.typography.headlineSmall,
        color = So.Text,
        fontWeight = FontWeight.Bold,
        modifier = modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
fun FadeInSection(content: @Composable () -> Unit) {
    val animationsOn = rememberAnimationsEnabled()
    if (!animationsOn) {
        content()
        return
    }
    val state = remember { MutableTransitionState(false) }
    state.targetState = true
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn(tween(250)),
    ) { content() }
}
