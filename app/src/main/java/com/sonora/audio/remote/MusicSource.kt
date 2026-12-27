package com.sonora.audio.remote

import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Common catalog interface (Phase 5): every source — local, Internet
 * Archive, Jamendo, Audius — implements the same contract and maps its
 * results into the unified [AudioTrack] model.
 */
interface MusicSource {
    val sourceType: String
    /** Most recent failure description for UI status lines, or null when healthy. */
    val lastError: String? get() = null
    /**
     * v1.1.9 (AUDIT P1-4): error state from the SEARCH path only.
     * The shared [lastError] is written by every operation
     * (trending, detail fetches, context queues), so a status line
     * read after a search could describe a different request.
     * Sources with real search traffic override this with a field
     * that only their search entry points write.
     */
    val lastSearchError: String? get() = lastError
    suspend fun search(query: String): List<AudioTrack>
    suspend fun getTrending(): List<AudioTrack>
    suspend fun getTrack(id: String): AudioTrack?
    fun getStreamUrl(track: AudioTrack): String
    suspend fun getAlbums(query: String): List<AlbumInfo>
    suspend fun getArtists(query: String): List<ArtistInfo>
}

/**
 * Shared HTTP client: 10s connect / 15s read timeouts per spec, one
 * instance for the whole app. JSON parsing is done with org.json at
 * each source (the manual pipeline cannot run the kotlinx-serialization
 * compiler plugin — see README deviations).
 */
object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** GET returning the body, or null on any failure (never throws). */
    fun get(url: String, timeoutSec: Long = 15): String? {
        val c = if (timeoutSec == 15L) client else client.newBuilder()
            .callTimeout(timeoutSec, TimeUnit.SECONDS).build()
        return try {
            val req = Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.1 (Android)")
                .build()
            c.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** GET returning (httpCode, body); httpCode -1 means a transport failure. */
    fun getWithCode(url: String): Pair<Int, String?> {
        return try {
            val req = Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.1 (Android)")
                .build()
            client.newCall(req).execute().use { resp ->
                resp.code to (if (resp.isSuccessful) resp.body?.string() else null)
            }
        } catch (_: Throwable) {
            -1 to null
        }
    }

    /**
     * v1.1.9 (AUDIT P1-4): cancellable variant — cancelling the
     * calling coroutine cancels the in-flight OkHttp call, so a
     * superseded search stops consuming the network (and stop
     * writing shared source state) instead of running to its
     * timeout behind the new query.
     */
    suspend fun getWithCodeCancellable(url: String): Pair<Int, String?> =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val req = Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.1 (Android)")
                .build()
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resume(-1 to null) { }
                }

                override fun onResponse(call: okhttp3.Call, resp: okhttp3.Response) {
                    val result = try {
                        resp.use {
                            it.code to (if (it.isSuccessful) it.body?.string() else null)
                        }
                    } catch (_: Throwable) {
                        -1 to null
                    }
                    if (cont.isActive) cont.resume(result) { }
                }
            })
        }

    /** Cancellable body GET (null on any failure), for metadata-style fetches. */
    suspend fun getCancellable(url: String): String? {
        val (code, body) = getWithCodeCancellable(url)
        return if (code in 200..299) body else null
    }
}
