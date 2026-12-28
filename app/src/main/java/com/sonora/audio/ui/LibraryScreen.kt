package com.sonora.audio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.PlaylistInfo
import com.sonora.audio.data.SonoraLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(ui: SonoraUi, resetToken: Int = 0) {
    var section by rememberSaveable {
        mutableIntStateOf(SonoraLogic.libraryStartSection(ui.settings.libraryStartSection))
    }
    var filter by rememberSaveable { mutableStateOf("") }
    var lastResetSeen by rememberSaveable { mutableIntStateOf(resetToken) }
    androidx.compose.runtime.LaunchedEffect(resetToken) {
        if (resetToken > lastResetSeen) {
            lastResetSeen = resetToken
            section = SonoraLogic.libraryStartSection(ui.settings.libraryStartSection)
            filter = ""
        }
    }
    var sortMode by rememberSaveable { mutableStateOf(ui.settings.librarySort) }
    val haptic = rememberProHaptic()
    val songs = remember(filter, ui.localTracks, sortMode) {
        val filtered = if (filter.isBlank()) {
            ui.localTracks
        } else {
            ui.localTracks.filter {
                SonoraLogic.matches(filter, it.title, it.artist, it.album)
            }
        }
        SonoraLogic.sortLibraryBy(filtered, sortMode)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LibrarySectionChip(section == 0, "Songs") {
                haptic(HapticFeedbackType.TextHandleMove)
                section = 0
            }
            LibrarySectionChip(section == 1, "Offline") {
                haptic(HapticFeedbackType.TextHandleMove)
                section = 1
            }
        }
        if (section == 0) {
            GlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(So.CardCorner),
                strong = true,
            ) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = {
                        Text(
                            "Filter songs",
                            color = So.Muted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = So.Accent) },
                    trailingIcon = {
                        if (filter.isNotEmpty()) {
                            IconButton(onClick = { filter = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear filter", tint = So.Muted)
                            }
                        }
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedTextColor = So.Text,
                        unfocusedTextColor = So.Text,
                        cursorColor = So.Accent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    listOf(
                        "az" to "A-Z", "recent" to "Recent",
                        "duration" to "Duration", "artist" to "Artist",
                    ),
                    key = { it.first },
                ) { (mode, label) ->
                    LibrarySectionChip(sortMode == mode, label) {
                        haptic(HapticFeedbackType.TextHandleMove)
                        sortMode = mode
                        ui.settings.librarySort = mode
                    }
                }
            }
            SongsList(ui, songs)
        } else {
            OfflineTab(ui)
        }
    }
}

@Composable
private fun LibrarySectionChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1, softWrap = false) },
        shape = RoundedCornerShape(50),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = So.GlassBorder,
            selectedBorderColor = So.Accent,
        ),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = So.SurfaceGlass,
            labelColor = So.Text,
            selectedContainerColor = So.Accent,
            selectedLabelColor = So.OnAccent,
        ),
    )
}

