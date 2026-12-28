package com.sonora.audio.remote

import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DtoMappers
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Internet Archive source (no API key) with bounded LRU caches,
 * single-flight metadata coalescing, Semaphore-bounded concurrency,
 * and race-free per-call error reporting.
 */
class ArchiveSource : MusicSource {
    override val sourceType: String = SourceTypes.ARCHIVE

    @Volatile override var lastError: String? = null
        private set

    /** v1.1.9 (AUDIT P1-4): written ONLY by [search] — see MusicSource. */
    @Volatile override var lastSearchError: String? = null
        private set

    private data class ItemInfo(
        val identifier: String,
        val title: String,
        val creator: String,
        val songCount: Int,
    )

    private companion object {
        const val SEARCH_CACHE_CAP = 30
        const val ITEM_CACHE_CAP = 200
        const val META_CACHE_CAP = 150
        const val METADATA_CONCURRENCY = 6

        fun <V> lruMap(maxEntries: Int): MutableMap<String, V> =
            object : LinkedHashMap<String, V>(32, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
                    size > maxEntries
            }
    }

    private val searchCache = lruMap<List<AudioTrack>>(SEARCH_CACHE_CAP)
    private val itemCache = lruMap<ItemInfo>(ITEM_CACHE_CAP)
    private val metadataCache = lruMap<JSONObject>(META_CACHE_CAP)
    private val metadataSem = Semaphore(METADATA_CONCURRENCY)
    private val metadataLocks = ConcurrentHashMap<String, Mutex>()

    private fun cachedSearch(key: String): List<AudioTrack>? =
        synchronized(searchCache) { searchCache[key] }

    private fun putSearch(key: String, tracks: List<AudioTrack>) {
        synchronized(searchCache) { searchCache[key] = tracks }
    }

    private fun cachedItem(identifier: String): ItemInfo? =
        synchronized(itemCache) { itemCache[identifier] }

    private fun putItem(identifier: String, info: ItemInfo) {
        synchronized(itemCache) { itemCache[identifier] = info }
    }

    override suspend fun search(query: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        val key = clean.lowercase()
        cachedSearch(key)?.let {
            lastSearchError = null
            return@withContext it
        }
        val (results, err) = runSearch(clean)
        if (err == null) putSearch(key, results)
        lastSearchError = err
        results
    }

    private data class DocsOutcome(
        val docs: List<Triple<String, String, String>>,
        val error: String?,
    )

    private suspend fun runSearch(query: String): Pair<List<AudioTrack>, String?> {
        // Stage 1: title matches (movie OSTs, named collections).
        val titleOut = fetchDocs(SonoraLogic.archiveTitleQuery(query), limit = 20, sortByDownloads = false)
        // Stage 2: full-text widening when the title stage is thin.
        val fullOut = if (titleOut.docs.size < 5) {
            fetchDocs(SonoraLogic.archiveFullTextQuery(query), limit = 20, sortByDownloads = false)
        } else DocsOutcome(emptyList(), null)
        var docs = (titleOut.docs + fullOut.docs).distinctBy { it.first }
        var error = if (docs.isEmpty()) (titleOut.error ?: fullOut.error) else null
        // Stage 3: loose OR fallback only when nothing was found at all.
        if (SonoraLogic.archiveShouldFallback(docs.size) && error == null) {
            DiagLog.log("Archive", "strict search empty for '$query', trying keyword fallback")
            val fb = fetchDocs(SonoraLogic.archiveFallbackQuery(query), limit = 20, sortByDownloads = true)
            docs = fb.docs
            if (docs.isEmpty()) error = fb.error
        }
        if (docs.isEmpty()) {
            DiagLog.log("Archive", "no documents for '$query'")
            return emptyList<AudioTrack>() to error
        }
        return mapDocsBounded(docs) to null
    }

