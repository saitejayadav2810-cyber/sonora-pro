package com.sonora.audio.data

import android.content.Context
import com.sonora.audio.remote.Http
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Synced lyrics (Phase 7): a local .lrc file sitting next to the audio
 * file wins; otherwise LRCLIB (lrclib.net) is queried with the same
 * fault isolation as every other network call (runCatching + timeouts,
 * failure = no lyrics, never an error state).
 */
object LyricsRepository {

    suspend fun load(context: Context, track: AudioTrack): List<LrcLine> =
        withContext(Dispatchers.IO) {
            // 1) Local adjacent .lrc
            val local = TagReader.localLrcFile(track)
            if (local != null) {
                val lines = runCatching { DspLogic.parseLrc(local.readText()) }.getOrDefault(emptyList())
                if (lines.isNotEmpty()) return@withContext lines
            }
            // 2) LRCLIB fallback
            if (track.title.isBlank()) return@withContext emptyList()
            val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
            val durationSec = if (track.durationMs > 0) track.durationMs / 1000 else 0
            val url = "https://lrclib.net/api/get?artist_name=${enc(track.artist)}" +
                "&track_name=${enc(track.title)}&album_name=${enc(track.album)}" +
                (if (durationSec > 0) "&duration=$durationSec" else "")
            val body = Http.getCancellable(url, timeoutSec = 10L) ?: return@withContext emptyList()
            val synced = runCatching { JSONObject(body).optString("syncedLyrics") }.getOrDefault("")
            if (synced.isBlank()) return@withContext emptyList()
            DspLogic.parseLrc(synced)
        }
}
