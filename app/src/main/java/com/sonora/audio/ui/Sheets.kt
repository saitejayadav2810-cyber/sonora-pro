package com.sonora.audio.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.sonora.audio.data.AudioFormatInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.PlaylistInfo
import com.sonora.audio.data.SonoraLogic
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * v1.1.9: THE shared playlist-name field. One-line height, and the
 * placeholder can never wrap: Material3 does not constrain a
 * placeholder by singleLine, so at large font scales "New playlist
 * name" wrapped onto two lines and the field grew tall (the user's
 * screenshot defect). The placeholder here is single-line,
 * non-wrapping, ellipsised — and callers pass the short
 * "New playlist" / "Playlist name" forms.
 */
@Composable
fun PlaylistNameField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                placeholder, maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis, color = So.Muted,
            )
        },
        singleLine = true,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = So.Accent,
            unfocusedBorderColor = So.Border,
            cursorColor = So.Accent,
            focusedTextColor = So.Text,
            unfocusedTextColor = So.Text,
        ),
        modifier = modifier,
    )
}

/**
 * v1.1.9: THE shared create-playlist row (field + Create), used by
 * the Add-to-Playlist popup and by [CreatePlaylistDialog], so the
 * create UI is identical everywhere. The submit lock makes a
 * double-tap on Create create exactly ONE playlist (AUDIT P2-2).
 */
@Composable
fun CreatePlaylistRow(
    onCreate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        PlaylistNameField(
            value = name,
            onValueChange = { name = it },
            placeholder = "New playlist",
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.padding(horizontal = 4.dp))
        androidx.compose.material3.Button(
            onClick = {
                val trimmed = name.trim()
                if (trimmed.isNotBlank() && !submitted) {
                    submitted = true
                    onCreate(trimmed)
                }
            },
            enabled = name.isNotBlank() && !submitted,
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                containerColor = So.Accent, contentColor = So.OnAccent,
            ),
        ) { Text("Create") }
    }
}

/**
 * v1.1.9: THE shared create-playlist dialog — one component for
 * every creation entry point (Home ＋ New, Library, and — via
 * [CreatePlaylistRow] — inside Add-to-Playlist), in the Add-to-
 * Playlist popup's themed language: So.Surface card, 24 dp radius,
 * titleLarge header, So.Accent Create, So.Muted Cancel. It replaces
 * the stock AlertDialog whose buttons rendered in Material-default
 * GREEN under the user's amber accent.
 */
@Composable
fun CreatePlaylistDialog(
    ui: SonoraUi,
    onDismiss: () -> Unit,
    onCreated: (Long, String) -> Unit,
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            strong = true,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    "New playlist", color = So.Text,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
                Spacer(Modifier.height(16.dp))
                CreatePlaylistRow(
                    onCreate = { name ->
                        val id = ui.store.createPlaylist(name)
                        ui.onChanged()
                        onCreated(id, name)
                    },
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = So.Muted) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetContainer(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = So.Surface.copy(alpha = 0.96f),
        contentColor = So.Text,
    ) {
        Column(Modifier.padding(bottom = 24.dp)) { content() }
    }
}

