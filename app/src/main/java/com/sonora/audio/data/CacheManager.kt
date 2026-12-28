package com.sonora.audio.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Offline downloads (Phase 7; public storage in Music/Sonora).
 * Synchronizes download cache reads, guards per-track starts with unique tokens,
 * updates progress atomically, and offloads file/DB cleanups to IO.
 */
class CacheManager(
    context: Context,
    private val store: LocalStore,
    private val settings: SettingsStore,
) {
    private val appContext = context.applicationContext
    private val legacyDir = File(appContext.filesDir, "offline_cache")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client: OkHttpClient = com.sonora.audio.remote.Http.client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val activeTokens = ConcurrentHashMap<String, String>()
    private val doneCacheLock = Any()
    @Volatile private var doneCache: Map<String, CachedTrackInfo>? = null
    // Short-lived cache of content:// existence checks so queue building never blocks Main repeatedly.
    private val verifiedContentAt = ConcurrentHashMap<String, Long>()

    private val _progress = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** trackId -> percent for in-flight downloads. */
    val progress: StateFlow<Map<String, Int>> = _progress

    @Volatile var onChanged: (() -> Unit)? = null

    init {
        scope.launch { doneRecords() }
    }

    private fun notifyChanged() {
        val cb = onChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cb()
        } else {
            mainHandler.post { onChanged?.invoke() }
        }
    }

    enum class EnqueueResult {
        ENQUEUED, ALREADY_CACHED, ALREADY_DOWNLOADING, NOT_ALLOWED, WIFI_BLOCKED, FAILED,
    }

    private fun safeId(trackId: String): String =
        trackId.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun mimeTypeFor(track: AudioTrack): String {
        val mime = track.mimeType?.lowercase()
        if (!mime.isNullOrBlank() && mime.startsWith("audio/")) return mime
        return when (SonoraLogic.downloadFileName(track.title, track.mediaUri, track.mimeType)
            .substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
    }

    private fun isContentRef(ref: String): Boolean = ref.startsWith("content://")

    private fun storedExists(ref: String, allowCache: Boolean = true): Boolean {
        if (ref.isBlank()) return false
        if (isContentRef(ref)) {
            val now = System.currentTimeMillis()
            if (allowCache) {
                val cachedAt = verifiedContentAt[ref]
                if (cachedAt != null && now - cachedAt < 15_000L) return true
            }
            val exists = try {
                appContext.contentResolver.query(
                    Uri.parse(ref),
                    arrayOf(MediaStore.Audio.Media._ID),
                    null, null, null,
                )?.use { it.moveToFirst() } ?: false
            } catch (_: Throwable) {
                false
            }
            if (exists) verifiedContentAt[ref] = now else verifiedContentAt.remove(ref)
            return exists
        }
        return File(ref).exists()
    }

    private fun storedSize(rec: CachedTrackInfo): Long {
        if (isContentRef(rec.localPath)) {
            try {
                appContext.contentResolver.query(
                    Uri.parse(rec.localPath),
                    arrayOf(MediaStore.Audio.Media.SIZE),
                    null, null, null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val size = c.getLong(0)
                        if (size > 0) return size
                    }
                }
            } catch (_: Throwable) {
                // Fall through to the recorded size.
            }
            return rec.sizeBytes
        }
        val file = File(rec.localPath)
        return if (file.exists()) file.length() else rec.sizeBytes
    }

    private fun deleteStored(ref: String) {
        if (ref.isBlank()) return
        verifiedContentAt.remove(ref)
        try {
            if (isContentRef(ref)) {
                appContext.contentResolver.delete(Uri.parse(ref), null, null)
            } else {
                File(ref).delete()
                File("$ref.part").delete()
            }
        } catch (_: Throwable) {
            // Best-effort cleanup; the record update still proceeds.
        }
    }

    private fun doneRecords(): Map<String, CachedTrackInfo> =
        doneCache ?: synchronized(doneCacheLock) {
            doneCache ?: store.cachedTracks()
                .filter { it.status == CachedTrackInfo.STATUS_DONE }
                .associateBy { it.trackId }
                .also { doneCache = it }
        }

    private fun invalidateDoneCache() {
        synchronized(doneCacheLock) {
            doneCache = null
        }
        verifiedContentAt.clear()
    }

    fun isCached(trackId: String): Boolean {
        val rec = doneRecords()[trackId] ?: return false
        return storedExists(rec.localPath)
    }

    /** Local URI to play instead of the stream URL, when downloaded. */
    fun cachedUri(track: AudioTrack): String? {
        val rec = doneRecords()[track.id] ?: return null
        if (!storedExists(rec.localPath)) return null
        return if (isContentRef(rec.localPath)) {
            rec.localPath
        } else {
            Uri.fromFile(File(rec.localPath)).toString()
        }
    }

    fun reconcileStaleDownloads() {
        scope.launch {
            var changed = false
            val stale = store.cachedTracks().filter {
                it.status == CachedTrackInfo.STATUS_DOWNLOADING &&
                    !activeCalls.containsKey(it.trackId) &&
                    !activeTokens.containsKey(it.trackId)
            }
            stale.forEach { rec ->
                deleteStored(rec.localPath)
                store.upsertCached(rec.copy(status = CachedTrackInfo.STATUS_FAILED, progress = 0))
                DiagLog.log("cache", "reconciled interrupted download: ${rec.trackId}")
                changed = true
            }
            if (migrateLegacyDownloads()) changed = true
            if (changed) {
                invalidateDoneCache()
                notifyChanged()
            }
        }
    }

    private fun migrateLegacyDownloads(): Boolean {
        var changed = false
        val legacy = store.cachedTracks().filter {
            it.status == CachedTrackInfo.STATUS_DONE &&
                !isContentRef(it.localPath) &&
                File(it.localPath).exists()
        }
        legacy.forEach { rec ->
            val file = File(rec.localPath)
            val payload = store.trackPayload(rec.trackId)
            val track = payload ?: AudioTrack(
                id = rec.trackId,
                title = file.nameWithoutExtension.ifBlank { "Sonora song" },
                mediaUri = rec.localPath,
                mimeType = mimeTypeFor(
                    AudioTrack(id = rec.trackId, title = file.name, mediaUri = rec.localPath),
                ),
            )
            val target = insertPublicItem(track)
            if (target == null) {
                DiagLog.log("cache", "legacy download migration failed (no public item): ${rec.trackId}")
                return@forEach
            }
            try {
                openOutput(target).use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                }
                publishPublicItem(target, track)
                store.upsertCached(
                    rec.copy(localPath = target, sizeBytes = file.length(), progress = 100),
                )
                file.delete()
                DiagLog.log("cache", "migrated download to Music/Sonora: ${track.title}")
                changed = true
            } catch (t: Throwable) {
                deleteStored(target)
                DiagLog.log("cache", "legacy download migration failed: ${rec.trackId} — ${t.message}")
            }
        }
        return changed
    }

    fun isDownloading(trackId: String): Boolean =
        activeCalls.containsKey(trackId) || activeTokens.containsKey(trackId)

    private fun onWifi(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = try {
            cm.getNetworkCapabilities(cm.activeNetwork)
        } catch (_: Throwable) { null } ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun enqueue(track: AudioTrack): EnqueueResult {
        if (!DspLogic.cacheAllowed(track)) {
            DiagLog.log("cache", "Refused (source does not allow download): ${track.title}")
            return EnqueueResult.NOT_ALLOWED
        }
        if (track.mediaUri.toHttpUrlOrNull() == null) {
            DiagLog.log("cache", "Refused (invalid URL): ${track.title}")
            return EnqueueResult.FAILED
        }
        if (isCached(track.id)) return EnqueueResult.ALREADY_CACHED
        val token = UUID.randomUUID().toString()
        if (activeTokens.putIfAbsent(track.id, token) != null) {
            return EnqueueResult.ALREADY_DOWNLOADING
        }
        if (settings.wifiOnlyCache && !onWifi()) {
            activeTokens.remove(track.id, token)
            DiagLog.log("cache", "Deferred (Wi-Fi only, not on Wi-Fi): ${track.title}")
            return EnqueueResult.WIFI_BLOCKED
        }
        notifyChanged()
        scope.launch {
            try {
                store.saveTrackPayload(track)
                if (activeTokens[track.id] != token) return@launch
                store.cachedTrack(track.id)?.let { old ->
                    if (old.status != CachedTrackInfo.STATUS_DONE || !storedExists(old.localPath, allowCache = false)) {
                        deleteStored(old.localPath)
                    }
                }
                if (activeTokens[track.id] != token) return@launch
                val target = insertPublicItem(track)
                if (target == null) {
                    store.upsertCached(
                        CachedTrackInfo(
                            trackId = track.id, localPath = "", format = track.codecLabel,
                            status = CachedTrackInfo.STATUS_FAILED, progress = 0,
                            cachedAt = System.currentTimeMillis(),
                        ),
                    )
                    DiagLog.log("cache", "Failed to create public download item: ${track.title}")
                    return@launch
                }
                if (activeTokens[track.id] != token) {
                    deleteStored(target)
                    return@launch
                }
                store.upsertCached(
                    CachedTrackInfo(
                        trackId = track.id, localPath = target, format = track.codecLabel,
                        status = CachedTrackInfo.STATUS_DOWNLOADING, progress = 0,
                        cachedAt = System.currentTimeMillis(),
                    ),
                )
                notifyChanged()
                download(track, target, token)
            } finally {
                activeTokens.remove(track.id, token)
                invalidateDoneCache()
                notifyChanged()
            }
        }
        return EnqueueResult.ENQUEUED
    }

    /** Creates the public Music/Sonora item and returns its stored reference. */
    private fun insertPublicItem(track: AudioTrack): String? {
        val displayName = SonoraLogic.downloadFileName(track.title, track.mediaUri, track.mimeType)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeTypeFor(track))
                    put(MediaStore.Audio.Media.RELATIVE_PATH, SonoraLogic.PUBLIC_DOWNLOAD_RELATIVE_PATH)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                    put(MediaStore.Audio.Media.TITLE, track.title)
                    put(MediaStore.Audio.Media.ARTIST, track.artist)
                    put(MediaStore.Audio.Media.ALBUM, track.album)
                    if (track.durationMs > 0) put(MediaStore.Audio.Media.DURATION, track.durationMs)
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                }
                appContext.contentResolver.insert(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values,
                )?.toString()
            } else {
                @Suppress("DEPRECATION")
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val dir = File(musicDir, "Sonora")
                if (!dir.exists() && !dir.mkdirs()) return null
                var candidate = File(dir, displayName)
                if (candidate.exists()) {
                    val stem = displayName.substringBeforeLast('.')
                    val ext = displayName.substringAfterLast('.', "")
                    var suffix = 1
                    while (candidate.exists() && suffix < 100) {
                        val alt = if (ext.isNotEmpty()) "${stem}_$suffix.$ext" else "${stem}_$suffix"
                        candidate = File(dir, alt)
                        suffix++
                    }
                }
                candidate.absolutePath
            }
        } catch (t: Throwable) {
            DiagLog.log("cache", "public download item failed: ${track.title} — ${t.message}")
            null
        }
    }

    private fun openOutput(target: String): OutputStream =
        if (isContentRef(target)) {
            appContext.contentResolver.openOutputStream(Uri.parse(target), "w")
                ?: throw IllegalStateException("Cannot open download item")
        } else {
            FileOutputStream(File(target))
        }

    private fun publishPublicItem(target: String, track: AudioTrack) {
        if (isContentRef(target)) {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                appContext.contentResolver.update(Uri.parse(target), values, null, null)
            }
        } else {
            MediaScannerConnection.scanFile(
                appContext, arrayOf(target), arrayOf(mimeTypeFor(track)), null,
            )
        }
    }

    private fun download(track: AudioTrack, target: String, token: String) {
        var call: Call? = null
        try {
            val httpUrl = track.mediaUri.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid stream URL")
            val request = Request.Builder().url(httpUrl)
                .header("User-Agent", "SonoraPro/1.2 (Android)")
                .build()
            call = client.newCall(request)
            activeCalls[track.id] = call
            if (activeTokens[track.id] != token) {
                call.cancel()
                deleteStored(target)
                return
            }
            var readTotal = 0L
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                val body = resp.body
                val total = body.contentLength()
                body.byteStream().use { input ->
                    openOutput(target).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var lastPct = -1
                        while (true) {
                            if (activeTokens[track.id] != token) {
                                call.cancel()
                                throw java.io.IOException("Cancelled")
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            readTotal += n
                            if (total > 0) {
                                val pct = (readTotal * 100 / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    _progress.update { it + (track.id to pct) }
                                    if (pct % 10 == 0 || pct == 100) {
                                        store.upsertCached(
                                            CachedTrackInfo(
                                                trackId = track.id, localPath = target,
                                                sizeBytes = readTotal, format = track.codecLabel,
                                                status = CachedTrackInfo.STATUS_DOWNLOADING,
                                                progress = pct, cachedAt = System.currentTimeMillis(),
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (activeTokens[track.id] != token) {
                deleteStored(target)
                return
            }
            publishPublicItem(target, track)
            val finalSize = if (readTotal > 0) readTotal else storedSize(
                CachedTrackInfo(trackId = track.id, localPath = target),
            )
            store.upsertCached(
                CachedTrackInfo(
                    trackId = track.id, localPath = target,
                    sizeBytes = finalSize, format = track.codecLabel,
                    status = CachedTrackInfo.STATUS_DONE, progress = 100,
                    cachedAt = System.currentTimeMillis(),
                ),
            )
            DiagLog.log("cache", "Downloaded to Music/Sonora: ${track.title} ($finalSize bytes)")
        } catch (t: Throwable) {
            deleteStored(target)
            if (activeTokens[track.id] == token) {
                store.upsertCached(
                    CachedTrackInfo(
                        trackId = track.id, localPath = target, format = track.codecLabel,
                        status = CachedTrackInfo.STATUS_FAILED, progress = 0,
                        cachedAt = System.currentTimeMillis(),
                    ),
                )
            }
            DiagLog.log("cache", "Failed: ${track.title} — ${t.message}")
        } finally {
            if (call != null) activeCalls.remove(track.id, call) else activeCalls.remove(track.id)
            _progress.update { it - track.id }
            invalidateDoneCache()
            notifyChanged()
        }
    }

    fun cancel(trackId: String) {
        activeTokens.remove(trackId)
        activeCalls.remove(trackId)?.cancel()
        _progress.update { it - trackId }
    }

    fun remove(trackId: String) {
        cancel(trackId)
        scope.launch {
            store.cachedTrack(trackId)?.let { deleteStored(it.localPath) }
            legacyDir.listFiles()?.filter { it.name.startsWith(safeId(trackId)) }
                ?.forEach { it.delete() }
            store.deleteCached(trackId)
            invalidateDoneCache()
            notifyChanged()
        }
    }

    fun totalSizeBytes(): Long =
        store.cachedTracks()
            .filter { it.status == CachedTrackInfo.STATUS_DONE }
            .sumOf { storedSize(it) }

    fun clearAll() {
        val ids = activeTokens.keys.toList() + activeCalls.keys.toList()
        ids.forEach { cancel(it) }
        scope.launch {
            store.cachedTracks().forEach { deleteStored(it.localPath) }
            legacyDir.listFiles()?.forEach { it.delete() }
            store.clearCached()
            invalidateDoneCache()
            notifyChanged()
        }
    }
}
