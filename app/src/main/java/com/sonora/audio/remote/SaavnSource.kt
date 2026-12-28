package com.sonora.audio.remote

import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DtoMappers
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * JioSaavn source — backs catalog, trending, movie grouping, and playlists
 * with unhealthy-mirror cooldowns, per-call outcomes, and multi-page support.
 */
class SaavnSource(private val settings: SettingsStore) : MusicSource {
    override val sourceType: String = SourceTypes.SAAVN

    @Volatile override var lastError: String? = null
        private set

    /** v1.1.9 (AUDIT P1-4): written ONLY by [search] — see MusicSource. */
    @Volatile override var lastSearchError: String? = null
        private set

    @Volatile private var workingMirror: String? = null
    private val mirrorCooldownUntil = ConcurrentHashMap<String, Long>()

    companion object {
        val MIRRORS: List<String> = listOf(
            "https://saavn.sumit.co",
            "https://saavn.vercel.app",
            "https://saavn.dev",
        )

        private const val MIRROR_COOLDOWN_MS = 60_000L
        private const val MAX_CONCURRENT_CALLS = 6

        const val TRENDING_PER_CHUNK = 2
        val TRENDING_QUERIES: List<String> get() = SonoraLogic.TRENDING_QUERIES
        val TRENDING_CHUNKS: Int =
            (TRENDING_QUERIES.size + TRENDING_PER_CHUNK - 1) / TRENDING_PER_CHUNK

        val PLAYLIST_QUERIES: List<String> get() = SonoraLogic.PLAYLIST_QUERIES
    }

    private fun enc(q: String): String = URLEncoder.encode(q.trim(), "UTF-8")

    private fun orderedMirrors(): List<String> {
        val base = SonoraLogic.orderMirrors(MIRRORS, workingMirror ?: settings.saavnMirror)
        val now = System.currentTimeMillis()
        val (healthy, cooling) = base.partition { (mirrorCooldownUntil[it] ?: 0L) <= now }
        return healthy + cooling
    }

    private data class JsonOutcome(val json: JSONObject?, val error: String?, val matchedPathIndex: Int = 0)

    private suspend fun getJsonWithOutcome(vararg paths: String): JsonOutcome {
        val order = orderedMirrors()
        for ((idx, path) in paths.withIndex()) {
            for (mirror in order) {
                val (code, body) = Http.getWithCodeCancellable(mirror + path)
                if (SonoraLogic.saavnResponseUsable(code, body)) {
                    val root = try { JSONObject(body!!) } catch (_: Throwable) { null }
                    if (root != null) {
                        mirrorCooldownUntil.remove(mirror)
                        if (workingMirror != mirror) {
                            workingMirror = mirror
                            settings.saavnMirror = mirror
                        }
                        return JsonOutcome(root, null, idx)
                    }
                }
                mirrorCooldownUntil[mirror] = System.currentTimeMillis() + MIRROR_COOLDOWN_MS
                DiagLog.log("saavn", "mirror $mirror failed $path (HTTP $code)")
            }
        }
        DiagLog.log("saavn", "all mirrors failed for ${paths.firstOrNull()}")
        return JsonOutcome(null, "Online: connection failed")
    }

    private suspend fun getJson(vararg paths: String): JSONObject? {
        val outcome = getJsonWithOutcome(*paths)
        lastError = outcome.error
        return outcome.json
    }