@Composable
private fun SheetItem(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    val haptic = rememberProHaptic()
    Row(
        Modifier.fillMaxWidth()
            .clickable {
                haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        icon()
        Text(label, color = So.Text)
    }
}

/** Track Options sheet: every action wired to real behaviour. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackOptionsSheet(
    ui: SonoraUi,
    track: AudioTrack,
    onDismiss: () -> Unit,
    onShowAudioInfo: (AudioTrack) -> Unit,
) {
    val context = LocalContext.current
    var showPlaylists by rememberSaveable { mutableStateOf(false) }
    val isFavorite = track.id in ui.favorites

    if (showPlaylists) {
        AddToPlaylistDialog(
            ui = ui,
            track = track,
            // Completing an add/create closes dialog + sheet (the
            // user's task is done); backing out of the dialog —
            // system Back or Cancel — closes ONLY the dialog and
            // returns to this sheet (v1.1.4: one level per press;
            // v1.1.3 closed both at once via the single callback).
            onDone = { showPlaylists = false; onDismiss() },
            onBack = { showPlaylists = false },
        )
        return
    }

    SheetContainer(onDismiss = onDismiss) {
        Text(
            track.title, color = So.Text,
            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Text(
            track.artist, color = So.Muted,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        SheetItem("Play next", { Icon(SkipNextIcon, contentDescription = null, tint = So.Muted) }) {
            ui.controller.playNext(track)
            onDismiss()
        }
        SheetItem("Add to queue", { Icon(Icons.Filled.Add, contentDescription = null, tint = So.Muted) }) {
            ui.controller.addToQueue(track)
            onDismiss()
        }
        SheetItem("Add to playlist", { Icon(Icons.Filled.List, contentDescription = null, tint = So.Muted) }) {
            showPlaylists = true
        }
        // Save offline (Phase 7) — only where the source allows downloads.
        if (com.sonora.audio.data.DspLogic.cacheAllowed(track)) {
            val cacheProgress by ui.cache.progress.collectAsState()
            var cachedState by remember(track.id) { mutableStateOf(false) }
            LaunchedEffect(track.id) {
                cachedState = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    ui.cache.isCached(track.id)
                }
            }
            var wifiBlocked by remember(track.id) { mutableStateOf(false) }
            val pct = cacheProgress[track.id]
            when {
                cachedState -> SheetItem(
                    "Saved offline — remove download",
                    { Icon(DownloadIcon, contentDescription = null, tint = So.Accent) },
                ) {
                    ui.cache.remove(track.id)
                    cachedState = false
                    ui.onChanged()
                    onDismiss()
                }
                pct != null -> SheetItem(
                    "Downloading… $pct% — tap to cancel",
                    { Icon(DownloadIcon, contentDescription = null, tint = So.Muted) },
                ) {
                    ui.cache.cancel(track.id)
                    onDismiss()
                }
                else -> SheetItem(
                    if (wifiBlocked) "Waiting for Wi-Fi" else "Save offline",
                    { Icon(DownloadIcon, contentDescription = null, tint = So.Muted) },
                ) {
                    val result = ui.cache.enqueue(track)
                    wifiBlocked =
                        result == com.sonora.audio.data.CacheManager.EnqueueResult.WIFI_BLOCKED
                    ui.onChanged()
                    if (!wifiBlocked) onDismiss()
                }
            }
        }
        SheetItem(
            if (isFavorite) "Remove from favorites" else "Add to favorites",
            {
                Icon(
                    if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = null, tint = if (isFavorite) So.Accent else So.Muted,
                )
            },
        ) {
            ui.store.setFavorite(track, !isFavorite)
            ui.onChanged()
            onDismiss()
        }
        SheetItem("Go to album", { Icon(AlbumIcon, contentDescription = null, tint = So.Muted) }) {
            val albums = SonoraLogic.groupLocal(ui.localTracks).first
            albums.firstOrNull { it.name.equals(track.album, ignoreCase = true) }?.let { ui.onAlbum(it) }
            onDismiss()
        }
        SheetItem("Go to artist", { Icon(MusicNoteIcon, contentDescription = null, tint = So.Muted) }) {
            val artists = SonoraLogic.groupLocal(ui.localTracks).second
            artists.firstOrNull { it.name.equals(track.artist, ignoreCase = true) }?.let { ui.onArtist(it) }
            onDismiss()
        }
        SheetItem("Audio & metadata info", {
            Icon(Icons.Filled.Info, contentDescription = null, tint = So.Muted)
        }) {
            onShowAudioInfo(track)
            onDismiss()
        }
        SheetItem("Share", { Icon(Icons.Filled.Share, contentDescription = null, tint = So.Muted) }) {
            val shareText = "${track.title} — ${track.artist}" +
                if (track.sourceType != com.sonora.audio.data.SourceTypes.LOCAL) "\n${track.mediaUri}" else ""
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            context.startActivity(Intent.createChooser(intent, "Share track"))
            onDismiss()
        }
    }
}

/**
 * v1.1.9: THE shared rename-playlist dialog — same component
 * family and themed language as [CreatePlaylistDialog] (So.Surface
 * card, 24 dp radius, titleLarge header, the shared single-line
 * PlaylistNameField prefilled with the current name, So.Accent
 * Save, So.Muted Cancel, submit-locked). Renaming updates the one
 * store record, so Home, Library and the popup show the new name
 * on the next version bump.
 */
@Composable
fun RenamePlaylistDialog(
    ui: SonoraUi,
    playlistId: Long,
    currentName: String,
    onDismiss: () -> Unit,
    onRenamed: (String) -> Unit,
) {
    var name by rememberSaveable(playlistId) { mutableStateOf(currentName) }
    var submitted by remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            strong = true,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(
                    "Rename playlist", color = So.Text,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
                Spacer(Modifier.height(16.dp))
                PlaylistNameField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = "Playlist name",
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = So.Muted) }
                    Spacer(Modifier.padding(horizontal = 4.dp))
                    androidx.compose.material3.Button(
                        onClick = {
                            val trimmed = name.trim()
                            if (trimmed.isNotBlank() && !submitted) {
                                submitted = true
                                ui.store.renamePlaylist(playlistId, trimmed)
                                ui.onChanged()
                                onRenamed(trimmed)
                            }
                        },
                        enabled = name.isNotBlank() && !submitted,
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = So.Accent, contentColor = So.OnAccent,
                        ),
                    ) { Text("Save") }
                }
            }
        }
    }
}