@Composable
private fun SongsList(ui: SonoraUi, tracks: List<com.sonora.audio.data.AudioTrack>) {
    // v1.1.12 (BUG 2): scroll survives tab switches via the
    // saveable registry — same retention discipline as Home/Search.
    val listState = rememberSaveable(
        saver = androidx.compose.foundation.lazy.LazyListState.Saver,
    ) { androidx.compose.foundation.lazy.LazyListState() }
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    if (tracks.isEmpty()) {
        EmptyErrorState(
            title = "No songs",
            message = "No supported audio files match. Sonora Pro plays FLAC, WAV, ALAC, MP3, OGG, OPUS and M4A files longer than the minimum duration set in Settings.",
            actionLabel = "Scan now",
            onAction = ui.onScan,
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            TrackRow(
                track = track,
                isFavorite = track.id in ui.favorites,
                isCurrent = track.id == currentId,
                isPlaying = playingNow && track.id == currentId,
                isPending = track.id == pendingId,
                onClick = { ui.onPlay(tracks, index) },
                onOptions = { ui.onOptions(track) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

/** Offline tab (Phase 7): downloaded tracks with sizes; they play from the local file. */
@Composable
private fun OfflineTab(ui: SonoraUi) {
    // v1.1.12 (BUG 2): scroll retention, as in SongsList above.
    val listState = rememberSaveable(
        saver = androidx.compose.foundation.lazy.LazyListState.Saver,
    ) { androidx.compose.foundation.lazy.LazyListState() }
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    // v1.1.9 (AUDIT P1-8): store reads + the downloads size walk run
    // on IO via produceState — never inside composition.
    val records by produceState<List<com.sonora.audio.data.CachedTrackInfo>>(
        emptyList(), ui.version,
    ) {
        value = withContext(Dispatchers.IO) { ui.store.cachedTracks() }
    }
    val done = records.filter { it.status == com.sonora.audio.data.CachedTrackInfo.STATUS_DONE }
    val tracks by produceState<List<AudioTrack>>(emptyList(), records, ui.version) {
        // v1.1.10: Offline lists A→Z by title too — the same fixed
        // order as the Songs section (SonoraLogic.sortForLibrary).
        value = withContext(Dispatchers.IO) {
            SonoraLogic.sortForLibrary(ui.resolve(done.map { it.trackId }))
        }
    }
    val totalBytes by produceState(0L, ui.version) {
        value = withContext(Dispatchers.IO) { ui.cache.totalSizeBytes() }
    }
    val progress by ui.cache.progress.collectAsState()
    if (records.isEmpty()) {
        EmptyErrorState(
            title = "No downloads yet",
            message = "Songs you download in Sonora Pro appear here and play without a network. Downloads are saved in Music/Sonora.",
        )
        return
    }
    val downloading = remember(records) {
        records.filter { it.status == com.sonora.audio.data.CachedTrackInfo.STATUS_DOWNLOADING }
    }
    val downloadingTracks by produceState<Map<String, AudioTrack>>(emptyMap(), downloading) {
        value = withContext(Dispatchers.IO) {
            ui.resolve(downloading.map { it.trackId }).associateBy { it.id }
        }
    }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val haptic = rememberProHaptic()
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = So.Surface,
            titleContentColor = So.Text,
            textContentColor = So.Muted,
            title = { Text("Remove all downloads?") },
            text = { Text("Deletes ${done.size} downloaded song(s) (${formatBytes(totalBytes)}) from Music/Sonora.") },
            confirmButton = {
                TextButton(onClick = {
                    haptic(HapticFeedbackType.LongPress)
                    ui.cache.clearAll()
                    ui.onChanged()
                    confirmClear = false
                }) { Text("Clear all", color = So.Error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = So.Muted) }
            },
        )
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        item {
            GlassSectionCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                contentPadding = 12.dp,
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${done.size} downloaded • ${formatBytes(totalBytes)}",
                        color = So.Muted, modifier = Modifier.weight(1f),
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { confirmClear = true }) {
                        Text("Clear all", color = So.Error)
                    }
                }
            }
        }
        downloading.forEach { rec ->
            item(key = "dl_" + rec.trackId) {
                val track = downloadingTracks[rec.trackId]
                Text(
                    "Downloading ${track?.title ?: rec.trackId} — ${progress[rec.trackId] ?: rec.progress}%",
                    color = So.Muted,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        items(tracks, key = { it.id }) { track ->
            val rec = done.firstOrNull { it.trackId == track.id }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TrackRow(
                    track = track,
                    isFavorite = track.id in ui.favorites,
                    isCurrent = track.id == currentId,
                    isPlaying = playingNow && track.id == currentId,
                    isPending = track.id == pendingId,
                    onClick = { ui.onPlay(tracks, tracks.indexOf(track)) },
                    onOptions = { ui.onOptions(track) },
                    modifier = Modifier.weight(1f),
                )
                Text(
                    formatBytes(rec?.sizeBytes ?: 0L), color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                )
                IconButton(onClick = {
                    ui.cache.remove(track.id)
                    ui.onChanged()
                }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete download ${track.title}", tint = So.Muted)
                }
            }
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "0 B"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
}

/** Dominant artwork colour for detail headers (Palette), with a safe fallback. */
@Composable
fun rememberDominantColor(artworkUri: String?): androidx.compose.ui.graphics.Color {
    val artwork = rememberArtwork(artworkUri)
    var dominant by remember(artworkUri) { mutableStateOf(So.Elevated) }
    androidx.compose.runtime.LaunchedEffect(artwork) {
        val bmp = artwork
        if (bmp != null) {
            try {
                val palette = androidx.palette.graphics.Palette.from(bmp).generate()
                val swatch = palette.vibrantSwatch ?: palette.dominantSwatch
                if (swatch != null) dominant = androidx.compose.ui.graphics.Color(swatch.rgb)
            } catch (_: Throwable) { /* keep fallback */ }
        }
    }
    return dominant
}

/**
 * Album/playlist detail — v1.1.3 (item 17) restyled in the JioSaavn
 * app's presentation language (layout inspiration only, Sonora's own
 * design tokens): blurred artwork backdrop, large cover, title, a
 * meta line (count • source • formats), a prominent filled Play
 * button + Shuffle, then the song list.
 */
@Composable
fun AlbumDetailScreen(ui: SonoraUi, album: AlbumInfo, tracks: List<com.sonora.audio.data.AudioTrack>, onBack: () -> Unit) {
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    val dominant = rememberDominantColor(album.artworkUri)
    val backdrop = rememberArtwork(album.artworkUri)
    LazyColumn(Modifier.fillMaxSize().screenEnter()) {
        item {
            Box(Modifier.fillMaxWidth()) {
                // Blurred cover backdrop (falls back to the palette tint).
                if (backdrop != null) {
                    androidx.compose.foundation.Image(
                        bitmap = backdrop.asImageBitmap(),
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                            .blur(48.dp),
                    )
                    Box(
                        Modifier.matchParentSize().background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(So.Background.copy(alpha = 0.35f), So.Background),
                            ),
                        ),
                    )
                } else {
                    Box(
                        Modifier.matchParentSize().background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(dominant.copy(alpha = 0.55f), So.Background),
                            ),
                        ),
                    )
                }
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val haptic = rememberProHaptic()
                    Row(Modifier.fillMaxWidth()) {
                        GlassSurface(shape = CircleShape, strong = true) {
                            IconButton(
                                onClick = {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    onBack()
                                },
                                modifier = Modifier.size(44.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowBack,
                                    contentDescription = "Back", tint = So.Text,
                                )
                            }
                        }
                    }
                    ArtworkImage(album.artworkUri, 200.dp, 16.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(album.name, color = So.Text, style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(album.artist, color = So.Muted)
                    val formats = tracks.map { it.codecLabel }.distinct().joinToString(", ")
                    val shownCount = if (tracks.isNotEmpty()) tracks.size else album.trackCount
                    Text(
                        buildString {
                            if (album.year > 0) append("${album.year} • ")
                            append(
                                if (shownCount == 1) "1 song" else "$shownCount songs",
                            )
                            if (album.language.isNotBlank()) {
                                append(" • ${album.language}")
                            }
                            append(
                                " • " + SonoraLogic.sourceDisplayName(album.sourceType),
                            )
                            if (formats.isNotEmpty()) append(" • $formats")
                        },
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        androidx.compose.material3.Button(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    ui.onPlayContext(tracks, 0, album.name)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = So.Accent, contentColor = So.OnAccent,
                            ),
                        ) { Text("▶ Play All") }
                        OutlinedButton(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    val shuffled = tracks.shuffled()
                                    ui.onPlay(shuffled, 0)
                                }
                            },
                            border = BorderStroke(1.dp, So.GlassBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = So.SurfaceGlass,
                                contentColor = So.Text,
                            ),
                        ) { Text("Shuffle", color = So.Text) }
                    }
                }
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            TrackRow(
                track = track,
                isFavorite = track.id in ui.favorites,
                isCurrent = track.id == currentId,
                isPlaying = playingNow && track.id == currentId,
                isPending = track.id == pendingId,
                onClick = { ui.onPlayContext(tracks, index, album.name) },
                onOptions = { ui.onOptions(track) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

/** Artist detail: Palette-tinted header, Play All / Shuffle, tracklist. */
@Composable
fun ArtistDetailScreen(ui: SonoraUi, artist: ArtistInfo, tracks: List<com.sonora.audio.data.AudioTrack>, onBack: () -> Unit) {
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    val dominant = rememberDominantColor(artist.artworkUri)
    val haptic = rememberProHaptic()
    LazyColumn(Modifier.fillMaxSize().screenEnter()) {
        item {
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(dominant.copy(alpha = 0.55f), Color.Transparent),
                        ),
                    )
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth()) {
                    GlassSurface(shape = CircleShape, strong = true) {
                        IconButton(
                            onClick = {
                                haptic(HapticFeedbackType.TextHandleMove)
                                onBack()
                            },
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = So.Text)
                        }
                    }
                }
                ArtworkImage(artist.artworkUri, 140.dp, 70.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    artist.name, color = So.Text,
                    style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text("${tracks.size} track(s)", color = So.Muted)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.compose.material3.Button(
                        onClick = {
                            if (tracks.isNotEmpty()) {
                                haptic(HapticFeedbackType.TextHandleMove)
                                ui.onPlay(tracks, 0)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = So.Accent, contentColor = So.OnAccent,
                        ),
                    ) { Text("▶ Play All") }
                    OutlinedButton(
                        onClick = {
                            if (tracks.isNotEmpty()) {
                                haptic(HapticFeedbackType.TextHandleMove)
                                ui.onPlay(tracks.shuffled(), 0)
                            }
                        },
                        border = BorderStroke(1.dp, So.GlassBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = So.SurfaceGlass,
                            contentColor = So.Text,
                        ),
                    ) { Text("Shuffle", color = So.Text) }
                }
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            TrackRow(
                track = track,
                isFavorite = track.id in ui.favorites,
                isCurrent = track.id == currentId,
                isPlaying = playingNow && track.id == currentId,
                isPending = track.id == pendingId,
                onClick = { ui.onPlay(tracks, index) },
                onOptions = { ui.onOptions(track) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
fun PlaylistDetailScreen(ui: SonoraUi, playlist: PlaylistInfo, tracks: List<com.sonora.audio.data.AudioTrack>, onBack: () -> Unit) {
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()
    var renameOpen by rememberSaveable { mutableStateOf(false) }
    val coverUri = tracks.firstOrNull()?.artworkUri
    val dominant = rememberDominantColor(coverUri)
    val backdrop = rememberArtwork(coverUri)
    val haptic = rememberProHaptic()
    if (renameOpen) {
        RenamePlaylistDialog(
            ui = ui,
            playlistId = playlist.id,
            currentName = playlist.name,
            onDismiss = { renameOpen = false },
            onRenamed = { renameOpen = false },
        )
    }
    LazyColumn(Modifier.fillMaxSize().screenEnter()) {
        item {
            Box(Modifier.fillMaxWidth()) {
                if (backdrop != null) {
                    androidx.compose.foundation.Image(
                        bitmap = backdrop.asImageBitmap(),
                        contentDescription = null,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                            .blur(48.dp),
                    )
                    Box(
                        Modifier.matchParentSize().background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(So.Background.copy(alpha = 0.35f), So.Background),
                            ),
                        ),
                    )
                } else {
                    Box(
                        Modifier.matchParentSize().background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(dominant.copy(alpha = 0.55f), So.Background),
                            ),
                        ),
                    )
                }
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth()) {
                        GlassSurface(shape = CircleShape, strong = true) {
                            IconButton(
                                onClick = {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    onBack()
                                },
                                modifier = Modifier.size(44.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ArrowBack,
                                    contentDescription = "Back", tint = So.Text,
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        GlassSurface(shape = CircleShape, strong = true) {
                            IconButton(
                                onClick = { renameOpen = true },
                                modifier = Modifier.size(44.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = "Rename playlist", tint = So.Text,
                                )
                            }
                        }
                    }
                    ArtworkImage(coverUri, 200.dp, 16.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        playlist.name, color = So.Text,
                        style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val formats = tracks.map { it.codecLabel }.distinct().joinToString(", ")
                    Text(
                        "${tracks.size} track(s)" +
                            if (formats.isNotEmpty()) " • $formats" else "",
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        androidx.compose.material3.Button(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    ui.onPlay(tracks, 0)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = So.Accent, contentColor = So.OnAccent,
                            ),
                        ) { Text("▶ Play all") }
                        OutlinedButton(
                            onClick = {
                                if (tracks.isNotEmpty()) {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    ui.onPlay(tracks.shuffled(), 0)
                                }
                            },
                            border = BorderStroke(1.dp, So.GlassBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = So.SurfaceGlass,
                                contentColor = So.Text,
                            ),
                        ) { Text("Shuffle", color = So.Text) }
                    }
                }
            }
        }
        if (tracks.isEmpty()) {
            item {
                EmptyErrorState(
                    title = "Playlist is empty",
                    message = "Add tracks from any track's options menu (⋮ → Add to Playlist).",
                )
            }
        }
        itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.animateItem(),
            ) {
                TrackRow(
                    track = track,
                    isFavorite = track.id in ui.favorites,
                    isCurrent = track.id == currentId,
                    isPlaying = playingNow && track.id == currentId,
                    isPending = track.id == pendingId,
                    onClick = { ui.onPlay(tracks, index) },
                    onOptions = { ui.onOptions(track) },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = {
                    ui.store.removeFromPlaylist(playlist.id, track.id)
                    ui.onChanged()
                }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = "Remove ${track.title} from playlist", tint = So.Muted)
                }
            }
        }
    }
}