    /**
     * Detail fetch keeping every mirror × route variant until one returns
     * usable JSON with a non-empty songs array; remembers the winning route shape.
     */
    private suspend fun getJsonWithSongs(vararg paths: String): JsonOutcome {
        val order = orderedMirrors()
        var firstUsable: JSONObject? = null
        var firstIdx = 0
        for ((idx, path) in paths.withIndex()) {
            for (mirror in order) {
                val (code, body) = Http.getWithCodeCancellable(mirror + path)
                if (SonoraLogic.saavnResponseUsable(code, body)) {
                    val root = try { JSONObject(body!!) } catch (_: Throwable) { null }
                    if (root != null) {
                        if (firstUsable == null) {
                            firstUsable = root
                            firstIdx = idx
                        }
                        if (DtoMappers.saavnDetailSongs(root).isNotEmpty()) {
                            mirrorCooldownUntil.remove(mirror)
                            if (workingMirror != mirror) {
                                workingMirror = mirror
                                settings.saavnMirror = mirror
                            }
                            lastError = null
                            return JsonOutcome(root, null, idx)
                        }
                        DiagLog.log("saavn", "mirror $mirror answered $path with 0 songs — trying next")
                    }
                } else {
                    mirrorCooldownUntil[mirror] = System.currentTimeMillis() + MIRROR_COOLDOWN_MS
                    DiagLog.log("saavn", "mirror $mirror failed $path (HTTP $code)")
                }
            }
        }
        if (firstUsable != null) {
            DiagLog.log("saavn", "detail: every mirror returned 0 songs for ${paths.firstOrNull()}")
            lastError = null
            return JsonOutcome(firstUsable, null, firstIdx)
        }
        lastError = "Online: connection failed"
        DiagLog.log("saavn", "detail: all mirrors failed for ${paths.firstOrNull()}")
        return JsonOutcome(null, "Online: connection failed")
    }

    private fun resultsArray(root: JSONObject?): JSONArray? =
        root?.optJSONObject("data")?.optJSONArray("results")