@Composable
fun AddToPlaylistDialog(
    ui: SonoraUi,
    track: AudioTrack,
    onDone: () -> Unit,
    onBack: () -> Unit = onDone,
) {
    var playlistsVersion by remember { mutableIntStateOf(0) }
    val playlists by produceState<List<PlaylistInfo>>(emptyList(), playlistsVersion) {
        value = withContext(Dispatchers.IO) { ui.store.playlists() }
    }
    var addedTo by remember { mutableStateOf<String?>(null) }
    var submitted by remember { mutableStateOf(false) }
    val haptic = rememberProHaptic()
    androidx.compose.runtime.LaunchedEffect(addedTo) {
        if (addedTo != null) {
            kotlinx.coroutines.delay(900)
            onDone()
        }
    }
    fun addTo(playlistId: Long, name: String) {
        if (submitted) return
        submitted = true
        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        ui.store.addToPlaylist(playlistId, track)
        ui.onChanged()
        addedTo = name
    }
    val covers by produceState<Map<Long, String?>>(emptyMap(), playlists) {
        value = withContext(Dispatchers.IO) {
            playlists.associate { playlist ->
                playlist.id to ui.resolve(ui.store.playlistTrackIds(playlist.id))
                    .firstOrNull()?.artworkUri
            }
        }
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onBack) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            strong = true,
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                val done = addedTo
                if (done != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(So.Accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Check, contentDescription = null,
                                tint = So.OnAccent, modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Column {
                            Text(
                                "Added to $done", color = So.Text,
                                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                track.title, color = So.Muted,
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    return@Column
                }
                Text(
                    "Add to playlist", color = So.Text,
                    style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
                Text(
                    "${track.title} • ${track.artist}", color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(16.dp))
                CreatePlaylistRow(
                    onCreate = { name ->
                        if (!submitted) {
                            submitted = true
                            haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            val id = ui.store.createPlaylistWithTracks(name, listOf(track))
                            ui.onChanged()
                            playlistsVersion++
                            if (id > 0) addedTo = name
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(So.GlassBorder))
                if (playlists.isEmpty()) {
                    Text(
                        "No playlists yet — create your first one above.",
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(playlists, key = { it.id }) { playlist ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { addTo(playlist.id, playlist.name) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ArtworkImage(covers[playlist.id], 48.dp, 8.dp)
                                Spacer(Modifier.padding(horizontal = 6.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        playlist.name, color = So.Text,
                                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (playlist.trackCount == 1) "1 song" else "${playlist.trackCount} songs",
                                        color = So.Muted,
                                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Icon(
                                    Icons.Filled.Add, contentDescription = "Add to ${playlist.name}",
                                    tint = So.Accent, modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onBack) { Text("Cancel", color = So.Muted) }
                }
            }
        }
    }
}

/** Queue sheet: current pinned first, reorder with up/down, remove, clear, save as playlist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(ui: SonoraUi, onDismiss: () -> Unit) {
    val controller = ui.controller
    val queue by controller.queue.collectAsState()
    val currentIndex by controller.currentIndex.collectAsState()
    val isPlayingNow by controller.isPlaying.collectAsState()
    // v1.1.17: a queue tap arms the controller's pending start —
    // the tapped row shows the same spinner as list rows until
    // its sound lands.
    val pendingId by controller.pendingTrackId.collectAsState()
    var saveName by rememberSaveable { mutableStateOf("") }
    var saving by rememberSaveable { mutableStateOf(false) }
    // v1.1.3: long-press drag reorder state (drag the ≡ handle).
    var dragIndex by remember { mutableStateOf(-1) }
    var dragDy by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var rowHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    SheetContainer(onDismiss = onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Queue (${queue.size})", color = So.Text,
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { controller.clearQueue() }) { Text("Clear queue", color = So.Error) }
        }
        // v1.1.31: playing-from context and queue source labels.
        // Sleep timer / playback speed UI excluded by user order.
        val contextLabel by controller.contextLabel.collectAsState()
        val manualBlockEnd by controller.manualBlockEnd.collectAsState()
        if (contextLabel.isNotBlank()) {
            Text(
                "Playing from $contextLabel", color = So.Muted,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        // v1.1.34: loop order incl. wrap — next songs in true
        // play order, wrapping back to the loop-start song.
        val loopContext by controller.loopContext.collectAsState()
        val loopStartIndex by controller.loopStartIndex.collectAsState()
        if (loopContext && queue.size > 1 && currentIndex in queue.indices) {
            val upcoming = com.sonora.audio.data.SonoraLogic.upcomingLoopIndices(
                currentIndex, queue.size, loopStartIndex, count = 3,
            ).mapNotNull { queue.getOrNull(it)?.title }
            if (upcoming.isNotEmpty()) {
                Text(
                    "Up next: " + upcoming.joinToString(" → ") +
                        " (loops)",
                    color = So.Muted,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (manualBlockEnd > currentIndex + 1) {
            Text(
                "Next in queue: ${manualBlockEnd - currentIndex - 1} song(s) play before the rest",
                color = So.Accent,
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        if (queue.isEmpty()) {
            Text(
                "The queue is empty. Play any track and it will appear here.",
                color = So.Muted, modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(Modifier.height(360.dp)) {
                itemsIndexed(queue, key = { index, _ -> SonoraLogic.queueItemKey(queue, index) }) { index, track ->
                    val isDragged = index == dragIndex
                    Row(
                        Modifier.fillMaxWidth()
                            .animateItem()
                            .then(
                                if (isDragged) {
                                    // v1.1.4: the dragged row visibly
                                    // LIFTS — shadow + slight scale —
                                    // while it floats over the others.
                                    Modifier
                                        .zIndex(1f)
                                        .offset { androidx.compose.ui.unit.IntOffset(0, dragDy.roundToInt()) }
                                        .shadow(
                                            10.dp,
                                            androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
                                        )
                                        .background(So.Elevated)
                                        .graphicsLayer {
                                            scaleX = 1.02f
                                            scaleY = 1.02f
                                        }
                                } else Modifier,
                            )
                            .onSizeChanged { rowHeightPx = it.height }
                            .clickable { controller.playAt(index) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Drag handle: long-press and drag to reorder.
                        // The move lands on release via the same
                        // moveItem path as the up/down buttons, so the
                        // ExoPlayer timeline and the persisted queue
                        // follow; playback is never interrupted.
                        androidx.compose.foundation.layout.Box(
                            Modifier
                                .size(48.dp)
                                .pointerInput(index) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            dragIndex = index
                                            dragDy = 0f
                                        },
                                        onDragEnd = {
                                            val from = dragIndex
                                            if (from >= 0) {
                                                val target = SonoraLogic.dragTargetIndex(
                                                    from, dragDy, rowHeightPx, queue.size,
                                                )
                                                dragIndex = -1
                                                dragDy = 0f
                                                if (target != from) controller.moveItem(from, target)
                                            }
                                        },
                                        onDragCancel = {
                                            dragIndex = -1
                                            dragDy = 0f
                                        },
                                    ) { _, dragAmount -> dragDy += dragAmount.y }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DragHandleIcon, contentDescription = "Drag to reorder ${track.title}", tint = So.Muted, modifier = Modifier.size(20.dp))
                        }
                        ArtworkImage(track.artworkUri, 40.dp)
                        // v1.1.4: the playing row carries the
                        // animated equalizer bars, not a text glyph.
                        // v1.1.17: a pending start on this row shows
                        // the spinner INSTEAD (it wins, as in
                        // TrackRow) until the sound lands.
                        if (track.id == pendingId) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.padding(start = 8.dp).size(16.dp),
                                color = So.Accent,
                                strokeWidth = 2.dp,
                            )
                        } else if (index == currentIndex) {
                            PlayingIndicator(
                                playing = isPlayingNow,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text(
                                track.title,
                                color = if (index == currentIndex) So.Accent else So.Text,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(track.artist, color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                        }
                        val rowHaptic = rememberProHaptic()
                        IconButton(
                            onClick = {
                                rowHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                controller.moveItem(index, index - 1)
                            },
                            enabled = index > 0,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowUp,
                                contentDescription = "Move ${track.title} up",
                                tint = if (index > 0) So.Muted else So.Muted.copy(alpha = 0.35f),
                            )
                        }
                        IconButton(
                            onClick = {
                                rowHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                controller.moveItem(index, index + 1)
                            },
                            enabled = index < queue.lastIndex,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Move ${track.title} down",
                                tint = if (index < queue.lastIndex) So.Muted else So.Muted.copy(alpha = 0.35f),
                            )
                        }
                        IconButton(
                            onClick = {
                                rowHaptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                controller.removeAt(index)
                            },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove ${track.title} from queue", tint = So.Muted)
                        }
                    }
                }
            }
            if (saving) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlaylistNameField(
                        value = saveName,
                        onValueChange = { saveName = it },
                        placeholder = "Playlist name",
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        if (saveName.isNotBlank()) {
                            ui.store.createPlaylistWithTracks(saveName.trim(), queue)
                            ui.onChanged()
                            saving = false
                            onDismiss()
                        }
                    }) { Text("Save", color = So.Accent) }
                }
            } else {
                TextButton(
                    onClick = { saving = true },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text("Save queue as playlist", color = So.Accent) }
            }
        }
    }
}

@Composable
fun AudioInfoDialog(track: AudioTrack, info: AudioFormatInfo, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val isUrl = info.pathOrUrl.startsWith("http://") || info.pathOrUrl.startsWith("https://")
    val rows = buildList {
        add("Codec" to info.codec)
        info.mimeType?.takeIf { it.isNotBlank() }?.let { add("Container" to it) }
        if (info.sampleRateHz > 0) add("Sample rate" to "${info.sampleRateHz} Hz")
        if (info.bitDepth > 0) add("Bit depth" to "${info.bitDepth}-bit")
        if (info.bitrateKbps > 0) add("Bitrate" to "${info.bitrateKbps} kbps")
        if (info.channels > 0) add("Channels" to info.channels.toString())
        add("Duration" to SonoraLogic.formatDuration(info.durationMs))
        add("Source" to SonoraLogic.sourceDisplayName(track.sourceType))
        add((if (isUrl) "Stream URL" else "Path") to SonoraLogic.shortenUrl(info.pathOrUrl))
        info.replayGain?.let { rg ->
            rg.trackGainDb?.let { add("ReplayGain (track)" to "%.2f dB".format(it)) }
            rg.albumGainDb?.let { add("ReplayGain (album)" to "%.2f dB".format(it)) }
            rg.trackPeak?.let { add("ReplayGain peak" to "%.4f".format(it)) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = So.Surface,
        titleContentColor = So.Text,
        textContentColor = So.Text,
        title = { Text("Audio info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(track.title, color = So.Text, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                Box(Modifier.fillMaxWidth().height(1.dp).background(So.GlassBorder))
                rows.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth()) {
                        Text(label, color = So.Muted, modifier = Modifier.weight(0.40f),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(value, color = So.Text, modifier = Modifier.weight(0.60f),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                SonoraLogic.displayAttribution(info.attribution)?.let { attribution ->
                    Text(
                        attribution,
                        color = So.Muted,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = So.Accent) }
        },
        dismissButton = {
            if (isUrl) {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(info.pathOrUrl))
                    android.widget.Toast.makeText(context, "Stream URL copied", android.widget.Toast.LENGTH_SHORT).show()
                }) {
                    Text("Copy URL", color = So.Accent)
                }
            }
        },
    )
}
