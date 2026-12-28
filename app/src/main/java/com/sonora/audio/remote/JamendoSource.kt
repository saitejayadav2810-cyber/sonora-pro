package com.sonora.audio.remote

import com.sonora.audio.BuildConstants
import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Jamendo source. Graceful key handling (spec): when JAMENDO_CLIENT_ID
 * is blank the source makes NO network calls, never throws, and simply
 * returns empty results; Settings shows "API key not configured".
 */
class JamendoSource : MusicSource {
    override val sourceType: String = SourceTypes.JAMENDO

    @Volatile override var lastError: String? = null
        private set

    @Volatile override var lastSearchError: String? = null
        private set

    fun isConfigured(): Boolean = SonoraLogic.jamendoEnabled(BuildConstants.JAMENDO_CLIENT_ID)

    private fun mapTrack(j: JSONObject): AudioTrack? =
        com.sonora.audio.data.DtoMappers.jamendoTrack(j)

    private data class FetchOutcome(val tracks: List<AudioTrack>, val error: String?)

    private suspend fun fetchWithOutcome(path: String): FetchOutcome {
        if (!isConfigured()) return FetchOutcome(emptyList(), null) // blank key: short-circuit, no call
        val sep = if (path.contains('?')) "&" else "?"
        val key = URLEncoder.encode(BuildConstants.JAMENDO_CLIENT_ID, "UTF-8")
        val url = "https://api.jamendo.com/v3.0/$path${sep}client_id=$key&format=json"
        // v1.1.9: cancellable like the other sources (AUDIT P1-4).
        val (code, body) = Http.getWithCodeCancellable(url)
        if (code !in 200..299 || body == null) {
            return FetchOutcome(emptyList(), "Jamendo request failed (HTTP $code)")
        }
        val arr = try { JSONObject(body).optJSONArray("results") } catch (_: Throwable) {
            return FetchOutcome(emptyList(), "Jamendo reply unreadable")
        } ?: return FetchOutcome(emptyList(), null)
        val out = ArrayList<AudioTrack>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { mapTrack(it)?.let { t -> if (t.mediaUri.isNotBlank()) out += t } }
        }
        return FetchOutcome(out, null)
    }

    override suspend fun search(query: String): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (!isConfigured()) {
            lastSearchError = null
            return@withContext emptyList()
        }
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val outcome = fetchWithOutcome("tracks/?search=$q&limit=20")
        lastSearchError = outcome.error
        outcome.tracks
    }

    override suspend fun getTrending(): List<AudioTrack> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext emptyList()
        val outcome = fetchWithOutcome("tracks/?order=popularity_total&limit=20")
        lastError = outcome.error
        outcome.tracks
    }

    override suspend fun getTrack(id: String): AudioTrack? = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext null
        val raw = URLEncoder.encode(id.removePrefix("jamendo_"), "UTF-8")
        val outcome = fetchWithOutcome("tracks/?id=$raw&limit=1")
        if (outcome.error != null) lastError = outcome.error
        outcome.tracks.firstOrNull()
    }

    override fun getStreamUrl(track: AudioTrack): String = track.mediaUri

    override suspend fun getAlbums(query: String): List<AlbumInfo> =
        search(query).groupBy { it.album.lowercase() }.values.map { group ->
            val first = group.first()
            AlbumInfo(
                key = "jamendo_album_" + first.album.lowercase(), name = first.album,
                artist = first.artist, artworkUri = first.artworkUri,
                trackCount = group.size, sourceType = SourceTypes.JAMENDO,
            )
        }

    override suspend fun getArtists(query: String): List<ArtistInfo> =
        search(query).groupBy { it.artist.lowercase() }.values.map { group ->
            val first = group.first()
            ArtistInfo(
                key = "jamendo_artist_" + first.artist.lowercase(), name = first.artist,
                artworkUri = first.artworkUri, trackCount = group.size,
                sourceType = SourceTypes.JAMENDO,
            )
        }
}
