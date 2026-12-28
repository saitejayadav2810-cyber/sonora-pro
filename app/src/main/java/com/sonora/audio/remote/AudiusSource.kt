package com.sonora.audio.remote

import com.sonora.audio.BuildConstants
import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.HostLatency
import com.sonora.audio.data.SettingsStore
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Audius source with dynamic discovery-host selection: hosts come from
 * https://api.audius.co, candidates are timed concurrently with a 4s
 * timeout, the fastest healthy HTTPS host is cached with a TTL, and any
 * timeout, 429, or 5xx fails over to the next host.
 */
class AudiusSource(private val settings: SettingsStore) : MusicSource {
    override val sourceType: String = SourceTypes.AUDIUS

    @Volatile override var lastError: String? = null
        private set

    /** v1.1.9 (AUDIT P1-4): written ONLY by [search] — see MusicSource. */
    @Volatile override var lastSearchError: String? = null
        private set

    @Volatile private var cachedHost: String? = null
    @Volatile private var candidates: List<String> = emptyList()
    @Volatile private var candidatesFetchedAtMs: Long = 0L
    private val measured = ArrayList<HostLatency>()
    private val hostMutex = kotlinx.coroutines.sync.Mutex()

    private companion object {
        const val HOST_TTL_MS = 30L * 60L * 1000L
        const val PROBE_TIMEOUT_MS = 4_000L
        const val PLAYLIST_TRACK_CONCURRENCY = 6
    }

    private fun appName(): String = BuildConstants.AUDIUS_APP_NAME

    private fun isValidHttpsHost(raw: String): Boolean {
        val url = raw.toHttpUrlOrNull() ?: return false
        return url.scheme == "https" && url.encodedPath == "/" && url.query == null
    }

