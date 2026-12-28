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
    private const val MAX_JSON_BODY_BYTES = 6L * 1024L * 1024L

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun clientForTimeout(timeoutSec: Long): OkHttpClient =
        if (timeoutSec == 20L) client else client.newBuilder()
            .callTimeout(timeoutSec, TimeUnit.SECONDS).build()

    private fun readBodyLimited(resp: okhttp3.Response): String? {
        if (!resp.isSuccessful) return null
        val body: okhttp3.ResponseBody? = resp.body
        if (body == null) return null
        if (body.contentLength() > MAX_JSON_BODY_BYTES) return null
        return body.byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_JSON_BODY_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    /** GET returning the body, or null on any failure (never throws). */
    fun get(url: String, timeoutSec: Long = 15): String? {
        val c = if (timeoutSec == 15L) client else clientForTimeout(timeoutSec)
        return try {
            val req = Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.2 (Android)")
                .build()
            c.newCall(req).execute().use { resp -> readBodyLimited(resp) }
        } catch (_: Throwable) {
            null
        }
    }

    /** GET returning (httpCode, body); httpCode -1 means a transport failure. */
    fun getWithCode(url: String): Pair<Int, String?> {
        return try {
            val req = Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.2 (Android)")
                .build()
            client.newCall(req).execute().use { resp ->
                resp.code to readBodyLimited(resp)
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
    suspend fun getWithCodeCancellable(
        url: String,
        timeoutSec: Long = 20L,
    ): Pair<Int, String?> = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val req = try {
            Request.Builder().url(url)
                .header("User-Agent", "SonoraPro/1.2 (Android)")
                .build()
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(-1 to null) { }
            return@suspendCancellableCoroutine
        }
        val call = clientForTimeout(timeoutSec).newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (cont.isActive) cont.resume(-1 to null) { }
            }

            override fun onResponse(call: okhttp3.Call, resp: okhttp3.Response) {
                if (!cont.isActive) {
                    try { resp.close() } catch (_: Throwable) {}
                    return
                }
                val result = try {
                    resp.use { it.code to readBodyLimited(it) }
                } catch (_: Throwable) {
                    -1 to null
                }
                if (cont.isActive) cont.resume(result) { }
            }
        })
    }

    /** Cancellable body GET (null on any failure), for metadata-style fetches. */
    suspend fun getCancellable(url: String, timeoutSec: Long = 20L): String? {
        val (code, body) = getWithCodeCancellable(url, timeoutSec)
        return if (code in 200..299) body else null
    }
}
