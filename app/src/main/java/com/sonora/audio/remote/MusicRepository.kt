package com.sonora.audio.remote

import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Unified repository (Phase 5): merges all enabled sources
 * concurrently. Each source runs under supervisorScope with cancellation
 * preservation and an overall timeout, so one slow or dead source
 * never blocks or fails the others.
 */
class MusicRepository(
    val local: LocalSource,
    val archive: ArchiveSource,
    val jamendo: JamendoSource,
    val audius: AudiusSource,
    val saavn: SaavnSource,
    private val settings: SettingsStore,
) {
    data class UnifiedResults(
        val tracks: List<AudioTrack>,
        val albums: List<AlbumInfo>,
        val artists: List<ArtistInfo>,
        val perSourceTracks: Map<String, List<AudioTrack>>,
        val sourceStatus: Map<String, String> = emptyMap(),
    )

    private val streamFetchedAt =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val movieGroupSongs =
        java.util.concurrent.ConcurrentHashMap<String, List<AudioTrack>>()
    @Volatile private var movieCacheLanguageKey: String? = null

    private companion object {
        const val MAX_STREAM_STAMP_ENTRIES = 600
        const val MOVIES_DETAIL_CONCURRENCY = 6
    }

    private suspend inline fun <T> runCancellableCatching(
        crossinline block: suspend () -> T,
    ): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private val suggestionLanguage: SonoraLogic.SuggestionLanguage
        get() = SonoraLogic.suggestionLanguage(settings.suggestionLanguageKey)

    /** Records "now" as the fetch time of every Saavn track in [tracks], bounded against unbounded growth. */
    private fun stampStreamUrls(tracks: List<AudioTrack>): List<AudioTrack> {
        val now = System.currentTimeMillis()
        if (streamFetchedAt.size > MAX_STREAM_STAMP_ENTRIES) {
            val cutoff = now - SonoraLogic.STREAM_URL_FRESH_MS
            streamFetchedAt.entries.removeIf { it.value < cutoff }
            if (streamFetchedAt.size > MAX_STREAM_STAMP_ENTRIES) streamFetchedAt.clear()
        }
        for (t in tracks) {
            if (t.sourceType == SourceTypes.SAAVN) streamFetchedAt[t.id] = now
        }
        return tracks
    }

    fun isStreamUrlFresh(track: AudioTrack): Boolean {
        if (track.sourceType != SourceTypes.SAAVN) return true
        return SonoraLogic.streamUrlFresh(
            streamFetchedAt[track.id] ?: 0L,
            System.currentTimeMillis(),
        )
    }

    private fun isSourceEnabled(sourceType: String): Boolean {
        if (settings.offlineOnly && sourceType != SourceTypes.LOCAL) return false
        return when (sourceType) {
            SourceTypes.SAAVN -> settings.sourceSaavn
            SourceTypes.LOCAL -> settings.sourceLocal
            SourceTypes.ARCHIVE -> settings.sourceArchive
            SourceTypes.AUDIUS -> settings.sourceAudius
            SourceTypes.JAMENDO -> settings.sourceJamendo && jamendo.isConfigured()
            else -> false
        }
    }

    private fun enabledSources(): List<MusicSource> {
        val out = ArrayList<MusicSource>()
        if (settings.offlineOnly) {
            if (settings.sourceLocal) out += local
            return out
        }
        if (settings.sourceSaavn) out += saavn
        if (settings.sourceLocal) out += local
        if (settings.sourceArchive) out += archive
        if (settings.sourceAudius) out += audius
        if (settings.sourceJamendo && jamendo.isConfigured()) out += jamendo
        return out
    }

    /** Status line for one source after a search (UI display). */
    fun statusOf(sourceType: String, count: Int): String {
        val src: MusicSource = when (sourceType) {
            SourceTypes.SAAVN -> saavn
            SourceTypes.LOCAL -> local
            SourceTypes.ARCHIVE -> archive
            SourceTypes.AUDIUS -> audius
            SourceTypes.JAMENDO -> jamendo
            else -> return ""
        }
        return statusFor(src, count)
    }

    private fun statusFor(src: MusicSource, count: Int): String {
        val name = SonoraLogic.sourceDisplayName(src.sourceType)
        val err = src.lastSearchError
        return when {
            err != null && count == 0 -> "$name: connection failed"
            count == 0 -> "$name: no results"
            else -> "$name: $count"
        }
    }

    private fun deriveJamendoAlbumsArtists(
        list: List<AudioTrack>,
    ): Pair<List<AlbumInfo>, List<ArtistInfo>> {
        val albums = list.groupBy { it.album.lowercase() + "|" + it.artist.lowercase() }
            .values.map { group ->
                val first = group.first()
                AlbumInfo(
                    key = "jamendo_album_" + first.album.lowercase(),
                    name = first.album,
                    artist = first.artist,
                    artworkUri = first.artworkUri,
                    trackCount = group.size,
                    sourceType = SourceTypes.JAMENDO,
                )
            }
        val artists = list.groupBy { it.artist.lowercase() }
            .values.map { group ->
                val first = group.first()
                ArtistInfo(
                    key = "jamendo_artist_" + first.artist.lowercase(),
                    name = first.artist,
                    artworkUri = first.artworkUri,
                    trackCount = group.size,
                    sourceType = SourceTypes.JAMENDO,
                )
            }
        return albums to artists
    }

    suspend fun searchAll(query: String): UnifiedResults = withContext(Dispatchers.IO) {
        supervisorScope {
            val sources = enabledSources()
            val trackJobs = sources.map { src ->
                src to async {
                    runCancellableCatching {
                        withTimeoutOrNull(90_000) { src.search(query) } ?: emptyList()
                    }.getOrDefault(emptyList())
                }
            }
            val audiusAlbums = async {
                if (audius in sources) runCancellableCatching {
                    withTimeoutOrNull(25_000) { audius.getAlbums(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val audiusArtists = async {
                if (audius in sources) runCancellableCatching {
                    withTimeoutOrNull(25_000) { audius.getArtists(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val archivePlaylists = async {
                if (archive in sources) runCancellableCatching {
                    withTimeoutOrNull(40_000) { archive.playlists(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val saavnAlbums = async {
                if (saavn in sources) runCancellableCatching {
                    withTimeoutOrNull(25_000) { saavn.getAlbums(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val saavnPlaylists = async {
                if (saavn in sources) runCancellableCatching {
                    withTimeoutOrNull(25_000) { saavn.playlists(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val saavnArtists = async {
                if (saavn in sources) runCancellableCatching {
                    withTimeoutOrNull(25_000) { saavn.getArtists(query) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }

            val perSource = LinkedHashMap<String, List<AudioTrack>>()
            val status = LinkedHashMap<String, String>()
            val allTracks = ArrayList<List<AudioTrack>>()
            val albums = ArrayList<AlbumInfo>()
            val artists = ArrayList<ArtistInfo>()
            for ((src, job) in trackJobs) {
                val list = stampStreamUrls(job.await())
                perSource[src.sourceType] = list
                status[src.sourceType] = statusFor(src, list.size)
                allTracks += list
                when (src.sourceType) {
                    SourceTypes.LOCAL -> {
                        val (al, ar) = SonoraLogic.groupLocal(list)
                        albums += al
                        artists += ar
                    }
                    SourceTypes.JAMENDO -> {
                        val (al, ar) = deriveJamendoAlbumsArtists(list)
                        albums += al
                        artists += ar
                    }
                    SourceTypes.ARCHIVE -> {
                        val (al, ar) = deriveArchiveAlbumsArtists(list)
                        albums += al
                        artists += ar
                    }
                }
            }
            val playlists = archivePlaylists.await()
            if (playlists.isNotEmpty()) {
                val playlistNames = playlists.map { it.name.lowercase() }.toSet()
                albums.removeAll { it.sourceType == SourceTypes.ARCHIVE && it.name.lowercase() in playlistNames }
                albums.addAll(0, playlists)
            }
            albums += audiusAlbums.await()
            artists += audiusArtists.await()
            val sAlbums = saavnAlbums.await()
            val sPlaylists = saavnPlaylists.await()
            if (sAlbums.isNotEmpty() || sPlaylists.isNotEmpty()) {
                albums.addAll(0, sPlaylists + sAlbums)
            }
            val sArtists = saavnArtists.await()
            if (sArtists.isNotEmpty()) artists.addAll(0, sArtists)

            val dedupedSearch = withContext(Dispatchers.Default) {
                val mergedSearch = SonoraLogic.promoteHiResFlac(
                    SonoraLogic.mergeTracks(*allTracks.toTypedArray()),
                )
                val out = SonoraLogic.dedupeSongs(mergedSearch)
                if (mergedSearch.size != out.size) {
                    DiagLog.log("repo", "search: removed ${mergedSearch.size - out.size} duplicate song(s)")
                }
                out
            }
            UnifiedResults(
                tracks = dedupedSearch,
                albums = albums.distinctBy { it.key },
                artists = artists.distinctBy { it.key },
                perSourceTracks = perSource,
                sourceStatus = status,
            )
        }
    }

    /** Today's trending rotation seed (day + pull-refresh count). */
    fun trendingSeed(): Long = SonoraLogic.trendingRotationSeed(
        epochDay = System.currentTimeMillis() / 86_400_000L,
        refreshCount = settings.trendingRefreshCount,
    )

    suspend fun trendingChunk(
        chunkIndex: Int,
        recentIds: Set<String> = emptySet(),
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (!isSourceEnabled(SourceTypes.SAAVN)) return@withContext emptyList()
        if (chunkIndex >= SaavnSource.TRENDING_CHUNKS) return@withContext emptyList()
        runCancellableCatching {
            val seed = trendingSeed()
            val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            if (chunkIndex == 0) {
                val chart = runCancellableCatching {
                    withTimeoutOrNull(40_000) { saavn.chartTracks(suggestionLanguage) } ?: emptyList()
                }.getOrDefault(emptyList())
                val chartClean = SonoraLogic.cleanTrending(
                    stampStreamUrls(chart), seed, recentIds, year, fromChart = true,
                )
                if (chartClean.size >= 10) {
                    DiagLog.log("repo", "trending source=chart playlists (${chartClean.size} fresh hits)")
                    chartClean
                } else {
                    DiagLog.log("repo", "trending source=latest queries fallback (chart=${chartClean.size})")
                    val list = withTimeoutOrNull(40_000) {
                        saavn.trendingChunk(0, suggestionLanguage, rotation = (seed % 16).toInt())
                    } ?: emptyList()
                    SonoraLogic.cleanTrending(stampStreamUrls(list), seed, recentIds, year)
                }
            } else {
                val list = withTimeoutOrNull(40_000) {
                    saavn.trendingChunk(chunkIndex, suggestionLanguage, rotation = (seed % 16).toInt())
                } ?: emptyList()
                SonoraLogic.dedupeSongs(
                    SonoraLogic.freshTrending(stampStreamUrls(list), year, fromChart = false),
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Number of trending chunks the feed can serve. */
    fun trendingChunks(): Int = SaavnSource.TRENDING_CHUNKS

    suspend fun searchSourceFull(sourceType: String, query: String): UnifiedResults =
        withContext(Dispatchers.IO) {
            if (!isSourceEnabled(sourceType)) {
                return@withContext UnifiedResults(
                    tracks = emptyList(),
                    albums = emptyList(),
                    artists = emptyList(),
                    perSourceTracks = emptyMap(),
                    sourceStatus = emptyMap(),
                )
            }
            supervisorScope {
                suspend fun <T> callList(block: suspend () -> List<T>): List<T> =
                    runCancellableCatching { withTimeoutOrNull(40_000) { block() } }
                        .getOrNull() ?: emptyList()

                val tracksD = async { callList { searchSource(sourceType, query) } }
                val albums = ArrayList<AlbumInfo>()
                val artists = ArrayList<ArtistInfo>()
                when (sourceType) {
                    SourceTypes.SAAVN -> {
                        val a = async { callList { saavn.getAlbums(query) } }
                        val p = async { callList { saavn.playlists(query) } }
                        val ar = async { callList { saavn.getArtists(query) } }
                        albums += p.await() + a.await()
                        artists += ar.await()
                    }
                    SourceTypes.AUDIUS -> {
                        val a = async { callList { audius.getAlbums(query) } }
                        val ar = async { callList { audius.getArtists(query) } }
                        albums += a.await()
                        artists += ar.await()
                    }
                    SourceTypes.ARCHIVE -> {
                        val p = async { callList { archive.playlists(query) } }
                        val tracks = tracksD.await()
                        val (al, ar) = deriveArchiveAlbumsArtists(tracks)
                        albums += al
                        artists += ar
                        val playlists = p.await()
                        if (playlists.isNotEmpty()) {
                            val names = playlists.map { it.name.lowercase() }.toSet()
                            albums.removeAll { it.name.lowercase() in names }
                            albums.addAll(0, playlists)
                        }
                        return@supervisorScope UnifiedResults(
                            tracks = SonoraLogic.promoteHiResFlac(tracks),
                            albums = albums.distinctBy { it.key },
                            artists = artists.distinctBy { it.key },
                            perSourceTracks = mapOf(sourceType to tracks),
                            sourceStatus = mapOf(sourceType to statusOf(sourceType, tracks.size)),
                        )
                    }
                    SourceTypes.JAMENDO -> {
                        val tracks = tracksD.await()
                        val (al, ar) = deriveJamendoAlbumsArtists(tracks)
                        return@supervisorScope UnifiedResults(
                            tracks = tracks,
                            albums = al, artists = ar,
                            perSourceTracks = mapOf(sourceType to tracks),
                            sourceStatus = mapOf(sourceType to statusOf(sourceType, tracks.size)),
                        )
                    }
                    SourceTypes.LOCAL -> {
                        val tracks = tracksD.await()
                        val (al, ar) = SonoraLogic.groupLocal(tracks)
                        return@supervisorScope UnifiedResults(
                            tracks = tracks, albums = al, artists = ar,
                            perSourceTracks = mapOf(sourceType to tracks),
                            sourceStatus = mapOf(sourceType to statusOf(sourceType, tracks.size)),
                        )
                    }
                    else -> {
                        val tracks = tracksD.await()
                        return@supervisorScope UnifiedResults(
                            tracks = tracks, albums = emptyList(), artists = emptyList(),
                            perSourceTracks = mapOf(sourceType to tracks),
                            sourceStatus = mapOf(sourceType to statusOf(sourceType, tracks.size)),
                        )
                    }
                }
                val tracks = tracksD.await()
                val deduped = withContext(Dispatchers.Default) {
                    SonoraLogic.dedupeSongs(SonoraLogic.promoteHiResFlac(tracks))
                }
                UnifiedResults(
                    tracks = deduped,
                    albums = albums.distinctBy { it.key },
                    artists = artists.distinctBy { it.key },
                    perSourceTracks = mapOf(sourceType to tracks),
                    sourceStatus = mapOf(sourceType to statusOf(sourceType, tracks.size)),
                )
            }
        }

    /** Archive albums/artists derived from one search pass (shared by searchAll + searchSourceFull). */
    private fun deriveArchiveAlbumsArtists(
        list: List<AudioTrack>,
    ): Pair<List<AlbumInfo>, List<ArtistInfo>> {
        val albums = list.map {
            AlbumInfo(
                key = "archive_album_" + it.id, name = it.title, artist = it.artist,
                artworkUri = it.artworkUri, trackCount = 1, sourceType = SourceTypes.ARCHIVE,
            )
        }
        val artists = list.groupBy { it.artist.lowercase() }.values.map { group ->
            val first = group.first()
            ArtistInfo(
                key = "archive_artist_" + first.artist.lowercase(), name = first.artist,
                artworkUri = first.artworkUri, trackCount = group.size,
                sourceType = SourceTypes.ARCHIVE,
            )
        }
        return albums to artists
    }

    suspend fun searchSource(sourceType: String, query: String): List<AudioTrack> {
        if (!isSourceEnabled(sourceType)) return emptyList()
        val src: MusicSource = when (sourceType) {
            SourceTypes.SAAVN -> saavn
            SourceTypes.LOCAL -> local
            SourceTypes.ARCHIVE -> archive
            SourceTypes.AUDIUS -> audius
            SourceTypes.JAMENDO -> jamendo
            else -> return emptyList()
        }
        return runCancellableCatching {
            val list = withTimeoutOrNull(40_000) { src.search(query) } ?: emptyList()
            stampStreamUrls(list)
        }.getOrDefault(emptyList())
    }

    suspend fun refreshStreamTrack(track: AudioTrack, force: Boolean = false): AudioTrack {
        if (track.sourceType != SourceTypes.SAAVN || settings.offlineOnly) return track
        if (!force && isStreamUrlFresh(track)) return track
        val fresh = runCancellableCatching {
            withTimeoutOrNull(4_000) { saavn.getTrack(track.id) }
        }.getOrNull()
        return when {
            fresh == null -> {
                DiagLog.log("saavn", "play-time URL refresh failed for ${track.id}; stored URL kept")
                track
            }
            fresh.mediaUri == track.mediaUri -> {
                stampStreamUrls(listOf(track))
                track
            }
            else -> {
                DiagLog.log("saavn", "play-time URL refreshed for ${track.id}")
                stampStreamUrls(listOf(fresh))
                fresh
            }
        }
    }

    suspend fun trending(sourceType: String): List<AudioTrack> {
        if (!isSourceEnabled(sourceType)) return emptyList()
        val src: MusicSource = when (sourceType) {
            SourceTypes.SAAVN -> saavn
            SourceTypes.ARCHIVE -> archive
            SourceTypes.AUDIUS -> audius
            SourceTypes.JAMENDO -> jamendo
            else -> return emptyList()
        }
        return runCancellableCatching {
            val list = withTimeoutOrNull(25_000) { src.getTrending() } ?: emptyList()
            SonoraLogic.dedupeSongs(stampStreamUrls(list))
        }.getOrDefault(emptyList())
    }

    /** Full track list behind a remote album/playlist card. */
    suspend fun albumTracksFor(album: AlbumInfo): List<AudioTrack> {
        if (settings.offlineOnly) return emptyList()
        val raw = stampStreamUrls(runCancellableCatching {
            when {
                album.key.startsWith("saavn_movie_") ||
                    album.key.startsWith("saavn_private_") ->
                    movieCardTracks(album)
                album.sourceType == SourceTypes.SAAVN &&
                    album.key.startsWith("saavn_playlist_") ->
                    withTimeoutOrNull(120_000) {
                        saavn.playlistTracks(album.key.removePrefix("saavn_playlist_"))
                    } ?: emptyList()
                else -> withTimeoutOrNull(40_000) {
                    when {
                        album.sourceType == SourceTypes.ARCHIVE -> {
                            val identifier = album.key
                                .removePrefix("archive_playlist_")
                                .removePrefix("archive_album_archive_")
                                .removePrefix("archive_album_")
                            archive.albumTracks(identifier)
                        }
                        album.sourceType == SourceTypes.AUDIUS ->
                            audius.playlistTracks(album.key.substringAfterLast('_'))
                        album.sourceType == SourceTypes.SAAVN ->
                            saavn.albumTracks(album.key.removePrefix("saavn_album_"))
                        else -> emptyList()
                    }
                } ?: emptyList()
            }
        }.getOrDefault(emptyList()))
        val tracks = withContext(Dispatchers.Default) { SonoraLogic.dedupeSongs(raw) }
        if (raw.size != tracks.size) {
            DiagLog.log("repo", "album ${album.key}: removed ${raw.size - tracks.size} duplicate song(s)")
        }
        if (tracks.isEmpty()) {
            DiagLog.log("repo", "albumTracksFor ${album.key} returned 0 tracks")
        }
        return tracks
    }

    private fun movieCacheKey(langLabel: String, cardKey: String): String = "$langLabel|$cardKey"

    suspend fun movies(): List<AlbumInfo> = withContext(Dispatchers.IO) {
        if (!isSourceEnabled(SourceTypes.SAAVN)) return@withContext emptyList()
        val language = suggestionLanguage
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val songs = runCancellableCatching {
            withTimeoutOrNull(45_000) { saavn.movieSongs(language, year) }
                ?: emptyList()
        }.getOrDefault(emptyList())
        if (songs.isEmpty()) return@withContext emptyList()
        val groups = withContext(Dispatchers.Default) {
            SonoraLogic.groupMovieSongs(stampStreamUrls(songs), language.label)
        }
        if (movieCacheLanguageKey != language.key) {
            movieGroupSongs.clear()
            movieCacheLanguageKey = language.key
        }
        val freshKeys = groups.map { movieCacheKey(language.label, it.card.key) }.toSet()
        groups.forEach { movieGroupSongs[movieCacheKey(language.label, it.card.key)] = it.songs }
        val sem = Semaphore(MOVIES_DETAIL_CONCURRENCY)
        val cards = supervisorScope {
            groups.map { group ->
                async {
                    val seed = group.card.seedAlbumKey.removePrefix("saavn_album_")
                    if (seed.isBlank() || group.card.isPrivate) {
                        group.card.copy(trackCount = maxOf(1, group.songs.size))
                    } else {
                        val detail = sem.withPermit {
                            withTimeoutOrNull(6_000) {
                                runCancellableCatching { saavn.albumTracks(seed) }
                                    .getOrDefault(emptyList())
                            } ?: emptyList()
                        }
                        val merged = SonoraLogic.mergeMovieDetail(
                            group.songs, stampStreamUrls(detail), group.card.name,
                        )
                        movieGroupSongs[movieCacheKey(language.label, group.card.key)] = merged
                        group.card.copy(trackCount = maxOf(1, merged.size))
                    }
                }
            }.map { it.await() }
        }
        movieGroupSongs.keys.retainAll(freshKeys)
        val out = SonoraLogic.cleanMovies(cards)
        DiagLog.log(
            "repo",
            "movies: ${songs.size} songs -> ${out.count { !it.isPrivate }} movies, " +
                "${out.count { it.isPrivate }} private",
        )
        out
    }

    private suspend fun movieCardTracks(album: AlbumInfo): List<AudioTrack> {
        val grouped = movieGroupSongs[movieCacheKey(album.language, album.key)]
            ?: movieGroupSongs[movieCacheKey(suggestionLanguage.label, album.key)]
            ?: emptyList()
        if (grouped.isNotEmpty()) return grouped
        val seed = album.seedAlbumKey.removePrefix("saavn_album_")
        if (seed.isNotBlank()) {
            val detail = withTimeoutOrNull(30_000) {
                runCancellableCatching { saavn.albumTracks(seed) }
                    .getOrDefault(emptyList())
            } ?: emptyList()
            if (detail.isNotEmpty()) {
                return SonoraLogic.mergeMovieDetail(
                    grouped, stampStreamUrls(detail), album.name,
                )
            }
        }
        if (album.isPrivate) return grouped
        val found = withTimeoutOrNull(25_000) {
            runCancellableCatching {
                saavn.searchSongs("${album.name} ${album.language} songs", 50)
            }.getOrDefault(emptyList())
        } ?: emptyList()
        return SonoraLogic.mergeMovieDetail(grouped, stampStreamUrls(found), album.name)
    }

    suspend fun teluguMoviePlaylists(): List<AlbumInfo> = withContext(Dispatchers.IO) {
        if (settings.offlineOnly) return@withContext emptyList()
        val language = suggestionLanguage
        supervisorScope {
            val saavnJob = async {
                if (settings.sourceSaavn) runCancellableCatching {
                    withTimeoutOrNull(30_000) { saavn.playlistsBroad(language) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val archiveJob = async {
                if (settings.sourceArchive) runCancellableCatching {
                    withTimeoutOrNull(40_000) {
                        archive.teluguMoviePlaylists(SonoraLogic.archivePlaylistQuery(language))
                    } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            val audiusJob = async {
                if (settings.sourceAudius) runCancellableCatching {
                    withTimeoutOrNull(25_000) { audius.getAlbums(language.queryTerm) } ?: emptyList()
                }.getOrDefault(emptyList()) else emptyList()
            }
            (saavnJob.await().take(22) + archiveJob.await().take(12) + audiusJob.await())
                .distinctBy { it.key }
                .distinctBy { it.name.trim().lowercase() }
                .take(30)
        }
    }

    suspend fun moodPlaylists(): Map<String, List<AlbumInfo>> = withContext(Dispatchers.IO) {
        if (!isSourceEnabled(SourceTypes.SAAVN)) return@withContext emptyMap()
        val language = suggestionLanguage
        supervisorScope {
            val deferred = SonoraLogic.MOODS.map { mood ->
                async {
                    mood.key to runCancellableCatching {
                        withTimeoutOrNull(25_000) {
                            saavn.playlists(SonoraLogic.languageQuery(mood.query, language))
                        } ?: emptyList()
                    }.getOrDefault(emptyList())
                }
            }
            val seenKeys = HashSet<String>()
            val seenNames = HashSet<String>()
            val out = LinkedHashMap<String, List<AlbumInfo>>()
            for (d in deferred) {
                val (key, raw) = d.await()
                val within = raw
                    .distinctBy { it.key }
                    .distinctBy { it.name.trim().lowercase() }
                val fresh = within.filter {
                    it.key !in seenKeys && it.name.trim().lowercase() !in seenNames
                }
                fresh.forEach {
                    seenKeys += it.key
                    seenNames += it.name.trim().lowercase()
                }
                if (fresh.isNotEmpty()) out[key] = fresh
            }
            out
        }
    }

    suspend fun categoryPlaylists(): Map<String, List<AlbumInfo>> = withContext(Dispatchers.IO) {
        if (!isSourceEnabled(SourceTypes.SAAVN)) return@withContext emptyMap()
        val language = suggestionLanguage
        supervisorScope {
            val deferred = SonoraLogic.PLAYLIST_CATEGORIES.map { category ->
                async {
                    category.key to runCancellableCatching {
                        withTimeoutOrNull(25_000) {
                            saavn.playlists(SonoraLogic.languageQuery(category.query, language))
                        } ?: emptyList()
                    }.getOrDefault(emptyList())
                }
            }
            val out = LinkedHashMap<String, List<AlbumInfo>>()
            for (d in deferred) {
                val (key, raw) = d.await()
                val clean = SonoraLogic.dedupePlaylists(raw)
                if (clean.isNotEmpty()) out[key] = clean
            }
            out
        }
    }

    suspend fun trendingCarousel(
        sourceType: String,
        recentIds: Set<String> = emptySet(),
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (sourceType != SourceTypes.SAAVN) return@withContext trending(sourceType)
        if (!isSourceEnabled(SourceTypes.SAAVN)) return@withContext emptyList()
        val language = suggestionLanguage
        val seed = trendingSeed()
        val rotation = (seed % 16).toInt()
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val chart = runCancellableCatching {
            withTimeoutOrNull(40_000) { saavn.chartTracks(language) } ?: emptyList()
        }.getOrDefault(emptyList())
        val chartClean = SonoraLogic.cleanTrending(
            stampStreamUrls(chart), seed, recentIds, year, fromChart = true,
        )
        if (chartClean.size >= 10) {
            DiagLog.log("repo", "trending carousel source=chart playlists (${chartClean.size} fresh hits)")
            return@withContext chartClean.take(50)
        }
        DiagLog.log("repo", "trending carousel source=latest queries fallback (chart=${chartClean.size})")
        supervisorScope {
            val base = async {
                runCancellableCatching {
                    withTimeoutOrNull(25_000) { saavn.trendingBase(language) } ?: emptyList()
                }.getOrDefault(emptyList())
            }
            val chunk0 = async {
                runCancellableCatching {
                    withTimeoutOrNull(40_000) { saavn.trendingChunk(0, language, rotation) } ?: emptyList()
                }.getOrDefault(emptyList())
            }
            val fallbackRaw = stampStreamUrls(base.await() + chunk0.await())
            val fallbackClean = SonoraLogic.cleanTrending(fallbackRaw, seed, recentIds, year)
            DiagLog.log(
                "repo",
                "trending fallback: ${fallbackRaw.size} fetched, ${fallbackClean.size} after freshness+dedupe",
            )
            fallbackClean.take(50)
        }
    }
}