    /** Fetches (and caches with TTL) valid HTTPS discovery hosts from api.audius.co. */
    private suspend fun discoverHosts(forceRefresh: Boolean = false): List<String> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && candidates.isNotEmpty() && now - candidatesFetchedAtMs < HOST_TTL_MS) {
            return candidates
        }
        val body = Http.getCancellable("https://api.audius.co", timeoutSec = 10L) ?: return candidates
        val out = ArrayList<String>()
        try {
            val arr = JSONObject(body).getJSONArray("data")
            for (i in 0 until arr.length()) {
                val h = arr.optString(i).trim().trimEnd('/')
                if (isValidHttpsHost(h)) out += h
            }
        } catch (_: Throwable) {
            return candidates
        }
        if (out.isNotEmpty()) {
            candidates = out
            candidatesFetchedAtMs = now
        }
        return out.ifEmpty { candidates }
    }

    /** Times up to 5 hosts concurrently and caches the fastest healthy one. */
    private suspend fun pickHost(): String? {
        val now = System.currentTimeMillis()
        val memHost = cachedHost
        if (memHost != null && now - candidatesFetchedAtMs < HOST_TTL_MS && isValidHttpsHost(memHost)) {
            return memHost
        }
        val savedHost = settings.audiusHost?.takeIf { isValidHttpsHost(it) }
        if (savedHost != null && candidatesFetchedAtMs == 0L) {
            cachedHost = savedHost
            return savedHost
        }
        return hostMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            val cur = cachedHost
            if (cur != null && lockedNow - candidatesFetchedAtMs < HOST_TTL_MS && isValidHttpsHost(cur)) {
                return@withLock cur
            }
            val hosts = discoverHosts(forceRefresh = candidates.isEmpty())
            if (hosts.isEmpty()) return@withLock savedHost
            val probe = hosts.take(5)
            val results = supervisorScope {
                probe.map { host ->
                    async {
                        val start = System.nanoTime()
                        val code = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                            Http.getWithCodeCancellable(
                                "$host/v1/tracks/trending?limit=1&app_name=${appName()}",
                                timeoutSec = 4L,
                            ).first
                        } ?: -1
                        val ms = (System.nanoTime() - start) / 1_000_000
                        HostLatency(host, if (code in 200..299) ms else Long.MAX_VALUE, code in 200..299)
                    }
                }.awaitAll()
            }
            synchronized(measured) {
                measured.removeAll { r -> results.any { it.host == r.host } }
                measured.addAll(results)
            }
            val ordered = SonoraLogic.orderHosts(hosts, synchronized(measured) { measured.toList() })
            val best = ordered.firstOrNull { h -> results.any { it.host == h && it.ok } }
                ?: ordered.firstOrNull()
            if (best != null) {
                cachedHost = best
                settings.audiusHost = best
            }
            best
        }
    }

    private data class JsonOutcome(val json: JSONObject?, val error: String?)

    /**
     * GET with failover: returns an immutable [JsonOutcome] so parallel requests
     * never overwrite each other's error state.
     */
    private suspend fun getJsonWithOutcome(path: String): JsonOutcome {
        var host = pickHost() ?: run {
            com.sonora.audio.data.DiagLog.log("Audius", "host discovery failed")
            return JsonOutcome(null, "Audius: no discovery host reachable")
        }
        val tried = HashSet<String>()
        repeat(4) {
            if (host.isBlank() || !tried.add(host)) return@repeat
            val (code, body) = Http.getWithCodeCancellable("$host$path")
            if (code in 200..299 && body != null) {
                val parsed = try { JSONObject(body) } catch (_: Throwable) { null }
                if (parsed != null) return JsonOutcome(parsed, null)
            }
            if (SonoraLogic.isFailoverStatus(code) || (code in 200..299)) {
                synchronized(measured) {
                    measured.removeAll { it.host == host }
                    measured += HostLatency(host, Long.MAX_VALUE, false)
                }
                val ordered = SonoraLogic.orderHosts(
                    discoverHosts(forceRefresh = candidates.isEmpty()),
                    synchronized(measured) { measured.toList() },
                )
                val next = ordered.firstOrNull { it !in tried }
                if (next != null) {
                    host = next
                    cachedHost = next
                    settings.audiusHost = next
                } else {
                    return@repeat
                }
            } else {
                return JsonOutcome(null, "Audius request failed (HTTP $code)")
            }
        }
        // Clear stale host cache so the next request can re-discover healthy hosts.
        cachedHost = null
        settings.audiusHost = null
        candidatesFetchedAtMs = 0L
        com.sonora.audio.data.DiagLog.log("Audius", "all hosts failed for $path")
        return JsonOutcome(null, "Audius: all hosts failed")
    }

    private suspend fun getJson(path: String): JSONObject? {
        val outcome = getJsonWithOutcome(path)
        lastError = outcome.error
        return outcome.json
    }

    private fun mapTrack(j: JSONObject): AudioTrack? {
        val host = cachedHost ?: settings.audiusHost ?: "https://discoveryprovider.audius.co"
        return com.sonora.audio.data.DtoMappers.audiusTrack(j, host, appName())
    }

    private fun mapTracks(root: JSONObject?): List<AudioTrack> {
        val arr = root?.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<AudioTrack>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { mapTrack(it)?.let { t -> out += t } }
        }
        return out
    }

    override suspend fun search(query: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val first = getJsonWithOutcome("/v1/tracks/search?query=$q&limit=20&app_name=${appName()}")
        val hits = mapTracks(first.json)
        if (hits.isNotEmpty()) {
            lastSearchError = null
            return@withContext hits
        }
        val words = SonoraLogic.queryWords(query)
        if (words.size > 1) {
            val keyword = words.maxByOrNull { it.length }
            if (keyword != null) {
                com.sonora.audio.data.DiagLog.log("Audius", "search '$query' empty, retrying keyword '$keyword'")
                val kw = URLEncoder.encode(keyword, "UTF-8")
                val second = getJsonWithOutcome("/v1/tracks/search?query=$kw&limit=20&app_name=${appName()}")
                val kwHits = mapTracks(second.json)
                lastSearchError = if (kwHits.isNotEmpty()) null else second.error
                return@withContext kwHits
            }
        }
        lastSearchError = first.error
        hits
    }

    /** v1.1.1: tracks of one Audius playlist (playlist detail screen), bounded to 6 concurrent calls. */
    suspend fun playlistTracks(playlistId: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val encId = URLEncoder.encode(playlistId.trim(), "UTF-8")
        val root = getJson("/v1/playlists/$encId?app_name=${appName()}") ?: return@withContext emptyList()
        val data = root.optJSONArray("data") ?: return@withContext emptyList()
        val playlist = data.optJSONObject(0) ?: return@withContext emptyList()
        val contents = playlist.optJSONArray("playlist_contents") ?: return@withContext emptyList()
        val ids = (0 until minOf(contents.length(), 30)).mapNotNull { i ->
            contents.optJSONObject(i)?.optString("track_id")?.takeIf { it.isNotBlank() }
        }
        val sem = Semaphore(PLAYLIST_TRACK_CONCURRENCY)
        supervisorScope {
            ids.map { trackId ->
                async {
                    sem.withPermit {
                        val encTrack = URLEncoder.encode(trackId, "UTF-8")
                        val trackRoot = getJsonWithOutcome("/v1/tracks/$encTrack?app_name=${appName()}").json
                        trackRoot?.optJSONObject("data")?.let { mapTrack(it) }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    override suspend fun getTrending(): List<AudioTrack> = withContext(Dispatchers.IO) {
        // Note: genre=all returns an empty list from the live API — omit genre.
        mapTracks(getJson("/v1/tracks/trending?limit=20&app_name=${appName()}"))
    }

    override suspend fun getTrack(id: String): AudioTrack? = withContext(Dispatchers.IO) {
        val raw = URLEncoder.encode(id.removePrefix("audius_"), "UTF-8")
        val root = getJson("/v1/tracks/$raw?app_name=${appName()}")
        root?.optJSONObject("data")?.let { mapTrack(it) }
    }

    override fun getStreamUrl(track: AudioTrack): String = track.mediaUri

    override suspend fun getAlbums(query: String): List<AlbumInfo> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val root = getJsonWithOutcome("/v1/playlists/search?query=$q&limit=10&app_name=${appName()}").json
        val arr = root?.optJSONArray("data") ?: return@withContext emptyList()
        val out = ArrayList<AlbumInfo>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val user = p.optJSONObject("user")
            val artwork = p.optJSONObject("artwork")
            val count = p.optInt("track_count", 0)
                .takeIf { it > 0 } ?: (p.optJSONArray("playlist_contents")?.length() ?: 0)
            out += AlbumInfo(
                key = "audius_playlist_" + p.optString("id"),
                name = p.optString("playlist_name").ifBlank { "Playlist" },
                artist = user?.optString("name") ?: "",
                artworkUri = artwork?.optString("480x480")?.takeIf { it.isNotBlank() && it != "null" },
                trackCount = count,
                sourceType = SourceTypes.AUDIUS,
            )
        }
        out
    }

    override suspend fun getArtists(query: String): List<ArtistInfo> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val root = getJsonWithOutcome("/v1/users/search?query=$q&limit=10&app_name=${appName()}").json
        val arr = root?.optJSONArray("data") ?: return@withContext emptyList()
        val out = ArrayList<ArtistInfo>()
        for (i in 0 until arr.length()) {
            val u = arr.optJSONObject(i) ?: continue
            val pic = u.optJSONObject("profile_picture")
            out += ArtistInfo(
                key = "audius_artist_" + u.optString("id"),
                name = u.optString("name").ifBlank { u.optString("handle") },
                artworkUri = pic?.optString("480x480")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: pic?.optString("150x150")?.takeIf { it.isNotBlank() && it != "null" },
                trackCount = u.optInt("track_count", 0),
                sourceType = SourceTypes.AUDIUS,
            )
        }
        out
    }
}
