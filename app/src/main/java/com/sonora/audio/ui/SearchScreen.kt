package com.sonora.audio.ui

import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import com.sonora.audio.remote.MusicRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified search (Phase 5): 400ms debounce, source chips
 * All / Saavn / Local / Archive / Audius / Jamendo.
 * The Jamendo chip is disabled with a note while no API key is
 * configured. Local results are instant; remote sources merge in
 * without blocking them.
 *
 * v1.1.3 — "Sticky Tabs" results layout (user-picked Variation 1):
 * below the source chips, a category tab row
 * (Songs / Albums / Artists / Playlists) stays pinned while the
 * results area below shows ONLY the selected category, full list.
 * Default category is Songs. Playlists are split out of the album
 * cards by key prefix (see [SonoraLogic.splitAlbumsPlaylists]).
 */
/**
 * v1.1.12 (BUG 2): Search's result DATA, owned by MainActivity —
 * same retention discipline as Home's feeds. The debounced effect
 * records the "<query>|<chip>" stamp it last served; a tab return
 * with the same query/chip finds the results here and refetches
 * nothing.
 */
class SearchFeedState {
    val remoteResults = mutableStateOf<MusicRepository.UnifiedResults?>(null)
    var servedStamp: String? = null
}

@Composable
fun SearchScreen(ui: SonoraUi, feeds: SearchFeedState, resetToken: Int = 0) {
    @Suppress("UNUSED_VARIABLE") val navResetToken = resetToken
    var query by rememberSaveable { mutableStateOf("") }
    var chip by rememberSaveable { mutableStateOf("ALL") }
    var category by rememberSaveable { mutableStateOf("Songs") }
    var remoteResults by feeds.remoteResults
    var searching by remember { mutableStateOf(false) }
    var recentSearches by remember { mutableStateOf<List<String>>(emptyList()) }
    var searchesVersion by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val haptic = rememberProHaptic()
    val animationsOn = rememberAnimationsEnabled()
    LaunchedEffect(ui.version, searchesVersion) {
        recentSearches = withContext(Dispatchers.IO) { ui.store.recentSearches() }
    }

    val jamendoReady = ui.repository.jamendo.isConfigured()

    var searchGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, chip) {
        val stamp = "$query|$chip"
        if (feeds.servedStamp == stamp && feeds.remoteResults.value != null) {
            searching = false
            return@LaunchedEffect
        }
        val generation = ++searchGeneration
        remoteResults = null
        if (query.isBlank()) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(400)
        val results = when {
            chip == "ALL" -> ui.repository.searchAll(query)
            chip == SourceTypes.LOCAL -> null
            else -> ui.repository.searchSourceFull(chip, query)
        }
        if (generation != searchGeneration) return@LaunchedEffect
        remoteResults = results
        feeds.servedStamp = stamp
        searching = false
        withContext(Dispatchers.IO) { ui.store.recordSearch(query) }
        searchesVersion++
    }

    val localGroups = remember(query, ui.localTracks) {
        if (query.isBlank()) null else SonoraLogic.searchLocal(query, ui.localTracks)
    }

    val tracks: List<AudioTrack> = when {
        query.isBlank() -> emptyList()
        chip == "ALL" -> remoteResults?.tracks ?: (localGroups?.tracks ?: emptyList())
        chip == SourceTypes.LOCAL -> localGroups?.tracks ?: emptyList()
        else -> remoteResults?.tracks ?: emptyList()
    }
    val albumCards: List<AlbumInfo> = when {
        query.isBlank() -> emptyList()
        chip == "ALL" -> remoteResults?.albums ?: (localGroups?.albums ?: emptyList())
        chip == SourceTypes.LOCAL -> localGroups?.albums ?: emptyList()
        else -> remoteResults?.albums ?: emptyList()
    }
    val artists: List<ArtistInfo> = when {
        query.isBlank() -> emptyList()
        chip == "ALL" -> remoteResults?.artists ?: (localGroups?.artists ?: emptyList())
        chip == SourceTypes.LOCAL -> localGroups?.artists ?: emptyList()
        else -> remoteResults?.artists ?: emptyList()
    }
    val (albums, playlists) = remember(albumCards) { SonoraLogic.splitAlbumsPlaylists(albumCards) }
    val (currentId, playingNow) = ui.playingState()
    val pendingId = ui.pendingState()

    Column(Modifier.fillMaxSize()) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(So.CardCorner),
            strong = true,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "Search songs, albums, artists",
                        color = So.Muted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search", tint = So.Accent) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Clear search", tint = So.Muted)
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
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val chips = listOf(
                "ALL" to "All", SourceTypes.SAAVN to "Online", SourceTypes.LOCAL to "Local",
                SourceTypes.ARCHIVE to "Archive",
                SourceTypes.AUDIUS to "Audius", SourceTypes.JAMENDO to "Jamendo",
            )
            items(chips, key = { it.first }) { (value, label) ->
                val enabled = value != SourceTypes.JAMENDO || jamendoReady
                val selected = chip == value
                FilterChip(
                    selected = selected,
                    enabled = enabled,
                    onClick = {
                        haptic(HapticFeedbackType.TextHandleMove)
                        chip = value
                    },
                    label = { Text(if (value == SourceTypes.JAMENDO && !jamendoReady) "Jamendo (no key)" else label) },
                    shape = RoundedCornerShape(50),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = enabled,
                        selected = selected,
                        borderColor = So.GlassBorder,
                        selectedBorderColor = So.Accent,
                    ),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = So.SurfaceGlass,
                        labelColor = So.Text,
                        selectedContainerColor = So.Accent,
                        selectedLabelColor = So.OnAccent,
                        disabledContainerColor = So.SurfaceGlass.copy(alpha = 0.4f),
                        disabledLabelColor = So.Muted,
                    ),
                )
            }
        }

        val statusText = remoteResults?.sourceStatus?.values
            ?.filter { it.isNotBlank() }?.joinToString("  •  ")
        if (!statusText.isNullOrBlank() && query.isNotBlank()) {
            Text(
                statusText,
                color = So.Muted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (query.isBlank()) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (So.showRecentSearches && recentSearches.isNotEmpty()) {
                    item { SectionHeader("Recent searches") }
                    items(recentSearches, key = { it }) { recent ->
                        GlassSurface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clickable {
                                    haptic(HapticFeedbackType.TextHandleMove)
                                    query = recent
                                },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Search, contentDescription = null, tint = So.Muted)
                                Spacer(Modifier.padding(horizontal = 6.dp))
                                Text(recent, color = So.Text, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    item {
                        Text(
                            "Clear recent searches",
                            color = So.Accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable {
                                scope.launch {
                                    withContext(Dispatchers.IO) { ui.store.clearSearchHistory() }
                                    recentSearches = emptyList()
                                }
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
                item { SectionHeader("Browse genres") }
                val genres = listOf("Classical", "Jazz", "Rock", "Piano", "Electronic", "Folk", "Blues", "Ambient")
                items(genres.chunked(2), key = { it.joinToString("|") }) { pair ->
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { genre ->
                            GlassSectionCard(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(58.dp)
                                    .clickable {
                                        haptic(HapticFeedbackType.TextHandleMove)
                                        query = genre
                                    },
                                contentPadding = 16.dp,
                            ) {
                                Text(
                                    genre,
                                    color = So.Text,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
            return@Column
        }

        val categories = listOf(
            "Songs" to tracks.size,
            "Albums" to albums.size,
            "Artists" to artists.size,
            "Playlists" to playlists.size,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(categories, key = { it.first }) { (name, count) ->
                val selected = category == name
                FilterChip(
                    selected = selected,
                    onClick = {
                        haptic(HapticFeedbackType.TextHandleMove)
                        category = name
                    },
                    label = { Text(if (count > 0) "$name ($count)" else name) },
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
        }

        val categoryEmpty = when (category) {
            "Albums" -> albums.isEmpty()
            "Artists" -> artists.isEmpty()
            "Playlists" -> playlists.isEmpty()
            else -> tracks.isEmpty()
        }
        if (searching && categoryEmpty) {
            ShimmerList(4)
            return@Column
        }
        if (categoryEmpty) {
            EmptyErrorState(
                title = "No ${category.lowercase()} found",
                message = when (category) {
                    "Songs" -> "Nothing matched \"$query\" in the enabled sources. " +
                        (statusText?.let { "Sources: $it." } ?: "Try a different search.")
                    "Playlists" -> "No playlists matched \"$query\". Playlists come from Online, Audius and the Internet Archive."
                    else -> "No ${category.lowercase()} matched \"$query\" in the enabled sources."
                },
            )
            return@Column
        }

        androidx.compose.animation.AnimatedContent(
            targetState = category,
            transitionSpec = {
                if (animationsOn) {
                    androidx.compose.animation.fadeIn(
                        androidx.compose.animation.core.tween(180),
                    ) togetherWith androidx.compose.animation.fadeOut(
                        androidx.compose.animation.core.tween(120),
                    )
                } else {
                    androidx.compose.animation.EnterTransition.None togetherWith
                        androidx.compose.animation.ExitTransition.None
                }
            },
            label = "searchCategory",
        ) { shownCategory ->
            when (shownCategory) {
                "Albums", "Playlists" -> {
                    val cards = if (shownCategory == "Albums") albums else playlists
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(cards, key = { it.key }) { album ->
                            GlassSurface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                    .clickable {
                                        haptic(HapticFeedbackType.TextHandleMove)
                                        ui.onAlbum(album)
                                    }
                                    .animateItem(),
                                shape = RoundedCornerShape(So.CardCorner),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ArtworkImage(album.artworkUri, 48.dp, corner = 10.dp)
                                    Spacer(Modifier.padding(horizontal = 6.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(album.name, color = So.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            album.artist + " • " + SonoraLogic.sourceDisplayName(album.sourceType),
                                            color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
                "Artists" -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(artists, key = { it.key }) { artist ->
                            GlassSurface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                    .clickable {
                                        haptic(HapticFeedbackType.TextHandleMove)
                                        ui.onArtist(artist)
                                    }
                                    .animateItem(),
                                shape = RoundedCornerShape(So.CardCorner),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ArtworkImage(artist.artworkUri, 48.dp, 24.dp)
                                    Spacer(Modifier.padding(horizontal = 6.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(artist.name, color = So.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${artist.trackCount} track(s) • " + SonoraLogic.sourceDisplayName(artist.sourceType),
                                            color = So.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
                else -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(tracks, key = { it.id }) { track ->
                            TrackRow(
                                track = track,
                                isCurrent = track.id == currentId,
                                isPlaying = playingNow && track.id == currentId,
                                isPending = track.id == pendingId,
                                isFavorite = track.id in ui.favorites,
                                onClick = { ui.onSearchPlay(track, query) },
                                onOptions = { ui.onOptions(track) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }
}