    /** One advancedsearch call; returns (identifier, title, creator) triples plus per-call error. */
    private suspend fun fetchDocs(
        q: String,
        limit: Int,
        sortByDownloads: Boolean,
    ): DocsOutcome {
        val enc = URLEncoder.encode(q, "UTF-8")
        var url = "https://archive.org/advancedsearch.php?q=$enc" +
            "&fl[]=identifier&fl[]=title&fl[]=creator&rows=$limit&output=json"
        if (sortByDownloads) url += "&sort[]=downloads+desc"
        val (code, body) = Http.getWithCodeCancellable(url)
        if (code !in 200..299 || body == null) {
            DiagLog.log("Archive", "advancedsearch HTTP $code for query: $q")
            return DocsOutcome(emptyList(), "Archive search failed (HTTP $code)")
        }
        val docs = try {
            JSONObject(body).getJSONObject("response").getJSONArray("docs")
        } catch (e: Throwable) {
            DiagLog.log("Archive", "advancedsearch parse failed: ${e.message}")
            return DocsOutcome(emptyList(), "Archive search reply unreadable")
        }
        val out = ArrayList<Triple<String, String, String>>()
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val id = d.optString("identifier")
            if (id.isBlank()) continue
            out += Triple(
                id,
                d.optString("title").ifBlank { id },
                d.optString("creator").ifBlank { "Internet Archive" },
            )
        }
        return DocsOutcome(out, null)
    }

    /** Metadata mapping with sliding-window Semaphore concurrency (6 in flight). */
    private suspend fun mapDocsBounded(docs: List<Triple<String, String, String>>): List<AudioTrack> =
        coroutineScope {
            docs.map { (id, title, creator) ->
                async {
                    metadataSem.withPermit {
                        trackFromMetadata(id, title, creator)
                    }
                }
            }.awaitAll().filterNotNull()
        }

    private suspend fun trackFromMetadata(identifier: String, title: String, creator: String): AudioTrack? {
        val root = metadata(identifier) ?: run {
            delay(300)
            metadata(identifier)
        } ?: run {
            DiagLog.log("Archive", "metadata fetch failed for $identifier")
            return null
        }
        val track = DtoMappers.archiveTrack(root, identifier, title, creator)
        if (track == null) {
            DiagLog.log("Archive", "item dropped $identifier: ${DtoMappers.archiveDropReason(root)}")
        } else {
            putItem(
                identifier,
                ItemInfo(
                    identifier = identifier,
                    title = title,
                    creator = creator,
                    songCount = DtoMappers.archiveSongCount(root),
                ),
            )
        }
        return track
    }

    /** Single-flight per-identifier metadata fetch backed by bounded LRU cache. */
    private suspend fun metadata(identifier: String): JSONObject? {
        val cleanId = identifier.trim()
        if (cleanId.isEmpty() || cleanId == "." || cleanId == ".." || cleanId.contains('/') || cleanId.contains('\\')) {
            return null
        }
        synchronized(metadataCache) { metadataCache[cleanId] }?.let { return it }
        val lock = metadataLocks.getOrPut(cleanId) { Mutex() }
        return try {
            lock.withLock {
                synchronized(metadataCache) { metadataCache[cleanId] }?.let { return@withLock it }
                val encId = URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20")
                val body = Http.getCancellable("https://archive.org/metadata/$encId") ?: return@withLock null
                val root = try { JSONObject(body) } catch (_: Throwable) { return@withLock null }
                synchronized(metadataCache) { metadataCache[cleanId] = root }
                root
            }
        } finally {
            if (!lock.isLocked) metadataLocks.remove(cleanId, lock)
        }
    }

    /** Home carousel: most-downloaded public-domain classics. */
    override suspend fun getTrending(): List<AudioTrack> = withContext(Dispatchers.IO) {
        val out = fetchDocs(
            "mediatype:audio AND subject:(classical) AND -subject:(podcast)",
            limit = 10, sortByDownloads = true,
        )
        lastError = out.error
        mapDocsBounded(out.docs)
    }

    override suspend fun getTrack(id: String): AudioTrack? = withContext(Dispatchers.IO) {
        val stripped = id.removePrefix("archive_")
        val tail = stripped.substringAfterLast('_', "")
        if (tail.toIntOrNull() != null && stripped.contains('_')) {
            val baseId = stripped.substringBeforeLast('_')
            albumTracks(baseId).firstOrNull { it.id == id }?.let { return@withContext it }
        }
        trackFromMetadata(stripped, stripped, "Internet Archive")
    }

    override fun getStreamUrl(track: AudioTrack): String = track.mediaUri

    /** Item-level albums derived from the (cached) search — no extra network pass. */
    override suspend fun getAlbums(query: String): List<AlbumInfo> =
        search(query).map {
            AlbumInfo(
                key = "archive_album_" + it.id, name = it.title, artist = it.artist,
                artworkUri = it.artworkUri, trackCount = 1, sourceType = SourceTypes.ARCHIVE,
            )
        }

    override suspend fun getArtists(query: String): List<ArtistInfo> =
        search(query).map {
            ArtistInfo(
                key = "archive_artist_" + it.artist.lowercase(), name = it.artist,
                artworkUri = it.artworkUri, trackCount = 1, sourceType = SourceTypes.ARCHIVE,
            )
        }.distinctBy { it.key }

    // ---------- v1.1.1: multi-song items as albums / playlists ----------

    /** Playlists among the items a search surfaced (>= 3 unique songs each). */
    suspend fun playlists(query: String): List<AlbumInfo> {
        val tracks = search(query) // populates itemCache via the shared network pass
        val out = ArrayList<AlbumInfo>()
        for (track in tracks) {
            val info = cachedItem(track.id.removePrefix("archive_")) ?: continue
            if (!SonoraLogic.isPlaylistSongCount(info.songCount)) continue
            out += AlbumInfo(
                key = "archive_playlist_" + info.identifier,
                name = info.title,
                artist = info.creator,
                artworkUri = "https://archive.org/services/img/" + info.identifier,
                trackCount = info.songCount,
                sourceType = SourceTypes.ARCHIVE,
            )
        }
        return out
    }

    /** All songs of one Archive item as playable tracks (album detail). */
    suspend fun albumTracks(identifier: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        val root = metadata(identifier) ?: return@withContext emptyList()
        val info = cachedItem(identifier)
        DtoMappers.archiveAlbumTracks(
            root, identifier,
            info?.title ?: identifier,
            info?.creator ?: "Internet Archive",
        )
    }

    /** Home section: movie soundtrack playlists, most downloaded first. */
    suspend fun teluguMoviePlaylists(
        archiveQuery: String = SonoraLogic.TELUGU_PLAYLIST_QUERY,
    ): List<AlbumInfo> = withContext(Dispatchers.IO) {
        val outcome = fetchDocs(archiveQuery, limit = 15, sortByDownloads = true)
        lastError = outcome.error
        mapDocsBounded(outcome.docs)
        val out = ArrayList<AlbumInfo>()
        for ((id, title, creator) in outcome.docs) {
            val info = cachedItem(id) ?: continue
            if (!SonoraLogic.isPlaylistSongCount(info.songCount)) continue
            out += AlbumInfo(
                key = "archive_playlist_$id",
                name = title,
                artist = creator,
                artworkUri = "https://archive.org/services/img/$id",
                trackCount = info.songCount,
                sourceType = SourceTypes.ARCHIVE,
            )
        }
        out
    }
}