    private fun jsonObjects(arr: JSONArray?): List<JSONObject> {
        if (arr == null) return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out += it }
        return out
    }

    override suspend fun search(query: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val outcome = getJsonWithOutcome("/api/search/songs?query=${enc(query)}&page=0&limit=20")
        val items = jsonObjects(resultsArray(outcome.json))
        lastSearchError = outcome.error
        DtoMappers.saavnTracks(items, preferTelugu = query.contains("telugu", ignoreCase = true))
    }

    override suspend fun getTrending(): List<AudioTrack> =
        trendingBase(SonoraLogic.DEFAULT_SUGGESTION_LANGUAGE)

    /** The base trending search for [language] (limit 20). */
    suspend fun trendingBase(
        language: SonoraLogic.SuggestionLanguage,
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        val root = getJsonWithOutcome(
            "/api/search/songs?query=${enc(language.queryTerm + " latest songs")}&page=0&limit=20",
        ).json
        DtoMappers.saavnTracks(
            jsonObjects(resultsArray(root)),
            preferTelugu = true, preferLanguage = language.queryTerm,
        )
    }

    suspend fun trendingChunk(
        chunkIndex: Int,
        language: SonoraLogic.SuggestionLanguage = SonoraLogic.DEFAULT_SUGGESTION_LANGUAGE,
        rotation: Int = 0,
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val queries = SonoraLogic.trendingQueriesFor(language, rotation, year)
        val from = chunkIndex * TRENDING_PER_CHUNK
        if (from >= queries.size) return@withContext emptyList()
        val out = ArrayList<AudioTrack>()
        for (q in queries.subList(from, minOf(from + TRENDING_PER_CHUNK, queries.size))) {
            val root = getJsonWithOutcome("/api/search/songs?query=${enc(q)}&page=0&limit=50").json
            out += DtoMappers.saavnTracks(
                jsonObjects(resultsArray(root)),
                preferTelugu = true, preferLanguage = language.queryTerm,
            )
        }
        out
    }

    override suspend fun getTrack(id: String): AudioTrack? = withContext(Dispatchers.IO) {
        val raw = enc(id.removePrefix("saavn_"))
        val root = getJsonWithOutcome("/api/songs/$raw", "/api/songs?id=$raw").json
        val data = root?.optJSONArray("data")
        val first = if (data != null && data.length() > 0) data.optJSONObject(0) else null
        first?.let { DtoMappers.saavnTrack(it) }
    }

    override fun getStreamUrl(track: AudioTrack): String = track.mediaUri

    override suspend fun getAlbums(query: String): List<AlbumInfo> = withContext(Dispatchers.IO) {
        val root = getJsonWithOutcome("/api/search/albums?query=${enc(query)}&page=0&limit=20").json
        jsonObjects(resultsArray(root)).mapNotNull { DtoMappers.saavnAlbum(it) }
    }

    /** Playlist search — drives the Home Telugu playlists row and Search album cards. */
    suspend fun playlists(query: String): List<AlbumInfo> = withContext(Dispatchers.IO) {
        val root = getJsonWithOutcome("/api/search/playlists?query=${enc(query)}&page=0&limit=20").json
        jsonObjects(resultsArray(root)).mapNotNull { DtoMappers.saavnPlaylist(it) }
    }

    suspend fun playlistsBroad(
        language: SonoraLogic.SuggestionLanguage = SonoraLogic.DEFAULT_SUGGESTION_LANGUAGE,
    ): List<AlbumInfo> = withContext(Dispatchers.IO) {
        val sem = Semaphore(MAX_CONCURRENT_CALLS)
        coroutineScope {
            val perQuery = SonoraLogic.playlistQueriesFor(language).map { q ->
                async {
                    sem.withPermit {
                        runCatching { playlists(q) }.getOrDefault(emptyList())
                    }
                }
            }.awaitAll()
            perQuery.flatten().distinctBy { it.key }
        }
    }

    /** Real song count from album detail (songs array / count fields). */
    suspend fun albumSongCount(rawId: String): Int = withContext(Dispatchers.IO) {
        val encId = enc(rawId)
        val root = getJsonWithOutcome("/api/albums?id=$encId", "/api/albums/$encId").json
            ?: return@withContext 0
        val songs = DtoMappers.saavnDetailSongs(root)
        if (songs.isNotEmpty()) return@withContext songs.size
        val data = root.optJSONObject("data")
        if (data != null) DtoMappers.saavnSongCount(data) else 0
    }

    /** Song search with explicit limit (Movies song-first fetch). */
    suspend fun searchSongs(query: String, limit: Int = 50): List<AudioTrack> =
        withContext(Dispatchers.IO) {
            val root = getJsonWithOutcome(
                "/api/search/songs?query=${enc(query)}&page=0&limit=$limit",
            ).json
            DtoMappers.saavnTracks(jsonObjects(resultsArray(root)), preferTelugu = true)
        }

    suspend fun movieSongs(
        language: SonoraLogic.SuggestionLanguage,
        currentYear: Int,
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        val sem = Semaphore(MAX_CONCURRENT_CALLS)
        coroutineScope {
            val chart = async {
                runCatching { chartTracks(language) }.getOrDefault(emptyList())
            }
            val perQuery = SonoraLogic.movieSongQueriesFor(language, currentYear)
                .map { q ->
                    async {
                        sem.withPermit {
                            runCatching { searchSongs(q, 50) }
                                .getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            val all = chart.await() + perQuery.flatten()
            DiagLog.log("saavn", "movieSongs: ${all.size} songs fetched")
            all
        }
    }

    suspend fun chartTracks(
        language: SonoraLogic.SuggestionLanguage,
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        val sem = Semaphore(MAX_CONCURRENT_CALLS)
        coroutineScope {
            val found = SonoraLogic.chartQueriesFor(language).map { q ->
                async { sem.withPermit { runCatching { playlists(q) }.getOrDefault(emptyList()) } }
            }.awaitAll().flatten()
                .filter { SonoraLogic.isChartPlaylistName(it.name) }
                .distinctBy { it.key }
                .take(3)
            if (found.isEmpty()) return@coroutineScope emptyList()
            DiagLog.log("saavn", "chart playlists: " + found.joinToString { it.name })
            found.map { playlist ->
                async {
                    sem.withPermit {
                        runCatching {
                            playlistTracks(playlist.key.removePrefix("saavn_playlist_"))
                        }.getOrDefault(emptyList())
                    }
                }
            }.awaitAll().flatten()
        }
    }

    override suspend fun getArtists(query: String): List<ArtistInfo> = withContext(Dispatchers.IO) {
        val root = getJsonWithOutcome("/api/search/artists?query=${enc(query)}&page=0&limit=20").json
        val fromApi = jsonObjects(resultsArray(root)).mapNotNull { DtoMappers.saavnArtist(it) }
        if (fromApi.isNotEmpty()) return@withContext fromApi
        // Fallback: derive from song search results without overwriting lastSearchError.
        val songRoot = getJsonWithOutcome("/api/search/songs?query=${enc(query)}&page=0&limit=20").json
        val songs = DtoMappers.saavnTracks(jsonObjects(resultsArray(songRoot)), preferTelugu = false)
        songs.groupBy { it.artist.lowercase() }.values.map { group ->
            val first = group.first()
            ArtistInfo(
                key = "saavn_artist_" + first.artist.lowercase(), name = first.artist,
                artworkUri = first.artworkUri, trackCount = group.size,
                sourceType = SourceTypes.SAAVN,
            )
        }
    }

    /** Full song list behind a saavn_album_* card. */
    suspend fun albumTracks(rawId: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val encId = enc(rawId)
        val root = getJsonWithSongs("/api/albums?id=$encId", "/api/albums/$encId").json
        val songs = DtoMappers.saavnDetailSongs(root)
        if (root != null && songs.isEmpty()) {
            DiagLog.log("saavn", "album $rawId: usable response but no songs in any known shape")
        }
        DtoMappers.saavnTracks(songs, preferTelugu = false)
    }

    /** Full song list behind a saavn_playlist_* card with consistent route pagination. */
    suspend fun playlistTracks(rawId: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val encId = enc(rawId)
        val pageSize = SonoraLogic.PLAYLIST_PAGE_SIZE
        val firstOutcome = getJsonWithSongs(
            "/api/playlists?id=$encId&limit=$pageSize&page=1",
            "/api/playlists/$encId?limit=$pageSize&page=1",
        )
        val first = firstOutcome.json ?: run {
            DiagLog.log("saavn", "playlist $rawId: no usable response from any mirror")
            return@withContext emptyList()
        }
        val usePathVariant = firstOutcome.matchedPathIndex == 1
        val all = ArrayList<JSONObject>()
        val seenIds = HashSet<String>()
        fun absorb(root: JSONObject?): Int {
            val songs = DtoMappers.saavnDetailSongs(root)
            for (song in songs) {
                val id = song.optString("id")
                if (id.isEmpty() || seenIds.add(id)) all += song
            }
            return songs.size
        }
        var lastPageCount = absorb(first)
        if (lastPageCount == 0) {
            DiagLog.log("saavn", "playlist $rawId: usable response but no songs in any known shape")
            return@withContext emptyList()
        }
        var page = 2
        while (SonoraLogic.shouldFetchNextPlaylistPage(all.size, lastPageCount)) {
            val pagePaths = if (usePathVariant) {
                arrayOf(
                    "/api/playlists/$encId?limit=$pageSize&page=$page",
                    "/api/playlists?id=$encId&limit=$pageSize&page=$page",
                )
            } else {
                arrayOf(
                    "/api/playlists?id=$encId&limit=$pageSize&page=$page",
                    "/api/playlists/$encId?limit=$pageSize&page=$page",
                )
            }
            val root = getJsonWithOutcome(*pagePaths).json ?: run {
                DiagLog.log("saavn", "playlist $rawId: page $page unreachable — keeping ${all.size} songs")
                break
            }
            lastPageCount = absorb(root)
            if (lastPageCount == 0) break
            page++
        }
        if (all.size >= SonoraLogic.PLAYLIST_MAX_SONGS) {
            DiagLog.log("saavn", "playlist $rawId: hard cap of ${SonoraLogic.PLAYLIST_MAX_SONGS} songs reached")
        }
        DtoMappers.saavnTracks(all, preferTelugu = false)
    }
}
