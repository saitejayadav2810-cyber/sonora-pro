package com.sonora.audio.data

import java.net.URLEncoder

/**
 * Pure logic for Sonora — no Android imports, so every function here is
 * covered by plain JUnit tests (run_tests-sonora.sh). UI, scanner and
 * network code call into this object instead of re-implementing rules.
 */
object SonoraLogic {

    // ---------- duration filter (spec: default skip files < 30s) ----------

    fun passesDurationFilter(durationMs: Long, minDurationSec: Int): Boolean {
        if (minDurationSec <= 0) return true
        return durationMs >= minDurationSec * 1000L
    }

    fun filterByDuration(tracks: List<AudioTrack>, minDurationSec: Int): List<AudioTrack> =
        tracks.filter { passesDurationFilter(it.durationMs, minDurationSec) }

    // ---------- supported formats ----------

    val SUPPORTED_MIMES = setOf(
        "audio/flac", "audio/x-flac", "audio/wav", "audio/x-wav", "audio/wave",
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac",
        "audio/mpeg", "audio/mp3", "audio/ogg", "audio/opus", "audio/x-opus",
    )
    val SUPPORTED_EXTS = setOf("flac", "wav", "alac", "mp3", "ogg", "opus", "m4a")

    fun isSupported(mimeType: String?, pathOrUri: String?): Boolean {
        if (mimeType != null && mimeType.lowercase() in SUPPORTED_MIMES) return true
        val ext = pathOrUri?.substringAfterLast('.', "")?.substringBefore('?')?.lowercase()
        return ext in SUPPORTED_EXTS
    }

    fun codecLabel(mimeType: String?, mediaUri: String): String {
        val m = mimeType?.lowercase().orEmpty()
        return when {
            "flac" in m -> "FLAC"
            "wav" in m || "wave" in m -> "WAV"
            "mpeg" in m || "mp3" in m -> "MP3"
            "ogg" in m -> "OGG"
            "opus" in m -> "OPUS"
            "mp4" in m || "m4a" in m || "aac" in m -> "M4A"
            else -> when (mediaUri.substringAfterLast('.', "").substringBefore('?').lowercase()) {
                "flac" -> "FLAC"; "wav" -> "WAV"; "mp3" -> "MP3"; "ogg" -> "OGG"
                "opus" -> "OPUS"; "m4a" -> "M4A"; "alac" -> "ALAC"
                else -> "AUDIO"
            }
        }
    }

    // ---------- formatting ----------

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0:00"
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Live format badge text, e.g. "FLAC • 96 kHz / 24-bit • 921 kbps". */
    fun formatBadge(track: AudioTrack): String {
        val parts = mutableListOf(track.codecLabel)
        if (track.sampleRateHz > 0) {
            val khz = track.sampleRateHz / 1000.0
            val rate = if (khz == khz.toLong().toDouble()) "${khz.toLong()} kHz" else "%.1f kHz".format(khz)
            parts += if (track.bitDepth > 0) "$rate / ${track.bitDepth}-bit" else rate
        } else if (track.bitDepth > 0) {
            parts += "${track.bitDepth}-bit"
        }
        if (track.bitrateKbps > 0) parts += "${track.bitrateKbps} kbps"
        return parts.joinToString(" • ")
    }

    // ---------- sorting (Library sort menu) ----------

    enum class SortMode { TITLE, ARTIST, DATE_ADDED, DURATION }

    fun sortTracks(tracks: List<AudioTrack>, mode: SortMode): List<AudioTrack> = when (mode) {
        SortMode.TITLE -> tracks.sortedBy { it.title.lowercase() }
        SortMode.ARTIST -> tracks.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
        SortMode.DATE_ADDED -> tracks.sortedByDescending { it.dateAddedSec }
        SortMode.DURATION -> tracks.sortedByDescending { it.durationMs }
    }

    // ---------- local search grouping ----------

    data class SearchGroups(
        val tracks: List<AudioTrack>,
        val albums: List<AlbumInfo>,
        val artists: List<ArtistInfo>,
    )

    fun matches(query: String, vararg fields: String?): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        return fields.any { it?.lowercase()?.contains(q) == true }
    }

    fun groupLocal(tracks: List<AudioTrack>): Pair<List<AlbumInfo>, List<ArtistInfo>> {
        val albums = tracks.groupBy { it.album.lowercase() + "|" + it.albumArtist.ifEmpty { it.artist }.lowercase() }
            .values.map { group ->
                val first = group.first()
                AlbumInfo(
                    key = "local_album_" + first.album.lowercase() + "|" + first.artist.lowercase(),
                    name = first.album,
                    artist = first.albumArtist.ifEmpty { first.artist },
                    artworkUri = first.artworkUri,
                    trackCount = group.size,
                )
            }.sortedBy { it.name.lowercase() }
        val artists = tracks.groupBy { it.artist.lowercase() }
            .values.map { group ->
                val first = group.first()
                ArtistInfo(
                    key = "local_artist_" + first.artist.lowercase(),
                    name = first.artist,
                    artworkUri = first.artworkUri,
                    trackCount = group.size,
                )
            }.sortedBy { it.name.lowercase() }
        return albums to artists
    }

    fun searchLocal(query: String, tracks: List<AudioTrack>): SearchGroups {
        val hit = tracks.filter { matches(query, it.title, it.artist, it.album, it.albumArtist) }
        val (albums, artists) = groupLocal(hit)
        return SearchGroups(hit, albums, artists)
    }

    fun foldersOf(tracks: List<AudioTrack>): List<Pair<String, List<AudioTrack>>> =
        tracks.groupBy { it.folderPath.ifEmpty { "Unknown folder" } }
            .entries.sortedBy { it.key.lowercase() }
            .map { it.key to it.value }

    // ---------- queue persistence (spec: restore after process death) ----------

    /** Serializes queue order + current index + position into one string. */
    fun serializeQueue(trackIds: List<String>, currentIndex: Int, positionMs: Long): String {
        val sb = StringBuilder("v1|")
        sb.append(currentIndex).append('|').append(positionMs).append('|')
        sb.append(trackIds.joinToString(",") { URLEncoder.encode(it, "UTF-8") })
        return sb.toString()
    }

    data class RestoredQueue(val trackIds: List<String>, val currentIndex: Int, val positionMs: Long)

    fun parseQueue(payload: String?): RestoredQueue? {
        if (payload.isNullOrBlank() || !payload.startsWith("v1|")) return null
        val parts = payload.split("|", limit = 4)
        if (parts.size < 4) return null
        val index = parts[1].toIntOrNull() ?: return null
        val pos = parts[2].toLongOrNull() ?: return null
        val ids = try {
            if (parts[3].isBlank()) emptyList()
            else parts[3].split(",").mapNotNull {
                java.net.URLDecoder.decode(it, "UTF-8").takeIf { id -> id.isNotBlank() }
            }
        } catch (_: Throwable) {
            return null
        }
        return RestoredQueue(ids, index.coerceIn(0, maxOf(0, ids.size - 1)), pos.coerceAtLeast(0L))
    }

    // ---------- v1.1.9: restore index remapping (AUDIT P1-3) ----------

    /**
     * Where the saved "current" pointer lands after missing tracks
     * are dropped during queue restore. [resolvedIds] is the saved
     * order with unresolvable ids removed. The saved current id wins
     * when it survives; otherwise the NEAREST SURVIVING SUCCESSOR
     * (the next saved track that still exists), then the nearest
     * surviving predecessor, then 0. Returns -1 only when there is
     * nothing resolved to point at.
     */
    fun remapRestoredIndex(
        savedIds: List<String>,
        savedIndex: Int,
        resolvedIds: List<String>,
    ): Int {
        if (resolvedIds.isEmpty()) return -1
        val surviving = resolvedIds.toSet()
        val clamped = savedIndex.coerceIn(0, maxOf(0, savedIds.size - 1))
        savedIds.getOrNull(clamped)?.let { id ->
            val at = resolvedIds.indexOf(id)
            if (at >= 0) return at
        }
        for (j in clamped + 1 until savedIds.size) {
            val at = resolvedIds.indexOf(savedIds[j])
            if (savedIds[j] in surviving && at >= 0) return at
        }
        for (j in clamped - 1 downTo 0) {
            val at = resolvedIds.indexOf(savedIds[j])
            if (savedIds[j] in surviving && at >= 0) return at
        }
        return 0
    }

    // ---------- v1.1.9: post-tap playback verification (AUDIT P0-1/P0-3) ----------

    enum class WatchdogVerdict { OK, RECOVER }

    /**
     * Pure verdict for the post-tap watchdog: did the issued
     * setMediaItems/prepare/play actually land on the session
     * player? [playbackState] uses the Media3 Player constants
     * (IDLE=1, BUFFERING=2, READY=3, ENDED=4); [expectedIndex] is
     * the timeline index the tap targeted (0 in single-item mode).
     * ENDED is OK — playback landed and the (short) track finished.
     * Any intentional transport action invalidates the check before
     * it runs (the controller bumps its generation), so a user
     * pause or skip inside the window never reads as a failure.
     */
    fun watchdogVerdict(
        connected: Boolean,
        playbackState: Int,
        mediaItemCount: Int,
        currentIndex: Int,
        expectedIndex: Int,
        playWhenReady: Boolean,
        // v1.1.18 (Workstream B): the watchdog judges a DEAD player,
        // never a busy one. While fresh user commands are still
        // flowing (a skip burst), or the player has already moved on
        // to another item since the tap (auto-advance, an error
        // skip), the tap's own verdict is meaningless — stand down.
        msSinceLastCommand: Long = Long.MAX_VALUE,
        transitionsSinceArm: Int = 0,
    ): WatchdogVerdict {
        if (transitionsSinceArm > 0) return WatchdogVerdict.OK
        if (msSinceLastCommand < WATCHDOG_COMMAND_QUIET_MS) return WatchdogVerdict.OK
        if (!connected) return WatchdogVerdict.RECOVER
        if (mediaItemCount <= 0) return WatchdogVerdict.RECOVER
        if (playbackState == 1) return WatchdogVerdict.RECOVER // IDLE: nothing landed
        if (playbackState != 4) {
            if (!playWhenReady) return WatchdogVerdict.RECOVER // play() never landed
            if (currentIndex != expectedIndex) return WatchdogVerdict.RECOVER
        }
        return WatchdogVerdict.OK
    }

    /** Commands newer than this mean the user is still driving — no watchdog verdict. */
    const val WATCHDOG_COMMAND_QUIET_MS = 3_000L

    // ---------- v1.1.18: transport burst coalescing (Workstream B) ----------

    /**
     * Leading + trailing throttle for transport intents, as a pure
     * state machine the controller drives with wall-clock stamps:
     * the FIRST intent of a burst dispatches immediately (a single
     * tap must feel instant); intents arriving within
     * [BURST_WINDOW_MS] of the last dispatch COALESCE into one
     * pending slot, dispatched once on the trailing edge; once the
     * burst settles, the next intent leads again.
     */
    class BurstGate {
        var lastDispatchMs: Long = Long.MIN_VALUE / 2
            private set
        var pending: Boolean = false
            private set
        /** Intents received in the current burst (reset at each dispatch). */
        var burstIntents: Int = 0
            private set

        enum class Decision { DISPATCH_NOW, COALESCE }

        fun onIntent(nowMs: Long): Decision {
            burstIntents++
            return if (!pending && nowMs - lastDispatchMs >= BURST_WINDOW_MS) {
                Decision.DISPATCH_NOW
            } else {
                pending = true
                Decision.COALESCE
            }
        }

        /** The pending intent (if any) is being dispatched on the trailing edge. */
        fun onTrailingDispatch(nowMs: Long): Boolean {
            if (!pending) return false
            pending = false
            lastDispatchMs = nowMs
            val had = burstIntents
            burstIntents = 0
            return had > 0
        }

        fun onDispatched(nowMs: Long) {
            lastDispatchMs = nowMs
            pending = false
            burstIntents = 0
        }

        /** A non-coalesced action (pause, a fresh queue) kills any pending intent. */
        fun reset() {
            pending = false
            burstIntents = 0
        }

        companion object { const val BURST_WINDOW_MS = 250L }
    }

    /**
     * Where a burst of next/previous steps lands: [baseIndex] is
     * the index the burst started from, [steps] the accumulated
     * signed step count. Without wrap the landing clamps into the
     * queue; a burst that lands back on its base (or an empty
     * queue) is a no-op and returns -1. With wrap the landing wraps
     * modulo the queue size.
     */
    fun burstLandingIndex(baseIndex: Int, steps: Int, size: Int, wrap: Boolean): Int {
        if (size <= 0 || baseIndex !in 0 until size) return -1
        if (steps == 0) return -1
        val raw = baseIndex + steps
        val landed = if (wrap) {
            ((raw % size) + size) % size
        } else {
            raw.coerceIn(0, size - 1)
        }
        return if (landed == baseIndex) -1 else landed
    }

    // ---------- v1.1.9: artwork decode bounds (AUDIT P1-9) ----------

    /**
     * Power-of-two sample size so decoding a [srcW]×[srcH] image
     * lands at or just above [maxDim] on its longest side — the
     * largest size any UI surface actually shows.
     */
    fun artworkSampleSize(srcW: Int, srcH: Int, maxDim: Int): Int {
        if (srcW <= 0 || srcH <= 0 || maxDim <= 0) return 1
        var sample = 1
        var longest = maxOf(srcW, srcH)
        while (longest / (sample * 2) >= maxDim) sample *= 2
        return sample
    }

    // ---------- sleep timer ----------

    /** Remaining ms until a sleep deadline; 0 when expired or unset. */
    fun sleepRemainingMs(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs <= 0L) 0L else maxOf(0L, deadlineMs - nowMs)

    fun sleepDeadline(nowMs: Long, minutes: Int): Long =
        if (minutes <= 0) 0L else nowMs + minutes * 60_000L

    // ---------- Phase 5: Internet Archive file selection ----------

    /** Quality rank: FLAC best, then MP3, then OGG; unknown formats last. */
    fun archiveFormatRank(format: String): Int {
        val f = format.lowercase()
        return when {
            "flac" in f -> 0
            "mp3" in f -> 1
            "ogg" in f || "vorbis" in f -> 2
            "wav" in f -> 3
            else -> 4
        }
    }

    /** Highest-quality audio file: best format rank, then largest size. */
    fun selectBestArchiveFile(files: List<ArchiveFile>): ArchiveFile? =
        files.filter { archiveFormatRank(it.format) < 4 || isSupported(null, it.name) }
            .sortedWith(compareBy({ archiveFormatRank(it.format) }, { -it.sizeBytes }))
            .firstOrNull()

    fun archiveStreamUrl(identifier: String, fileName: String): String {
        val cleanId = identifier.trim()
        if (cleanId.isEmpty() || cleanId == "." || cleanId == ".." || cleanId.contains('/') || cleanId.contains('\\')) {
            return ""
        }
        val rawSegments = fileName.replace('\\', '/').trimStart('/').split('/')
        if (rawSegments.any { it == ".." || it == "." }) return ""
        val enc = rawSegments
            .filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        if (enc.isEmpty()) return ""
        val encId = URLEncoder.encode(cleanId, "UTF-8").replace("+", "%20")
        return "https://archive.org/download/$encId/$enc"
    }

    // ---------- Phase 5: Audius host failover ----------

    /**
     * Orders candidate hosts for the next request: successful hosts by
     * ascending measured latency, then unmeasured hosts in API order,
     * then failed hosts last (they may have recovered).
     */
    fun orderHosts(candidates: List<String>, measured: List<HostLatency>): List<String> {
        val byHost = measured.associateBy { it.host }
        val ok = candidates.filter { byHost[it]?.ok == true }
            .sortedBy { byHost[it]!!.latencyMs }
        val unknown = candidates.filter { byHost[it] == null }
        val failed = candidates.filter { byHost[it]?.ok == false }
        return ok + unknown + failed
    }

    /** A host result is a failover trigger on timeout (-1) or any 5xx. */
    fun isFailoverStatus(httpCode: Int): Boolean = httpCode == -1 || httpCode == 429 || httpCode in 500..599

    // ---------- Phase 5: Jamendo key handling ----------

    fun jamendoEnabled(clientId: String): Boolean = clientId.isNotBlank()

    // ---------- Phase 5: unified merge ----------

    /** Merges per-source results in order, dropping duplicate track ids. */
    fun mergeTracks(vararg lists: List<AudioTrack>): List<AudioTrack> {
        val seen = HashSet<String>()
        val out = ArrayList<AudioTrack>()
        for (list in lists) for (t in list) if (seen.add(t.id)) out += t
        return out
    }

    // ---------- v1.1.1: Archive query building + album mapping helpers ----------

    /** Words of a user query, stripped of Lucene operator characters and standalone boolean tokens. */
    fun queryWords(query: String): List<String> {
        val ops = setOf('+', '-', '&', '|', '!', '(', ')', '{', '}', '^', '"', '~', '*', '?', ':', '\\', '/', '[', ']')
        return query.trim().split(Rx.MULTI_SPACE)
            .map { w -> w.filter { ch -> ch !in ops } }
            .filter { it.isNotBlank() && it !in Rx.LUCENE_BOOL_OPS }
    }

    /** Title-field query: matches items whose Archive title carries the words (movie OSTs live here). */
    fun archiveTitleQuery(query: String): String {
        val words = queryWords(query)
        if (words.isEmpty()) return "mediatype:audio"
        return "mediatype:audio AND title:(" + words.joinToString(" ") + ")"
    }

    /** Full-text query (the pre-v1.1.1 shape), used to widen a thin title result. */
    fun archiveFullTextQuery(query: String): String {
        val words = queryWords(query)
        if (words.isEmpty()) return "mediatype:audio"
        return "mediatype:audio AND (" + words.joinToString(" ") + ")"
    }

    /** Last-resort keyword query: any single word may match (OR). */
    fun archiveFallbackQuery(query: String): String {
        val words = queryWords(query)
        if (words.isEmpty()) return "mediatype:audio"
        return "mediatype:audio AND (" + words.joinToString(" OR ") + ")"
    }

    /** Fallback decision: retry looser only when the stricter stages found no documents at all. */
    fun archiveShouldFallback(strictDocCount: Int): Boolean = strictDocCount <= 0

    /** Home "Telugu Movie Playlists" query: Telugu soundtrack-ish items, best first by downloads. */
    const val TELUGU_PLAYLIST_QUERY =
        "mediatype:audio AND title:(telugu) AND title:(songs OR soundtrack OR movie)"

    /**
     * Collapses an Archive item's file list to one file per song: derivative
     * formats (MP3/OGG/FLAC of the same recording) group under their
     * "original" name, and the best format wins per group.
     */
    fun uniqueArchiveSongs(files: List<ArchiveFile>): List<ArchiveFile> {
        val playable = files.filter { archiveFormatRank(it.format) < 4 || isSupported(null, it.name) }
        val groups = LinkedHashMap<String, MutableList<ArchiveFile>>()
        for (f in playable) {
            val key = (f.original.ifBlank { f.name }).substringBeforeLast('.').lowercase()
            groups.getOrPut(key) { ArrayList() } += f
        }
        return groups.values.mapNotNull { group ->
            group.sortedWith(compareBy({ archiveFormatRank(it.format) }, { -it.sizeBytes })).firstOrNull()
        }.sortedBy { it.name.lowercase() }
    }

    /** An Archive item counts as a playlist/album at this many unique songs. */
    fun isPlaylistSongCount(uniqueSongs: Int): Boolean = uniqueSongs >= 3

    // ---------- v1.1.2: JioSaavn mirror failover (pure part) ----------

    /**
     * Mirror try-order: the last mirror that answered goes first, the
     * rest keep their configured order. Unknown/null last-working
     * leaves the configured order untouched.
     */
    fun orderMirrors(mirrors: List<String>, lastWorking: String?): List<String> {
        if (lastWorking == null || lastWorking !in mirrors) return mirrors
        return listOf(lastWorking) + mirrors.filter { it != lastWorking }
    }

    /** A Saavn response counts as usable only when success=true in a JSON object body. */
    fun saavnResponseUsable(httpCode: Int, body: String?): Boolean {
        if (httpCode !in 200..299 || body.isNullOrBlank()) return false
        val trimmed = body.trimStart()
        return trimmed.startsWith("{") && Rx.SAAVN_SUCCESS.containsMatchIn(trimmed)
    }

    // ---------- v1.1.3: FLAC STREAMINFO (true sample rate / bit depth) ----------

    /** Parsed FLAC STREAMINFO: sample rate (Hz), bits per sample (0 = unspecified in the stream), channels. */
    data class FlacStreamInfo(val sampleRateHz: Int, val bitDepth: Int, val channels: Int)

    /**
     * Parses the FLAC STREAMINFO block from the head of a file.
     * Layout: "fLaC" magic (searched within the first 1 KB so an ID3v2
     * prefix is tolerated), one 4-byte block header, then 34 bytes of
     * STREAMINFO whose bytes 10..12 pack sample-rate(20 bits),
     * channels-1(3 bits) and bits-per-sample-1(5 bits). Returns null
     * when the magic or enough bytes are absent. A bits-per-sample
     * field of 0 means "unspecified" per the FLAC spec and is reported
     * as bitDepth 0 (unknown) — never guessed.
     */
    fun parseFlacStreamInfo(bytes: ByteArray): FlacStreamInfo? {
        var magic = -1
        val searchLimit = minOf(bytes.size - 4, 1024)
        for (i in 0..searchLimit) {
            if (bytes[i] == 'f'.code.toByte() && bytes[i + 1] == 'L'.code.toByte() &&
                bytes[i + 2] == 'a'.code.toByte() && bytes[i + 3] == 'C'.code.toByte()
            ) { magic = i; break }
        }
        if (magic < 0) return null
        val si = magic + 8 // skip magic + 4-byte block header; STREAMINFO data starts here
        if (bytes.size < si + 18) return null
        val f0 = bytes[si + 10].toInt() and 0xFF
        val f1 = bytes[si + 11].toInt() and 0xFF
        val f2 = bytes[si + 12].toInt() and 0xFF
        val f3 = bytes[si + 13].toInt() and 0xFF
        val sampleRate = (f0 shl 12) or (f1 shl 4) or (f2 shr 4)
        if (sampleRate <= 0) return null
        val channels = ((f2 shr 1) and 0x7) + 1
        val bpsRaw = ((f2 and 0x1) shl 4) or (f3 shr 4)
        return FlacStreamInfo(
            sampleRateHz = sampleRate,
            bitDepth = if (bpsRaw == 0) 0 else bpsRaw + 1,
            channels = channels,
        )
    }

    // ---------- v1.1.3: Search category split (Sticky Tabs) ----------

    /** Playlist cards are keyed *_playlist_*; everything else in the albums list is an album. */
    fun isPlaylistKey(key: String): Boolean =
        key.startsWith("saavn_playlist_") || key.startsWith("audius_playlist_") ||
            key.startsWith("archive_playlist_")

    /** Splits the merged album-card list into (albums, playlists) by key prefix, order preserved. */
    fun splitAlbumsPlaylists(cards: List<AlbumInfo>): Pair<List<AlbumInfo>, List<AlbumInfo>> {
        val (playlists, albums) = cards.partition { isPlaylistKey(it.key) }
        return albums to playlists
    }

    // ---------- v1.1.3: queue reorder math (drag + buttons share this) ----------

    /**
     * Where the CURRENT index lands after moving the item at [from] to
     * [to]. Single source of truth for PlayerController.moveItem.
     */
    fun reorderIndexAfterMove(currentIndex: Int, from: Int, to: Int): Int = when {
        currentIndex == from -> to
        from < currentIndex && to >= currentIndex -> currentIndex - 1
        from > currentIndex && to <= currentIndex -> currentIndex + 1
        else -> currentIndex
    }

    /**
     * Drop target for a long-press drag: the dragged row's start index
     * shifted by the drag distance in whole row heights, clamped to
     * the list. Unknown row height (<= 0) means no move.
     */
    fun dragTargetIndex(startIndex: Int, dragDyPx: Float, itemHeightPx: Int, size: Int): Int {
        if (itemHeightPx <= 0 || size <= 0) return startIndex
        val shift = Math.round(dragDyPx / itemHeightPx.toFloat())
        return (startIndex + shift).coerceIn(0, size - 1)
    }

    /**
     * Stable LazyColumn key for one queue row. The same track may
     * legitimately appear more than once in a queue, so the key
     * includes that track's occurrence number up to [index]. This
     * keeps duplicate rows distinct without using the row index as
     * identity, so reorder animations still track the right row.
     */
    fun queueItemKey(queue: List<AudioTrack>, index: Int): String {
        if (index !in queue.indices) return "queue_missing_$index"
        val id = queue[index].id
        var occurrence = 0
        for (i in 0..index) {
            if (queue[i].id == id) occurrence++
        }
        return id + "#" + occurrence
    }

    // ---------- v1.1.3: Hi-Res FLAC surfacing in search ----------

    /** Normalised duplicate key: letters/digits of title + artist, case-insensitive. */
    fun matchKey(title: String, artist: String): String {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return norm(title) + "|" + norm(artist)
    }

    fun isFlac(track: AudioTrack): Boolean = track.codecLabel == "FLAC"

    /**
     * Marks Archive FLAC tracks that are the lossless twin of another
     * track in the same result set (same normalised title+artist) with
     * hiResFlac = true, and moves each marked track to just before the
     * first lossy duplicate that preceded it. Tracks without a
     * duplicate keep their place and stay unmarked — a FLAC file alone
     * in the results is not claimed as an "upgrade" of anything.
     */
    fun promoteHiResFlac(tracks: List<AudioTrack>): List<AudioTrack> {
        val keys = tracks.map { matchKey(it.title, it.artist) }
        val counts = keys.groupingBy { it }.eachCount()
        val marked = tracks.mapIndexed { i, t ->
            if (t.sourceType == SourceTypes.ARCHIVE && isFlac(t) && (counts[keys[i]] ?: 0) > 1) {
                t.copy(hiResFlac = true)
            } else t
        }
        val out = marked.toMutableList()
        val outKeys = keys.toMutableList()
        var i = 0
        while (i < out.size) {
            if (out[i].hiResFlac) {
                var j = 0
                while (j < i && !(outKeys[j] == outKeys[i] && isLossyAt(out, j))) j++
                if (j < i) {
                    val item = out.removeAt(i)
                    val k = outKeys.removeAt(i)
                    out.add(j, item)
                    outKeys.add(j, k)
                    i = j
                }
            }
            i++
        }
        return out
    }

    private fun isLossyAt(list: List<AudioTrack>, idx: Int): Boolean =
        !(list[idx].sourceType == SourceTypes.ARCHIVE && isFlac(list[idx]))

    // ---------- v1.1.3 (item 19): content-level song dedupe ----------
    //
    // The same recording is often released on several Saavn entities
    // (single + album + another edition) with DIFFERENT song ids, so
    // id-based dedupe misses the duplicates his screenshots showed
    // ("Endhayya Saami" x2 with different covers). Two tracks are the
    // same song when normalised title + normalised primary artist
    // match AND durations agree within 2 s (a missing duration on
    // either side lets title+artist decide). Version words (Reprise,
    // Remix, Unplugged...) are KEPT as markers — those are genuinely
    // different versions and never merge.

    private val VERSION_WORDS = listOf(
        "reprise", "unplugged", "remix", "acoustic", "live",
        "instrumental", "karaoke", "cover", "mashup", "lofi", "lo-fi",
        "slowed", "reverb",
    )

    /** Source/movie tags that duplicate releases carry — safe to drop. */
    private val SOURCE_WORDS = listOf(
        "telugu", "hindi", "tamil", "malayalam", "kannada", "from",
        "single", "soundtrack", "motion", "picture", "ost",
    )

    /** Normalised song title with version markers preserved as #tags. */
    fun normalizeSongTitle(raw: String): String {
        var t = raw.lowercase()
        val markers = sortedSetOf<String>()
        t = Rx.PAREN_BRACKET_CAPTURE.replace(t) { m ->
            val inner = m.groupValues[1]
            VERSION_WORDS.filter { inner.contains(it) }.forEach { markers += it }
            " "
        }
        val parts = t.split(" - ")
        val kept = StringBuilder(parts.firstOrNull().orEmpty())
        for (seg in parts.drop(1)) {
            val versionHits = VERSION_WORDS.filter { seg.contains(it) }
            when {
                versionHits.isNotEmpty() -> versionHits.forEach { markers += it }
                SOURCE_WORDS.any { seg.contains(it) } -> Unit // drop source tag
                else -> kept.append(" - ").append(seg) // unsure — keep it
            }
        }
        val base = Rx.NON_ALNUM_SPACE.replace(kept.toString(), " ")
            .let { Rx.MULTI_SPACE.replace(it, " ") }.trim()
        return (listOf(base) + markers.map { "#$it" })
            .filter { it.isNotBlank() }.joinToString(" ")
    }

    /** Normalised PRIMARY artist (first billed name). */
    fun normalizeArtist(raw: String): String {
        val first = raw.split(",", "&", " feat", " ft.", " ft ")
            .firstOrNull().orEmpty()
        return Rx.NON_ALNUM_SPACE.replace(first.lowercase(), " ")
            .let { Rx.MULTI_SPACE.replace(it, " ") }.trim()
    }

    fun songDedupeKey(title: String, artist: String): String =
        normalizeSongTitle(title) + "|" + normalizeArtist(artist)

    // ---------- v1.1.34: strong song fingerprint dedupe ----------

    /** Hard-normalised base title for fingerprint comparison. */
    fun fingerprintTitle(raw: String): String {
        var t = raw.lowercase()
        t = t.split(Rx.FEAT_SPLIT).firstOrNull().orEmpty()
        // Cut "from <movie>" tails in any bracket/dash form.
        t = Rx.PAREN_BRACKET_ANY.replace(t, " ")
        val fromIdx = t.indexOf(" from ")
        if (fromIdx > 0) t = t.substring(0, fromIdx)
        t = t.split(" - ").firstOrNull().orEmpty()
        var base = Rx.NON_ALNUM_SPACE.replace(t, " ")
            .let { Rx.MULTI_SPACE.replace(it, " ") }.trim()
        // Version words leave the base (markers tracked separately).
        for (rx in Rx.VERSION_WORDS_RX.values) {
            base = rx.replace(base, " ")
        }
        return Rx.MULTI_SPACE.replace(base, " ").trim()
    }

    /** Version markers present in a title (remix, reprise, ...). */
    fun versionMarkers(raw: String): Set<String> {
        val t = raw.lowercase()
        return Rx.VERSION_WORDS_RX.entries.mapNotNull { (w, rx) ->
            if (rx.containsMatchIn(t)) w else null
        }.toSet()
    }

    /** All billed artist name tokens, order-free. */
    fun artistTokens(raw: String): Set<String> =
        Rx.FEAT_SPLIT.replace(raw.lowercase(), ",")
            .split(",", "&", " and ", " x ")
            .flatMap { part ->
                Rx.NON_ALNUM_SPACE.replace(part, " ")
                    .split(' ').filter { it.length > 1 }
            }
            .toSet()

    /** Token Jaccard similarity of two normalised titles (0..1). */
    fun titleTokenSimilarity(a: String, b: String): Float {
        val ta = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tb = b.split(' ').filter { it.isNotBlank() }.toSet()
        return tokenJaccard(ta, tb)
    }

    private fun tokenJaccard(ta: Set<String>, tb: Set<String>): Float {
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        var inter = 0
        val (small, large) = if (ta.size <= tb.size) ta to tb else tb to ta
        for (token in small) {
            if (token in large) inter++
        }
        val union = ta.size + tb.size - inter
        return if (union == 0) 0f else inter.toFloat() / union.toFloat()
    }

    /** Edit-distance similarity of two normalised titles (0..1). */
    fun titleEditSimilarity(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val maxLen = maxOf(a.length, b.length)
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return 1f - prev[b.length].toFloat() / maxLen
    }

    private data class TrackFp(
        val track: AudioTrack,
        val baseTitle: String,
        val titleTokens: Set<String>,
        val artistTokens: Set<String>,
        val versionMarkers: Set<String>,
    )

    private fun trackFp(t: AudioTrack): TrackFp {
        val base = fingerprintTitle(t.title)
        val tokens = if (base.isEmpty()) emptySet() else base.split(' ').filterTo(HashSet()) { it.isNotBlank() }
        return TrackFp(
            track = t,
            baseTitle = base,
            titleTokens = tokens,
            artistTokens = artistTokens(t.artist),
            versionMarkers = versionMarkers(t.title),
        )
    }

    private fun isSameFingerprint(a: TrackFp, b: TrackFp): Boolean {
        if (a.track.id == b.track.id) return true
        val titleA = a.baseTitle
        val titleB = b.baseTitle
        if (titleA.isBlank() || titleB.isBlank()) return false
        val artistOverlap = a.artistTokens.any { it in b.artistTokens }
        val durA = a.track.durationMs
        val durB = b.track.durationMs
        val bothDurations = durA > 0 && durB > 0
        val durationDiff = if (bothDurations) kotlin.math.abs(durA - durB) else 0L
        // Genuinely different: far-apart duration, no artist link.
        if (bothDurations && durationDiff > 5_000L && !artistOverlap) return false
        // Distinct version (remix/reprise...) with clearly
        // different duration stays separate.
        if (bothDurations && durationDiff > 3_000L && a.versionMarkers != b.versionMarkers) return false
        if (titleA == titleB) {
            return when {
                !bothDurations -> true
                durationDiff <= 3_000L -> true
                durationDiff <= 5_000L -> artistOverlap
                else -> false
            }
        }
        val similar = tokenJaccard(a.titleTokens, b.titleTokens) >= 0.8f ||
            titleEditSimilarity(titleA, titleB) >= 0.85f
        if (!similar || !artistOverlap) return false
        return !bothDurations || durationDiff <= 3_000L
    }

    /** True when [a] and [b] are the same song by fingerprint. */
    fun isSameSongFingerprint(a: AudioTrack, b: AudioTrack): Boolean =
        isSameFingerprint(trackFp(a), trackFp(b))

    /** True when [a] and [b] are the same recording (fingerprint). */
    fun isSameSong(a: AudioTrack, b: AudioTrack): Boolean =
        isSameSongFingerprint(a, b)

    /**
     * On a collision keep the best copy: artwork present first,
     * then newer release year, higher bitrate, album key present.
     * The slot position stays the first occurrence's.
     */
    fun betterCopy(a: AudioTrack, b: AudioTrack): AudioTrack = when {
        (a.artworkUri != null) != (b.artworkUri != null) ->
            if (a.artworkUri != null) a else b
        a.releaseYear != b.releaseYear ->
            if (a.releaseYear > b.releaseYear) a else b
        a.bitrateKbps != b.bitrateKbps ->
            if (a.bitrateKbps > b.bitrateKbps) a else b
        a.albumKey.isNotBlank() != b.albumKey.isNotBlank() ->
            if (a.albumKey.isNotBlank()) a else b
        else -> a
    }

    /** Fingerprint dedupe preserving first-occurrence order. */
    fun dedupeSongs(tracks: List<AudioTrack>): List<AudioTrack> {
        if (tracks.size < 2) return tracks
        val kept = ArrayList<TrackFp>(tracks.size)
        for (t in tracks) {
            val fp = trackFp(t)
            val i = kept.indexOfFirst { isSameFingerprint(it, fp) }
            if (i < 0) {
                kept += fp
            } else {
                val winner = betterCopy(kept[i].track, t)
                if (winner !== kept[i].track) kept[i] = fp
            }
        }
        return kept.map { it.track }
    }

    /** appendUnique, upgraded to content level for merged feeds. */
    fun appendUniqueSongs(
        existing: List<AudioTrack>,
        fresh: List<AudioTrack>,
    ): List<AudioTrack> = dedupeSongs(existing + fresh)

    /** Title-only key for trending dedupe. */
    fun trendingTitleKey(title: String): String {
        val noFeat = title.split(Rx.FEAT_SPLIT_ICASE).firstOrNull().orEmpty()
        return normalizeSongTitle(noFeat)
    }

    /**
     * Trending dedupe (v1.1.34): fingerprint dedupe — same song
     * with different picture/title details collapses to the best
     * copy; same title with clearly different duration + artist
     * (genuinely different song) stays.
     */
    fun dedupeTrending(tracks: List<AudioTrack>): List<AudioTrack> =
        dedupeSongs(tracks)

    /**
     * New-song bias: stable order new (year >= currentYear-2),
     * unknown year, then old. Nothing is removed; old songs are
     * demoted below newer ones.
     */
    fun preferNewSongs(tracks: List<AudioTrack>, currentYear: Int): List<AudioTrack> {
        if (tracks.size < 2) return tracks
        val fresh = tracks.filter { it.releaseYear >= currentYear - 2 && it.releaseYear > 0 }
        val unknown = tracks.filter { it.releaseYear <= 0 }
        val old = tracks.filter { it.releaseYear in 1 until currentYear - 2 }
        return fresh + unknown + old
    }

    /**
     * Full trending clean pipeline: strong dedupe, daily seeded
     * rotation, new-song bias (stable within the rotated order),
     * recently played demoted last.
     */
    fun cleanTrending(
        tracks: List<AudioTrack>,
        seed: Long,
        recentIds: Set<String>,
        currentYear: Int,
        fromChart: Boolean = false,
    ): List<AudioTrack> {
        // v1.1.34: strict freshness first — very old songs never
        // enter trending, rotation only shuffles fresh hits.
        val freshOnly = freshTrending(tracks, currentYear, fromChart)
        val deduped = dedupeSongs(freshOnly)
        val rotated = if (deduped.size < 2) deduped
            else deduped.shuffled(kotlin.random.Random(seed))
        val biased = preferNewSongs(rotated, currentYear)
        if (recentIds.isEmpty()) return biased
        val (recent, fresh) = biased.partition { it.id in recentIds }
        return fresh + recent
    }

    // ---------- v1.1.5: single-item mode advance ----------

    /**
     * The next queue index in single-item mode (gapless off or
     * crossfade on — the timeline holds one item and the controller
     * advances manually). Pure so the whole tap → next → next
     * session is unit-testable: sequential advance, stop at the end
     * (−1) unless [repeatAll] wraps to 0, and a shuffle [shufflePick]
     * (drawn by the caller, never the current index) wins when
     * [shuffle] is on. An empty queue always yields −1 — there is no
     * path to an empty-timeline play.
     */
    fun singleModeNextIndex(
        current: Int,
        size: Int,
        shuffle: Boolean,
        repeatAll: Boolean,
        shufflePick: Int,
    ): Int {
        if (size <= 0) return -1
        if (current !in 0 until size) return -1
        if (shuffle && size > 1) {
            val pick = shufflePick.coerceIn(0, size - 1)
            return if (pick != current) pick else (current + 1) % size
        }
        val next = current + 1
        return when {
            next < size -> next
            repeatAll -> 0
            else -> -1
        }
    }

    // ---------- v1.1.3 (item 18): Search playback context ----------

    enum class SearchContext { ALBUM, ARTIST, SAME_QUERY }

    /**
     * Which context a Search-tapped song's queue is built from:
     * its album when the track carries an album key, else its
     * artist's songs, else the same source's songs for the query.
     */
    fun searchContextKind(track: AudioTrack): SearchContext = when {
        track.albumKey.isNotBlank() -> SearchContext.ALBUM
        track.artist.isNotBlank() && track.artist != "Unknown Artist" ->
            SearchContext.ARTIST
        else -> SearchContext.SAME_QUERY
    }

    /**
     * Queue + start index for a context list: when the tapped song
     * is inside the context it stays at its natural position; when
     * it is missing it leads the queue.
     */
    fun buildContextQueue(
        context: List<AudioTrack>,
        tapped: AudioTrack,
    ): Pair<List<AudioTrack>, Int> {
        val idx = context.indexOfFirst { it.id == tapped.id }
        if (idx >= 0) return context to idx
        val rest = context.filter { it.id != tapped.id }
        return (listOf(tapped) + rest) to 0
    }

    /**
     * v1.1.4: the timeline edit plan for swapping a Search CONTEXT
     * queue around the currently playing item (multi-item mode).
     * Pure and unit-tested — PlayerController applies exactly these
     * steps, in this order:
     *   1. remove timeline items in [removeTailFrom, size)
     *   2. insert tailIds right after the current item
     *   3. remove the first removeHeadCount items
     *   4. insert headIds at position 0
     * After the four steps the timeline equals contextIds and the
     * current item (never removed) sits at newCurrentIndex, so
     * playback of the tapped song is never interrupted or cleared.
     * Null when the swap must not happen at all: bad current index,
     * the timeline's current item is not the tapped song (a newer
     * play request already superseded it), or the context does not
     * contain the tapped song.
     */
    data class ContextSwapPlan(
        val removeTailFrom: Int,
        val tailIds: List<String>,
        val removeHeadCount: Int,
        val headIds: List<String>,
        val newCurrentIndex: Int,
    )

    /**
     * v1.1.18 (Workstream F): the Search-play queue — [tapped] +
     * the CURRENT Home trending feed, in order, with the tapped
     * song removed from the trending part by id AND by content (a
     * twin copy of the tapped song inside trending must not
     * duplicate it), and trending's own internal duplicates
     * collapsed. Returns null when trending is empty — the ONLY
     * condition under which the caller may take the search-context
     * fallback. (v1.1.9–v1.1.17 consulted a fresh per-tap chunk
     * re-fetch instead of the loaded Home feed; any emptiness in
     * that fetch silently degraded to the context fallback, whose
     * SAME_QUERY context IS the search results — the regression
     * the user reported on v1.1.17.)
     */
    fun searchPlayQueue(tapped: AudioTrack, trending: List<AudioTrack>): List<AudioTrack>? {
        if (trending.isEmpty()) return null
        val tail = dedupeSongs(trending).filter {
            it.id != tapped.id && !isSameSong(it, tapped)
        }
        return listOf(tapped) + tail
    }

    fun planContextSwap(
        timelineIds: List<String>,
        currentIndex: Int,
        contextIds: List<String>,
        currentTrackId: String,
    ): ContextSwapPlan? {
        if (currentIndex !in timelineIds.indices) return null
        if (timelineIds[currentIndex] != currentTrackId) return null
        val target = contextIds.indexOf(currentTrackId)
        if (target < 0) return null
        return ContextSwapPlan(
            removeTailFrom = currentIndex + 1,
            tailIds = contextIds.subList(target + 1, contextIds.size),
            removeHeadCount = currentIndex,
            headIds = contextIds.subList(0, target),
            newCurrentIndex = target,
        )
    }

    // ---------- v1.1.4 (E): artwork / mini-player swipe ----------

    enum class SwipeAction { NONE, NEXT, PREVIOUS }

    /**
     * Maps a horizontal swipe's total displacement in px — measured
     * from ABSOLUTE pointer positions (end x − start x), never from
     * accumulated framework drag deltas — to a track action.
     * Left (negative) = NEXT song, right (positive) = PREVIOUS
     * song, the convention the user asked for; below the threshold
     * the gesture is a fidget, not a command. (v1.1.3 accumulated
     * detectHorizontalDragGestures' dragAmount and assumed its
     * sign; on the user's phone the accumulated sign ran opposite,
     * so right swipes fired Next and left swipes fired Previous.)
     */
    fun swipeAction(totalDragPx: Float, thresholdPx: Float = 60f): SwipeAction = when {
        totalDragPx <= -thresholdPx -> SwipeAction.NEXT
        totalDragPx >= thresholdPx -> SwipeAction.PREVIOUS
        else -> SwipeAction.NONE
    }

    // ---------- v1.1.24: earbud / Bluetooth media buttons ----------

    enum class MediaButtonNav { NEXT, PREVIOUS }

    // KeyEvent codes, kept as literals so this stays pure logic:
    // KEYCODE_MEDIA_NEXT = 87, KEYCODE_MEDIA_PREVIOUS = 88,
    // ACTION_DOWN = 0.
    const val MEDIA_KEY_NEXT = 87
    const val MEDIA_KEY_PREVIOUS = 88
    const val MEDIA_ACTION_DOWN = 0

    /**
     * Maps a media-button key event to a track navigation action.
     * Only the press (ACTION_DOWN) counts — the matching release
     * must not skip a second song. Every other key (play, pause,
     * headset hook, stop) returns null and keeps Media3's default
     * handling.
     */
    fun mediaButtonNav(keyCode: Int, action: Int): MediaButtonNav? {
        if (action != MEDIA_ACTION_DOWN) return null
        return when (keyCode) {
            MEDIA_KEY_NEXT -> MediaButtonNav.NEXT
            MEDIA_KEY_PREVIOUS -> MediaButtonNav.PREVIOUS
            else -> null
        }
    }

    // ---------- v1.1.25: play-after-stop / play-after-ended ----------

    enum class PlayRecovery { NONE, PREPARE, RESTART_CURRENT }

    // Player states as literals: STATE_IDLE = 1, STATE_ENDED = 4.
    const val PLAYER_STATE_IDLE = 1
    const val PLAYER_STATE_ENDED = 4

    /**
     * What a play press must do first so it never lands dead:
     * after an external stop the player sits IDLE and play()
     * alone does nothing — it needs prepare(); after the queue
     * ends the player sits ENDED and play() alone does nothing —
     * it needs a seek back to the current item's start. Every
     * other state plays directly.
     */
    fun playRecoveryAction(playbackState: Int, mediaItemCount: Int): PlayRecovery = when {
        mediaItemCount <= 0 -> PlayRecovery.NONE
        playbackState == PLAYER_STATE_IDLE -> PlayRecovery.PREPARE
        playbackState == PLAYER_STATE_ENDED -> PlayRecovery.RESTART_CURRENT
        else -> PlayRecovery.NONE
    }

    // ---------- v1.1.26: ended-with-next recovery ----------

    // Repeat modes as literals: REPEAT_MODE_ONE = 1.
    const val REPEAT_MODE_ONE = 1

    /**
     * The queue index to jump to when the player reports ENDED
     * but the app queue still has a next song — the timeline and
     * the queue have desynced (for example a queue extension
     * that never landed), so the song would otherwise stop
     * instead of continuing. Repeat-one never recovers (the
     * player repeats by itself); at the last queue item there
     * is nowhere to go.
     */
    fun endedRecoveryIndex(currentIndex: Int, queueSize: Int, repeatMode: Int): Int {
        if (repeatMode == REPEAT_MODE_ONE) return -1
        if (currentIndex < 0 || currentIndex >= queueSize - 1) return -1
        return currentIndex + 1
    }

    // ---------- v1.1.31: manual queue block + shuffle bag ----------

    /**
     * Insert index for a manual queue song (Play next / Add to
     * queue): the end of the manual block that sits right after
     * the current song, so manual songs keep tap order and play
     * before the remaining context. [manualBlockEnd] is the
     * exclusive end of that block, or -1 when no block exists.
     */
    fun manualInsertIndex(currentIndex: Int, manualBlockEnd: Int, queueSize: Int): Int {
        val blockEnd = if (manualBlockEnd > currentIndex) manualBlockEnd else currentIndex + 1
        return blockEnd.coerceIn(0, queueSize)
    }

    /**
     * Shuffle-bag pick: choose from indices not yet played in
     * this bag cycle (never the current index while alternatives
     * exist). [randomPick] is a 0-based draw into the candidate
     * list, supplied by the caller so this stays deterministic
     * in tests. Returns -1 when no candidate exists.
     */
    fun shuffleBagPick(
        queueSize: Int,
        currentIndex: Int,
        played: Set<Int>,
        randomPick: Int,
    ): Int {
        if (queueSize <= 1) return -1
        var candidates = (0 until queueSize).filter { it != currentIndex && it !in played }
        if (candidates.isEmpty()) {
            // Bag exhausted: a fresh cycle starts, still avoiding
            // an immediate repeat of the current song.
            candidates = (0 until queueSize).filter { it != currentIndex }
        }
        if (candidates.isEmpty()) return -1
        return candidates[randomPick.mod(candidates.size)]
    }

    /** True when a buffering spell counts as a stall worth healing. */
    fun isBufferingStall(bufferingMs: Long, positionAdvancedMs: Long): Boolean =
        bufferingMs >= 12_000L && positionAdvancedMs < 500L

    /** Library sort orders (v1.1.31): A-Z, duration, artist. */
    fun sortLibraryBy(tracks: List<AudioTrack>, mode: String): List<AudioTrack> =
        when (mode) {
            "duration" -> tracks.sortedWith(
                compareBy<AudioTrack> { it.durationMs }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )
            "artist" -> tracks.sortedWith(
                compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.artist }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )
            "recent" -> tracks.sortedWith(
                compareByDescending<AudioTrack> { it.dateAddedSec }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
            )
            else -> sortForLibrary(tracks)
        }

    /**
     * The queue index a "previous item" JUMP lands on — with no
     * restart-the-current-song detour: current − 1 when it exists;
     * the last index when wrapping (repeat-all) from the first
     * item; −1 when there is nowhere to go (first item, no wrap),
     * where the caller falls back to restarting that first item.
     */
    fun previousItemIndex(currentIndex: Int, size: Int, wrap: Boolean): Int = when {
        size <= 0 || currentIndex !in 0 until size -> -1
        currentIndex > 0 -> currentIndex - 1
        wrap && size > 1 -> size - 1
        else -> -1
    }

    // ---------- v1.1.34: queue-context loop (Search/Trending/list) ----------
    //
    // User order 24 Dec 2026: Search tap plays the tapped song, then
    // NEXT jumps to the Trending list and continues through it in
    // displayed order, looping last trending -> first trending.
    // Trending tap queues the trending list as displayed and loops
    // last -> first (Previous wraps first -> last). List surfaces
    // (album/movie/playlist/library/recent/offline) loop the same
    // way. The loop segment starts at [loopStart] (0 normally; 1 for
    // Search, where index 0 is the tapped song sitting BEFORE the
    // trending loop: Previous from the first trending song returns
    // to the tapped song, and the natural end wraps to the first
    // trending song, never replaying the tapped song).

    /** Next index inside a looping queue; wraps last -> [loopStart]. -1 when empty/invalid. */
    fun loopNextIndex(current: Int, size: Int, loopStart: Int = 0): Int {
        if (size <= 0 || current !in 0 until size) return -1
        val start = loopStart.coerceIn(0, size - 1)
        return if (current + 1 < size) current + 1 else start
    }

    /**
     * Previous index inside a looping queue: current - 1 normally
     * (so Previous from the first trending song, index 1, returns
     * to the tapped Search song at index 0); Previous at index 0
     * wraps to the last song. Single-song queue: -1 (restart).
     */
    fun loopPreviousIndex(current: Int, size: Int): Int = when {
        size <= 1 || current !in 0 until size -> -1
        current > 0 -> current - 1
        else -> size - 1
    }

    /**
     * Effective wrap for transport decisions: the user's repeat-all
     * OR an active loop context. Repeat-one is handled by the
     * player itself and never wraps to another song.
     */
    fun effectiveWrap(repeatMode: Int, loopContext: Boolean): Boolean =
        repeatMode != REPEAT_MODE_ONE && (repeatMode == 2 || loopContext)

    /** Player repeat mode to push: loop context behaves as repeat-all for that queue only. */
    fun effectiveRepeatMode(repeatMode: Int, loopContext: Boolean): Int =
        if (loopContext && repeatMode == 0) 2 else repeatMode

    /**
     * Player repeat mode to push to ExoPlayer. In single-item mode
     * (crossfade ON or gapless OFF), ExoPlayer holds only ONE item, so
     * pushing REPEAT_MODE_ALL (2) makes ExoPlayer loop that single song
     * forever without emitting STATE_ENDED. In single-item mode only
     * REPEAT_MODE_ONE (1) is pushed; otherwise OFF (0) lets STATE_ENDED
     * fire so PlayerController.advanceSingle() advances the playlist.
     */
    fun effectivePlayerRepeatMode(
        repeatMode: Int,
        loopContext: Boolean,
        singleMode: Boolean,
    ): Int = if (singleMode) {
        if (repeatMode == REPEAT_MODE_ONE) REPEAT_MODE_ONE else 0
    } else {
        effectiveRepeatMode(repeatMode, loopContext)
    }

    /**
     * Upcoming indices in play order from [current], honouring the
     * manual queue block (already inserted right after current in
     * the queue itself) and the loop wrap. Queue-sheet display.
     */
    fun upcomingLoopIndices(
        current: Int,
        size: Int,
        loopStart: Int = 0,
        count: Int = size,
    ): List<Int> {
        if (size <= 0 || current !in 0 until size || count <= 0) return emptyList()
        val out = ArrayList<Int>()
        var idx = current
        repeat(minOf(count, size)) {
            idx = loopNextIndex(idx, size, loopStart)
            if (idx < 0) return out
            out += idx
        }
        return out
    }

    // ---------- v1.1.34: crossfade (smooth volume) ----------
    //
    // True overlap needs a second player in the session, which
    // risks notification/earbud/queue stability; shipped instead:
    // smooth volume crossfade — fade out over the last N seconds,
    // fade in over the first N seconds of the next song. Natural
    // transitions only; manual skips are immediate at full volume.

    /**
     * Volume (0..1) for crossfade at this playback instant.
     * [remainingMs] to song end, [positionMs] into the song,
     * [fadeMs] configured duration. No fade when: fade off,
     * repeat-one, no next song, or a manual skip just landed
     * ([manualSkip] — immediate full volume). Fade-out wins when
     * both windows overlap (very short song).
     */
    /** Cosine ease 0->1: slow start, steady middle, slow landing. */
    fun crossfadeEase(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return (0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * t)).toFloat()
    }

    /** Effective fade for a song: short songs scale to half length. */
    fun crossfadeEffectiveMs(fadeMs: Long, durationMs: Long): Long {
        if (fadeMs <= 0L) return 0L
        if (durationMs <= 0L) return fadeMs
        return minOf(fadeMs, maxOf(500L, durationMs / 2))
    }

    fun crossfadeVolume(
        remainingMs: Long,
        positionMs: Long,
        fadeMs: Long,
        repeatOne: Boolean,
        hasNext: Boolean,
        manualSkip: Boolean,
        durationMs: Long = 0L,
        fadeInArmed: Boolean = true,
    ): Float {
        if (fadeMs <= 0L || repeatOne || manualSkip) return 1f
        val eff = crossfadeEffectiveMs(fadeMs, durationMs)
        if (eff <= 0L) return 1f
        // Fade-out wins when both windows overlap (very short song):
        // volume slowly decreases to near-zero at the ending.
        if (hasNext && remainingMs in 0..eff) {
            return crossfadeEase(remainingMs.toFloat() / eff)
                .coerceIn(0.02f, 1f)
        }
        // Fade-in ONLY when armed by a natural transition (v1.1.35:
        // v1.1.34 faded in on every song start/seek, then manual-
        // skip suppression could cancel it mid-window).
        if (fadeInArmed && positionMs in 0 until eff) {
            return crossfadeEase(positionMs.toFloat() / eff)
                .coerceIn(0.02f, 1f)
        }
        return 1f
    }

    /** True when crossfade should be active for this queue state. */
    fun crossfadeActive(
        fadeSec: Int,
        repeatMode: Int,
        queueSize: Int,
        currentIndex: Int,
        loopContext: Boolean,
        shuffle: Boolean,
    ): Boolean {
        if (fadeSec <= 0 || repeatMode == REPEAT_MODE_ONE) return false
        if (queueSize <= 1) return false
        return loopContext || shuffle || currentIndex < queueSize - 1
    }

    // ---------- v1.1.36: Movies & Private Songs (song-first) ----------
    //
    // Root cause of the random list (user verdict 24 Dec 2026):
    // album SEARCH returns single-song albums named after the SONG,
    // so treating album results as movies put song names where
    // movie names belong. Proven structure (live Telugu prototype,
    // 242 songs fetched): fetch SONGS first, classify each song —
    // (From "Movie") in the title names the movie; else an album
    // name different from the song name is the movie/album; else
    // it is a private/independent single. Variants merge:
    // "Ranabaali" / "Ranabaali - Telugu" / "The Paradise (Telugu)"
    // are ONE card. Songs inside a movie fingerprint-dedupe.

    /** Song-search queries feeding the Movies grouping, newest first. */
    fun movieSongQueriesFor(language: SuggestionLanguage, currentYear: Int): List<String> {
        val t = language.queryTerm
        return listOf(
            "$t latest songs", "$t new songs $currentYear",
            "$t trending songs", "$t top songs",
            "$t movie songs $currentYear", "$t latest movie songs",
            "$t new movie songs", "$t private songs",
            "$t independent songs", "$t new single $currentYear",
        )
    }

    /** Back-compat alias (older callers/tests): now SONG queries. */
    fun movieQueriesFor(language: SuggestionLanguage, currentYear: Int): List<String> =
        movieSongQueriesFor(language, currentYear)

    private val MOVIE_LANG_SUFFIXES = listOf(
        "telugu", "hindi", "tamil", "english", "malayalam",
        "kannada", "punjabi", "bengali", "marathi",
    )

    /** Decode the html entities the catalog embeds in names. */
    fun decodeNameEntities(raw: String): String = raw
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .trim()

    /**
     * Clean movie/album display name: entities decoded, language
     * suffix ("- Telugu", "(Telugu)"), soundtrack suffix and
     * trailing separators stripped. Case of the name is kept.
     */
    fun normalizeMovieName(raw: String): String {
        var s = decodeNameEntities(raw)
        s = Rx.OMPS_PAREN.replace(s, "")
        s = Rx.OMPS_DASH.replace(s, "")
        for (rx in Rx.MOVIE_LANG_DASH_RX) s = rx.replace(s, "")
        for (rx in Rx.MOVIE_LANG_PAREN_RX) s = rx.replace(s, "")
        return s.trim().trim('-', '–', ' ', ',').trim()
    }

    /** Merge key: alphanumerics only, lowercased. Variants collide. */
    fun movieNameKey(name: String): String =
        Rx.NON_ALNUM.replace(normalizeMovieName(name).lowercase(), "")

    private val FROM_MOVIE_REGEX =
        Regex("""\(From\s+"([^"]+)"\)""", RegexOption.IGNORE_CASE)

    /** Movie named inside a song title: 'X (From "Peddi")' -> Peddi. */
    fun movieNameFromTitle(title: String): String? =
        FROM_MOVIE_REGEX.find(decodeNameEntities(title))
            ?.groupValues?.get(1)?.let { normalizeMovieName(it) }
            ?.takeIf { it.isNotBlank() }

    /** Song title without its (From "...") tail, for comparisons. */
    fun songBaseTitle(title: String): String =
        decodeNameEntities(title).replace(FROM_MOVIE_REGEX, "")
            .trim().trim('-', '–', ' ').trim()

    /**
     * True when an album name is a compilation/playlist, not a
     * movie: chart/top/trending/hits/vibes/jukebox style names.
     * Songs from such albums (without a From-movie) are dropped
     * from the Movies grouping entirely.
     */
    fun isCompilationAlbumName(name: String): Boolean {
        val n = normalizeMovieName(name).lowercase()
        if (n.isBlank()) return true
        val words = listOf(
            "jukebox", "best of", "chartbusters", "top 50", "top 100",
            "non stop", "nonstop", "mashup", "collection", "hits",
            "vibes", "trending", "valentine", "special songs",
            "love songs", "party songs", "dance songs",
        )
        return words.any { n.contains(it) } || isRealMovieTitle(name).not()
    }

    /**
     * Classify one song: returns the movie name, or null when the
     * song is a private/independent single. Compilation-album
     * songs return [COMPILATION] so callers drop them.
     */
    fun classifySongMovie(track: AudioTrack): String? {
        movieNameFromTitle(track.title)?.let { return it }
        val album = normalizeMovieName(track.album)
        if (album.isBlank() || album.equals("Unknown Album", true)) return null
        if (isCompilationAlbumName(album)) return COMPILATION
        val base = songBaseTitle(track.title)
        // Album named after the song itself = single release.
        if (movieNameKey(album) == movieNameKey(base)) return null
        // Album is the song title plus a suffix word = still single.
        if (movieNameKey(album).startsWith(movieNameKey(base)) &&
            movieNameKey(base).length >= 4
        ) return null
        // Album is the song's base name, title adds version junk.
        if (movieNameKey(base).startsWith(movieNameKey(album)) &&
            movieNameKey(album).length >= 4
        ) return null
        return album
    }

    const val COMPILATION: String = "\u0000compilation"

    /** Junk private titles: trending/DJ/remix spam, not real singles. */
    fun isJunkPrivateTitle(title: String): Boolean {
        val n = decodeNameEntities(title).lowercase()
        val junk = listOf(
            "trending version", "trending style", "trending motivation",
            "instagram trending", "dj remix", "dj song", "trending dj",
            "version 1 trending", "version 2 trending",
            "trending love songs", "trending songs",
        )
        return junk.any { n.contains(it) }
    }

    /** One grouped card + its songs (repository caches the songs). */
    data class MovieGroup(val card: AlbumInfo, val songs: List<AudioTrack>)

    /**
     * Group fetched songs into movie cards + private cards.
     * Movies first (year desc, first-appearance within year),
     * then private (year desc). Counts are grouped unique songs
     * (never zero); repository may raise a count from album
     * detail. Poster/year/artist come from the grouped songs.
     */
    fun groupMovieSongs(
        tracks: List<AudioTrack>,
        languageLabel: String,
    ): List<MovieGroup> {
        val movies = LinkedHashMap<String, MutableList<AudioTrack>>()
        val movieNames = HashMap<String, String>()
        val privates = LinkedHashMap<String, MutableList<AudioTrack>>()
        for (track in tracks) {
            val movie = classifySongMovie(track)
            when {
                movie == COMPILATION -> Unit // dropped
                movie != null -> {
                    val k = movieNameKey(movie)
                    if (k.isBlank()) continue
                    movies.getOrPut(k) { ArrayList() } += track
                    // Prefer the shortest clean variant as display.
                    val cur = movieNames[k]
                    if (cur == null || movie.length < cur.length) {
                        movieNames[k] = movie
                    }
                }
                else -> {
                    if (isJunkPrivateTitle(track.title)) continue
                    val k = movieNameKey(songBaseTitle(track.title))
                    if (k.isBlank()) continue
                    privates.getOrPut(k) { ArrayList() } += track
                }
            }
        }
        fun card(
            key: String, name: String, songs: List<AudioTrack>,
            isPrivate: Boolean,
        ): MovieGroup {
            val unique = dedupeSongs(songs)
            val targetKey = movieNameKey(name)
            val withRank = unique.map { t ->
                val r = if (isPrivate) 0 else {
                    val aKey = movieNameKey(t.album)
                    when {
                        aKey.isNotBlank() && aKey == targetKey -> 0
                        isCompilationAlbumName(t.album) -> 3
                        aKey == movieNameKey(songBaseTitle(t.title)) -> 2
                        else -> 1
                    }
                }
                t to r
            }
            val rankedPairs = withRank.sortedBy { it.second }
            val ranked = rankedPairs.map { it.first }
            val trusted = rankedPairs.filter { it.second < 3 }.map { it.first }
            val poster = trusted.firstOrNull { it.artworkUri != null }?.artworkUri
            val seed = rankedPairs.firstOrNull { (t, r) ->
                t.albumKey.isNotBlank() && (isPrivate || r == 0)
            }?.first?.albumKey.orEmpty()
            // Year: most common among trusted tracks (ties: oldest),
            // never the max — a 2026 compilation re-release must not
            // re-date a 2024 movie. Compilation-only groups: unknown.
            val year = trusted.map { it.releaseYear }.filter { it > 0 }
                .groupingBy { it }.eachCount().entries
                .sortedWith(
                    compareByDescending<Map.Entry<Int, Int>> { it.value }
                        .thenBy { it.key },
                ).firstOrNull()?.key ?: 0
            return MovieGroup(
                AlbumInfo(
                    key = key, name = name,
                    artist = trusted.firstOrNull()?.artist
                        ?: unique.firstOrNull()?.artist ?: "Unknown Artist",
                    artworkUri = poster,
                    trackCount = maxOf(1, unique.size),
                    sourceType = SourceTypes.SAAVN,
                    year = year,
                    language = languageLabel,
                    isPrivate = isPrivate, seedAlbumKey = seed,
                ),
                unique,
            )
        }
        val movieGroups = movies.entries.map { (k, songs) ->
            card("saavn_movie_$k", movieNames[k] ?: k, songs, false)
        }.sortedWith(
            compareByDescending<MovieGroup> {
                if (it.card.year > 0) it.card.year else -1
            },
        )
        val privateGroups = privates.entries.map { (k, songs) ->
            val first = songs.first()
            card(
                "saavn_private_$k", songBaseTitle(first.title),
                songs, true,
            )
        }.sortedWith(
            compareByDescending<MovieGroup> {
                if (it.card.year > 0) it.card.year else -1
            },
        )
        // v1.1.41: an artwork or seed album shared by 3+ different
        // movies is a compilation in disguise, whatever its name —
        // strip it so no two unrelated movies share a poster.
        val posterUse = movieGroups.mapNotNull { it.card.artworkUri }
            .groupingBy { it }.eachCount()
        val seedUse = movieGroups.map { it.card.seedAlbumKey }
            .filter { it.isNotBlank() }.groupingBy { it }.eachCount()
        val cleaned = movieGroups.map { g ->
            var c = g.card
            if ((posterUse[c.artworkUri] ?: 0) >= 3) {
                c = c.copy(artworkUri = null)
            }
            if ((seedUse[c.seedAlbumKey] ?: 0) >= 3) {
                c = c.copy(seedAlbumKey = "")
            }
            if (c == g.card) g else g.copy(card = c)
        }
        return cleaned + privateGroups
    }

    /**
     * v1.1.41 count-match fix (user 27 Dec 2026: card says
     * "1 song", opening the movie shows more): the card count and
     * the detail list must be the SAME merged list. Album-detail
     * tracks join the group only when they belong to this movie
     * (From-title/album classify to it, or album is named for it);
     * fingerprint dedupe removes variants. Card trackCount is set
     * to this list's size and the detail page shows this list.
     */
    fun mergeMovieDetail(
        grouped: List<AudioTrack>,
        detail: List<AudioTrack>,
        movieName: String,
    ): List<AudioTrack> {
        val key = movieNameKey(movieName)
        val mine = detail.filter { t ->
            movieNameKey(t.album) == key ||
                classifySongMovie(t)?.let { movieNameKey(it) == key } == true
        }
        return dedupeSongs(grouped + mine)
    }

    /** True when a card may show: real count, not a compilation. */
    fun isRealMovieTitle(name: String): Boolean {
        val n = name.trim().lowercase()
        if (n.isBlank()) return false
        if (Rx.CHART_SPAM_TITLE.containsMatchIn(n)) return false
        val reject = listOf(
            "jukebox", "best of", "chartbusters", "top 50", "top 100",
            "non stop", "nonstop", "mashup", "valentine special",
            "valentines day special", "movie songs collection",
            "songs collection",
        )
        return reject.none { n.contains(it) }
    }

    /**
     * Clean pipeline for grouped cards: count >= 1 (never
     * "0 songs"), dedupe by movie-name key + private flag, movies
     * before private, year timeline newest first, unknown last.
     */
    fun cleanMovies(movies: List<AlbumInfo>): List<AlbumInfo> {
        val seen = HashSet<String>()
        val deduped = movies.filter {
            it.key.isNotBlank() && it.trackCount >= 1 && isRealMovieTitle(it.name) &&
                seen.add((if (it.isPrivate) "p:" else "m:") + movieNameKey(it.name))
        }
        return deduped.sortedWith(
            compareBy<AlbumInfo> { it.isPrivate }
                .thenByDescending { if (it.year > 0) it.year else -1 },
        )
    }

    /** Year sections for MOVIES only (private has its own section). */
    fun groupMoviesByYear(movies: List<AlbumInfo>): List<Pair<Int, List<AlbumInfo>>> =
        cleanMovies(movies).filter { !it.isPrivate }.groupBy { it.year }
            .entries.sortedByDescending { if (it.key > 0) it.key else -1 }
            .map { it.key to it.value }

    /** Private songs, year timeline newest first. */
    fun privateSongs(movies: List<AlbumInfo>): List<AlbumInfo> =
        cleanMovies(movies).filter { it.isPrivate }

    /** In-page search: movie names + private names. */
    fun filterMovies(movies: List<AlbumInfo>, query: String): List<AlbumInfo> {
        val q = query.trim()
        if (q.isEmpty()) return movies
        return movies.filter { it.name.contains(q, ignoreCase = true) }
    }

    // ---------- v1.1.8 (item 9): Like-button pop + burst geometry ----------

    /**
     * Heart scale over the Like pop, t = normalised animation time
     * (0..1, ~450 ms in the UI). Keyframes: rest 1.0 → overshoot
     * 1.45 at t=0.35 → settle dip 0.92 at t=0.65 → rest 1.0.
     * Piecewise-linear between keyframes; t is clamped.
     */
    fun likePopScale(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        val keys = listOf(0f to 1f, 0.35f to 1.45f, 0.65f to 0.92f, 1f to 1f)
        for (i in 0 until keys.size - 1) {
            val (t0, v0) = keys[i]
            val (t1, v1) = keys[i + 1]
            if (x <= t1) return v0 + (v1 - v0) * ((x - t0) / (t1 - t0))
        }
        return 1f
    }

    /** One particle of the Like burst: polar offset from the heart centre. */
    data class BurstParticle(
        val angleDeg: Float,
        /** Radial distance as a fraction of the burst's max radius (0..1). */
        val distanceFraction: Float,
        /** Opacity 1 → 0 across the burst. */
        val alpha: Float,
        /** Particle size as a fraction of its starting size. */
        val scale: Float,
    )

    /**
     * The Like burst at normalised [progress] (0..1): [count]
     * particles evenly fanned around the heart (offset so none
     * fires straight down into the label), easing outwards with an
     * ease-out curve while fading and shrinking slightly. Pure
     * geometry — the UI maps fractions to dp.
     */
    fun likeBurstParticles(progress: Float, count: Int = 6): List<BurstParticle> {
        if (count <= 0) return emptyList()
        val p = progress.coerceIn(0f, 1f)
        val eased = 1f - (1f - p) * (1f - p) // easeOutQuad
        return (0 until count).map { i ->
            BurstParticle(
                angleDeg = -90f + i * (360f / count) + 30f,
                distanceFraction = eased,
                alpha = 1f - p,
                scale = 1f - 0.4f * p,
            )
        }
    }

    // ---------- v1.1.3 (item 17): trending feed merge ----------

    /** Appends [fresh] tracks whose ids are not already present (order preserved). */
    fun appendUnique(existing: List<AudioTrack>, fresh: List<AudioTrack>): List<AudioTrack> {
        if (fresh.isEmpty()) return existing
        val known = existing.mapTo(HashSet()) { it.id }
        return existing + fresh.filter { it.id !in known }
    }

    // ---------- v1.1.3 (item 16): theme resolution (pure, tested) ----------

    /**
     * Mode + system → dark or light. "dark" always dark, "light"
     * always light, anything else (incl. "system") follows the
     * system. Values match SettingsStore.THEME_* constants.
     */
    fun resolveDarkTheme(themeMode: String, systemDark: Boolean): Boolean = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }

    /**
     * Accent name → ARGB. "dynamic" (Material You) wins when a
     * dynamic primary is actually available ([dynamicArgb] != null);
     * otherwise it falls back to the brand green rather than breaking.
     */
    fun resolveAccentArgb(accentName: String, dynamicArgb: Long?): Long =
        if (accentName == "dynamic" && dynamicArgb != null) dynamicArgb
        else when (accentName) {
            "cyan" -> 0xFF00BCD4
            "amber" -> 0xFFFFB300
            "violet" -> 0xFF8E6BF1
            else -> 0xFF1ED760
        }

    /** v1.1.21: transition timing for the user's motion style. */
    data class MotionDurations(val enterMs: Int, val exitMs: Int)

    /**
     * Motion style + system animator scale → enter/exit durations.
     * System animations off always wins. Unknown modes fall back to
     * smooth so a damaged preference never breaks navigation.
     */
    fun motionDurations(mode: String, systemAnimationsOn: Boolean): MotionDurations =
        if (!systemAnimationsOn) {
            MotionDurations(0, 0)
        } else when (mode) {
            "off" -> MotionDurations(0, 0)
            "reduced" -> MotionDurations(150, 120)
            else -> MotionDurations(260, 220)
        }

    // ---------- v1.1.3 (item 13): clear-cache-on-close accounting ----------

    /** One storage location the app can measure; [userContent] marks never-delete data. */
    data class CacheEntry(val name: String, val sizeBytes: Long, val userContent: Boolean)

    /**
     * Paths the close-cleanup may wipe: only entries NOT flagged as
     * user content. Offline downloads (public Music/Sonora since
     * v1.1.22; legacy filesDir/offline_cache records migrate there),
     * favourites, playlists and settings are user content and are
     * structurally excluded here — the cleanup can never select them.
     */
    fun clearableCachePaths(entries: List<CacheEntry>): List<String> =
        entries.filter { !it.userContent }.map { it.name }

    /** Total bytes the close-cleanup would free (user content excluded). */
    fun clearableCacheBytes(entries: List<CacheEntry>): Long =
        entries.filter { !it.userContent }.sumOf { it.sizeBytes }

    // ---------- v1.1.22: public offline downloads ----------

    /** Public audio folder for Sonora downloads (survives uninstall). */
    const val PUBLIC_DOWNLOAD_RELATIVE_PATH: String = "Music/Sonora"

    /** Player download icon states, in the player's quiet glyph language. */
    enum class DownloadIconState { HIDDEN, READY, DOWNLOADING, WAITING_WIFI, DONE, NOT_ALLOWED }

    /**
     * Download icon state precedence: a finished download always
     * reads DONE, an in-flight one DOWNLOADING. A remote source
     * that does not allow saving (Online) still shows the icon as
     * NOT_ALLOWED so the button is discoverable; its tap explains
     * the streaming-only limit. Local tracks hide the icon (the
     * song is already on the phone). Wi-Fi waiting only shows for
     * an otherwise-ready track.
     */
    fun downloadIconState(
        cacheAllowed: Boolean,
        isRemote: Boolean,
        isCached: Boolean,
        isDownloading: Boolean,
        waitingForWifi: Boolean,
    ): DownloadIconState = when {
        isCached -> DownloadIconState.DONE
        isDownloading -> DownloadIconState.DOWNLOADING
        !cacheAllowed -> if (isRemote) DownloadIconState.NOT_ALLOWED else DownloadIconState.HIDDEN
        waitingForWifi -> DownloadIconState.WAITING_WIFI
        else -> DownloadIconState.READY
    }

    /** Progress-line fraction for the player download icon (0..1). */
    fun downloadProgressFraction(progress: Int?): Float =
        ((progress ?: 0).coerceIn(0, 100)) / 100f

    /**
     * Public file name for a downloaded song: the title made
     * filesystem-safe, with the extension taken from the stream URL
     * first and the MIME type second.
     */
    fun downloadFileName(title: String, mediaUri: String, mimeType: String?): String {
        val base = Rx.FILE_INVALID_CHARS.replace(title.trim(), " ")
            .let { Rx.MULTI_SPACE.replace(it, " ") }
            .trim(' ', '.')
            .take(80)
            .trimEnd(' ', '.')
            .ifBlank { "Sonora song" }
        val rawUriExt = mediaUri.substringBefore('#')
            .substringBefore('?')
            .substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .take(5)
        val uriExt = if (rawUriExt in Rx.KNOWN_AUDIO_EXTS) rawUriExt else ""
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        val ext = uriExt.ifBlank {
            when (cleanMime) {
                "audio/mpeg" -> "mp3"
                "audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm" -> "m4a"
                "audio/aac" -> "aac"
                "audio/flac", "audio/x-flac" -> "flac"
                "audio/ogg" -> "ogg"
                "audio/opus" -> "opus"
                "audio/wav", "audio/x-wav" -> "wav"
                "audio/webm" -> "webm"
                else -> "mp3"
            }
        }
        return "$base.$ext"
    }

    // ---------- v1.1.3: Audio Info short URL ----------

    /**
     * Short display form of a stream URL: host + filename with the
     * middle elided ("aac.saavncdn.com/…/abc_320.mp4"). Non-URL values
     * (local paths) pass through unchanged.
     */
    fun shortenUrl(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return url
        val afterScheme = url.substringAfter("://")
        val host = afterScheme.substringBefore('/')
        val path = afterScheme.substringAfter('/', "")
        val file = path.substringAfterLast('/').substringBefore('?')
        if (file.isBlank()) return host
        return if (path == file) "$host/$file" else "$host/…/$file"
    }

    // ---------- v1.1.9: neutral source display names (brand sweep) ----------

    /**
     * The ONLY name a source gets in user-facing UI. The SAAVN
     * catalog is shown as "Online" everywhere — the user does not
     * want the JioSaavn brand on any surface. The single exception
     * is Settings → Online Sources, which labels its toggle with
     * the real name and does NOT go through this function.
     */
    fun sourceDisplayName(sourceType: String): String = when (sourceType) {
        SourceTypes.SAAVN -> "Online"
        SourceTypes.LOCAL -> "Local"
        SourceTypes.ARCHIVE -> "Archive"
        SourceTypes.AUDIUS -> "Audius"
        SourceTypes.JAMENDO -> "Jamendo"
        else -> sourceType.lowercase().replaceFirstChar { it.uppercase() }
    }

    /**
     * Display form of a track's attribution line: a leading
     * "JioSaavn" brand prefix (emitted by older payloads, e.g.
     * "JioSaavn — Artist Name") is stripped; anything else passes
     * through. Blank results become null so the row is omitted.
     */
    fun displayAttribution(raw: String?): String? {
        var text = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (text.startsWith("JioSaavn", ignoreCase = true)) {
            text = text.substring("JioSaavn".length)
                .trimStart(' ', '—', '-', '•', ':')
                .trim()
        }
        return text.takeIf { it.isNotBlank() }
    }

    // ---------- v1.1.10: central navigation model (pure, tested) ----------

    /** Logical bottom-nav tab ids — stable regardless of which tabs are visible. */
    const val TAB_HOME = 0
    const val TAB_SEARCH = 1
    const val TAB_LIBRARY = 2
    const val TAB_SETTINGS = 3

    /**
     * The tabs the bottom bar shows, in bar order. The Library tab
     * exists only while the local source is ON (user order,
     * v1.1.10): OFF removes it and the remaining three reflow.
     */
    fun visibleTabs(localSourceOn: Boolean): List<Int> =
        if (localSourceOn) listOf(TAB_HOME, TAB_SEARCH, TAB_LIBRARY, TAB_SETTINGS)
        else listOf(TAB_HOME, TAB_SEARCH, TAB_SETTINGS)

    /**
     * Where the user lands when the local source turns OFF: anyone
     * sitting on the Library tab is moved to Home (the caller also
     * clears the detail overlays through the same central path as a
     * Home nav tap); every other tab is untouched.
     */
    fun tabAfterLocalSourceOff(currentTab: Int): Int =
        if (currentTab == TAB_LIBRARY) TAB_HOME else currentTab

    // ---------- v1.1.22: appearance customisation (pure, tested) ----------

    /** Startup tab for a stored key; Library falls back to Home when hidden. */
    fun startupTabIndex(key: String, libraryAvailable: Boolean): Int = when (key) {
        "search" -> TAB_SEARCH
        "library" -> if (libraryAvailable) TAB_LIBRARY else TAB_HOME
        else -> TAB_HOME
    }

    /** Font-scale multiplier for a stored text-size key. */
    fun textScaleFor(mode: String): Float = when (mode) {
        "small" -> 0.9f
        "large" -> 1.15f
        else -> 1.0f
    }

    /** Artwork corner radius (dp) for a stored shape key. */
    fun artworkCornerDp(shape: String, sizeDp: Float, defaultCornerDp: Float): Float = when (shape) {
        "square" -> 0f
        "circle" -> sizeDp / 2f
        else -> defaultCornerDp
    }

    /** Playlist grid column count for a stored key. */
    fun gridColumnsFor(mode: String): Int = if (mode == "3") 3 else 2

    /** Library section index for a stored start-section key (0 Songs, 1 Offline). */
    fun libraryStartSection(key: String): Int = if (key == "offline") 1 else 0

    // ---------- v1.1.13: ONE unified back stack per tab (pure, tested) ----------

    /**
     * One page on a tab's unified back stack. v1.1.12 kept TWO
     * stacks — a root detail stack (album/artist/playlist) and a
     * string-key stack for Home-internal pages inside HomeScreen —
     * and the split was a proven defect (the user's screen
     * recording, v1.1.12): Home → All Playlists browse → playlist →
     * Back landed on the Home ROOT, skipping the browse page,
     * because the detail lived in the other stack and the internal
     * page's stack did not survive underneath it. Now internal
     * pages and detail pages are entries of this ONE sealed model,
     * held in a single ordered stack per tab at the app root:
     * opening anything pushes, Back pops exactly ONE entry, the new
     * top renders, and an empty stack renders the tab root.
     * [stackKey] is the page's identity for transition keys and
     * consecutive-duplicate suppression.
     */
    sealed interface NavPage {
        val stackKey: String

        /** True for the detail entries the root detail layer renders. */
        val isDetail: Boolean
            get() = this is Album || this is Artist || this is Playlist

        // -- Home-internal pages (the old homeStack keys, now typed) --

        /** Home's own song search (v1.1.3 item 15). */
        object LocalSearch : NavPage {
            override val stackKey: String = "localSearch"
        }

        /** The full Telugu Trending page (v1.1.3 item 17). */
        object Trending : NavPage {
            override val stackKey: String = "trending"
        }

        /** The Movies page (v1.1.34): year-grouped movie albums. */
        object Movies : NavPage {
            override val stackKey: String = "movies"
        }

        /** The All Playlists browse page (v1.1.11). */
        object Browse : NavPage {
            override val stackKey: String = "browse"
        }

        /** A browse drill-in: a MOODS key or a PLAYLIST_CATEGORIES key. */
        data class Category(val key: String) : NavPage {
            override val stackKey: String get() = "category:$key"
        }

        /** One mood's playlists page (v1.1.10). */
        data class Mood(val key: String) : NavPage {
            override val stackKey: String get() = "mood:$key"
        }

        // -- Detail pages (the v1.1.12 DetailPage entries) --

        data class Album(val album: AlbumInfo) : NavPage {
            override val stackKey: String get() = "album:${album.key}"
        }
        data class Artist(val artist: ArtistInfo) : NavPage {
            override val stackKey: String get() = "artist:${artist.key}"
        }
        /** A user (local-store) playlist; online playlists travel as [Album]. */
        data class Playlist(val playlistId: Long) : NavPage {
            override val stackKey: String get() = "playlist:$playlistId"
        }
    }

    /** Push [page]; pushing the page already on top is a no-op (no duplicate level). */
    fun stackPush(stack: List<NavPage>, page: NavPage): List<NavPage> =
        if (stack.lastOrNull()?.stackKey == page.stackKey) stack else stack + page

    /** Pop exactly one level; popping an empty stack stays empty (root). */
    fun stackPop(stack: List<NavPage>): List<NavPage> =
        if (stack.isEmpty()) stack else stack.dropLast(1)

    /**
     * The local-source-OFF filter: user playlists are local-store
     * pages, and local album/artist pages die with the source.
     * Internal pages and online pages are untouched, order preserved.
     */
    fun stackWithoutLocal(stack: List<NavPage>): List<NavPage> =
        stack.filter { page ->
            when (page) {
                is NavPage.Playlist -> false
                is NavPage.Album -> page.album.sourceType != SourceTypes.LOCAL
                is NavPage.Artist -> page.artist.sourceType != SourceTypes.LOCAL
                else -> true
            }
        }

    /**
     * The reconciled bottom-nav contract (v1.1.12, BUG 3): a tap on
     * the CURRENT tab is a reset-to-root (the user's standing
     * order — "in playlist, tap Home, go home"); a tap on a
     * DIFFERENT tab is a plain switch that preserves every tab's
     * page stack, so a Home chain survives a Settings detour.
     */
    fun navTapResets(currentTab: Int, targetTab: Int): Boolean = currentTab == targetTab

    // ---------- v1.1.12 (BUG 1): task-removed decision (pure, tested) ----------

    /** What PlaybackService.onTaskRemoved does after the full stop. */
    enum class TaskRemovedAction { STOP_ONLY, WIPE_THEN_STOP }

    /**
     * WIPE_THEN_STOP iff the clear-cache-on-close toggle is ON.
     * The wipe itself must run on a scope the service's onDestroy
     * cannot cancel, and the service must NOT delegate to
     * MediaSessionService.onTaskRemoved (bytecode-verified in
     * v1.1.12: it calls pauseAllPlayersAndStopSelf() whenever
     * playback is not ongoing — and the full stop makes playback
     * not-ongoing first, so the delegate stopSelf() raced and
     * cancelled the v1.1.10 wipe in its cradle).
     */
    fun taskRemovedAction(clearCacheOnClose: Boolean): TaskRemovedAction =
        if (clearCacheOnClose) TaskRemovedAction.WIPE_THEN_STOP
        else TaskRemovedAction.STOP_ONLY

    // ---------- v1.1.17: stream-URL freshness + tap-to-sound ----------

    /**
     * How long a Saavn stream URL fetched from the mirror is
     * trusted without a network re-check. The v1.1.5 failure was a
     * queue restored HOURS later holding dead signed links; the
     * v1.1.9–v1.1.16 cure (re-resolve EVERY Saavn track before
     * every play tap) made each tap wait on a burst of network
     * round trips — the "songs take time to select" complaint.
     * Thirty minutes sits far inside the lifetime the mirrors
     * actually serve (their signed links live for hours) and far
     * outside the "just fetched this list" case it exists to make
     * instant. Anything older is re-resolved — in the background
     * for list taps, serially only where a start genuinely depends
     * on it, and forcibly at playback-error time regardless of the
     * stamp, so a fresh-stamped-but-dead link still self-heals.
     */
    const val STREAM_URL_FRESH_MS: Long = 30L * 60L * 1000L

    /**
     * True iff a stream URL fetched at [fetchedAtMs] may be reused
     * at [nowMs] without re-resolution. A missing stamp (0 — the
     * track never came through a fetch in this process, e.g. a
     * restored queue after process death) is NEVER fresh, and a
     * stamp in the future (clock skew) is not fresh either.
     */
    fun streamUrlFresh(
        fetchedAtMs: Long,
        nowMs: Long,
        windowMs: Long = STREAM_URL_FRESH_MS,
    ): Boolean =
        fetchedAtMs > 0L && nowMs >= fetchedAtMs && nowMs - fetchedAtMs < windowMs

    /** Elapsed tap → first-sound for the Diagnostics instrument; never negative. */
    fun tapToSoundMs(tapAtMs: Long, soundAtMs: Long): Long =
        (soundAtMs - tapAtMs).coerceAtLeast(0L)

    /**
     * v1.1.17 (karaoke removal regression surface): the media
     * item's URI is the track's downloaded-cache file when one
     * exists, otherwise the track's own URI — nothing else is
     * consulted. Until v1.1.16 a prepared-karaoke hook was
     * consulted BEFORE the cache; the hook is deleted with the
     * feature, and this pure function is what PlayerController's
     * mediaItem builder calls, so the selection order is pinned
     * by unit tests.
     */
    fun playUriFor(cachedUri: String?, trackUri: String): String =
        cachedUri ?: trackUri

    /**
     * The player's buffer contract (PlaybackService's LoadControl
     * reads these verbatim). Media3's stock defaults —
     * 50 s / 50 s / 2_500 ms / 5_000 ms — are sized for video: the
     * 2_500 ms start threshold alone added seconds of silence to
     * every streamed tap. Here the START threshold is 500 ms of
     * audio (the first HTTP chunk or two at any offered bitrate),
     * the rebuffer-resume threshold is 2_000 ms, and mid-playback
     * protection stays deep (15 s floor, 50 s ceiling) so a
     * network dip mid-song still rides through.
     */
    const val BUFFER_MIN_MS: Int = 15_000
    const val BUFFER_MAX_MS: Int = 50_000
    const val BUFFER_FOR_PLAYBACK_MS: Int = 500
    const val BUFFER_AFTER_REBUFFER_MS: Int = 2_000

    // ---------- v1.1.10: Library fixed order (pure, tested) ----------

    /**
     * The Library's ONE fixed order (user order, v1.1.10): A→Z by
     * title, case-insensitive; ties break by artist then id so the
     * order is total and stable. Used by the Library Songs section
     * and the Offline section alike.
     */
    fun sortForLibrary(tracks: List<AudioTrack>): List<AudioTrack> =
        tracks.sortedWith(
            compareBy<AudioTrack, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.artist }
                .thenBy { it.id },
        )

    // ---------- v1.1.10: mood playlists (pure data) ----------

    /** One Home "Playlists by Mood" category: stable key, display label, live search query. */
    data class Mood(val key: String, val label: String, val query: String)

    val MOODS: List<Mood> = listOf(
        Mood("party", "Party", "telugu party songs"),
        Mood("chill", "Chill", "telugu chill songs"),
        Mood("melody", "Melody", "telugu melody songs"),
        Mood("love", "Love", "telugu love songs"),
        Mood("sad", "Sad", "telugu sad songs"),
        Mood("folk", "Folk", "telugu folk songs"),
        Mood("devotional", "Devotional", "telugu devotional songs"),
        Mood("mass", "Mass / Energy", "telugu mass songs"),
    )

    // ---------- v1.1.11: All Playlists browse categories (pure data) ----------

    /**
     * One "All Playlists" browse category beyond the moods: stable
     * key, display label, live search query, and the browse group
     * it renders under. The moods group reuses [MOODS]; these are
     * the god / era / type categories (user order, Spotify/Saavn
     * browse-inspired). A category whose live fetch returns nothing
     * is omitted by the repository, so no empty category ever shows.
     */
    data class PlaylistCategory(
        val key: String,
        val label: String,
        val query: String,
        val group: String,
    )

    const val BROWSE_GROUP_GODS = "By God"
    const val BROWSE_GROUP_MOODS = "By Mood"
    const val BROWSE_GROUP_ERAS = "By Era"
    const val BROWSE_GROUP_TYPES = "By Type"

    /** Browse group order on the All Playlists page. */
    val BROWSE_GROUPS: List<String> = listOf(
        BROWSE_GROUP_GODS, BROWSE_GROUP_MOODS, BROWSE_GROUP_ERAS, BROWSE_GROUP_TYPES,
    )

    val PLAYLIST_CATEGORIES: List<PlaylistCategory> = listOf(
        // By God — one entry per deity.
        PlaylistCategory("god_shiva", "Shiva", "telugu shiva devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_vishnu", "Vishnu", "telugu vishnu devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_venkateswara", "Venkateswara", "telugu venkateswara devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_ayyappa", "Ayyappa", "telugu ayyappa songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_ganesh", "Ganesh", "telugu ganesh devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_hanuman", "Hanuman", "telugu hanuman devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_krishna", "Krishna", "telugu krishna devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_lakshmi", "Lakshmi", "telugu lakshmi devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_durga", "Durga", "telugu durga devotional songs", BROWSE_GROUP_GODS),
        PlaylistCategory("god_saibaba", "Sai Baba", "telugu sai baba devotional songs", BROWSE_GROUP_GODS),
        // By Era.
        PlaylistCategory("era_1980s", "1980s", "telugu 1980s songs", BROWSE_GROUP_ERAS),
        PlaylistCategory("era_1990s", "1990s", "telugu 1990s songs", BROWSE_GROUP_ERAS),
        PlaylistCategory("era_2000s", "2000s", "telugu 2000s songs", BROWSE_GROUP_ERAS),
        PlaylistCategory("era_2010s", "2010s", "telugu 2010s hits", BROWSE_GROUP_ERAS),
        PlaylistCategory("era_latest", "Latest", "telugu latest hits", BROWSE_GROUP_ERAS),
        // By Type.
        PlaylistCategory("type_viral", "Viral Hits", "telugu viral hits", BROWSE_GROUP_TYPES),
        PlaylistCategory("type_top50", "Top 50", "telugu top 50", BROWSE_GROUP_TYPES),
        PlaylistCategory("type_item", "Item Songs", "telugu item songs", BROWSE_GROUP_TYPES),
        PlaylistCategory("type_romantic", "Romantic Hits", "telugu romantic hits", BROWSE_GROUP_TYPES),
    )

    // ---------- v1.1.18: suggestion languages (Workstream D) ----------

    /** One Home suggestion language: stable key, chip label, search-query term. */
    data class SuggestionLanguage(val key: String, val label: String, val queryTerm: String)

    /** Chip order on Home — locked by the user. Default = Telugu. */
    val SUGGESTION_LANGUAGES: List<SuggestionLanguage> = listOf(
        SuggestionLanguage("telugu", "Telugu", "telugu"),
        SuggestionLanguage("hindi", "Hindi", "hindi"),
        SuggestionLanguage("tamil", "Tamil", "tamil"),
        SuggestionLanguage("english", "English", "english"),
        SuggestionLanguage("malayalam", "Malayalam", "malayalam"),
        SuggestionLanguage("kannada", "Kannada", "kannada"),
        SuggestionLanguage("punjabi", "Punjabi", "punjabi"),
    )

    val DEFAULT_SUGGESTION_LANGUAGE: SuggestionLanguage = SUGGESTION_LANGUAGES.first()

    /** Resolves a persisted key; anything unknown falls back to Telugu. */
    fun suggestionLanguage(key: String?): SuggestionLanguage =
        SUGGESTION_LANGUAGES.firstOrNull { it.key == key } ?: DEFAULT_SUGGESTION_LANGUAGE

    /**
     * Re-aims a stored query template at [language]. Templates are
     * written with the DEFAULT language's term as the leading word
     * ("telugu party songs"); the term is swapped and the rest of
     * the phrasing is untouched, so the default language's output
     * is BYTE-IDENTICAL to the pre-v1.1.18 queries (his current
     * feeds do not change). A template with no language slot
     * ("tollywood hits") is returned unchanged.
     */
    fun languageQuery(template: String, language: SuggestionLanguage): String {
        val term = DEFAULT_SUGGESTION_LANGUAGE.queryTerm
        return when {
            template == term -> language.queryTerm
            template.startsWith("$term ") ->
                language.queryTerm + template.substring(term.length)
            else -> template
        }
    }

    /**
     * The deep-trending query list (canonical Telugu forms; moved
     * here from SaavnSource in v1.1.18 so the templating is unit-
     * tested). The mirrors ignore `page`, so the feed paginates by
     * query chunks — see SaavnSource.trendingChunk.
     */
    // v1.1.34 (user order): NO old-song queries in trending at
    // all — folk/item/classical/remix/older-year tail removed.
    // Every query is latest/new/current-chart leaning, and the
    // strict year filter (freshTrending) drops anything older
    // than currentYear-2 regardless of source.
    const val TRENDING_HEAD: Int = 8

    val TRENDING_QUERIES: List<String> = listOf(
        "telugu latest songs", "telugu new songs", "telugu 2026",
        "telugu trending", "telugu top songs", "telugu chartbusters",
        "telugu 2025", "telugu new hits",
        "telugu weekly top songs", "telugu top 50", "telugu hits 2026",
        "telugu latest hits", "telugu trending now", "telugu new releases",
    )

    /** Playlist-search queries that surface editorial chart playlists. */
    fun chartQueriesFor(language: SuggestionLanguage): List<String> {
        val t = language.queryTerm
        return listOf(
            "$t top 50", "$t chartbusters", "$t weekly top songs",
            "$t trending songs", "$t top songs",
        )
    }

    /** True when a playlist name reads like an editorial chart/top list. */
    fun isChartPlaylistName(name: String): Boolean {
        val n = name.lowercase()
        val chartWords = listOf(
            "top 50", "top 40", "top 30", "top 20", "top 10",
            "chartbuster", "chart", "weekly top", "trending",
            "top songs", "top hits", "hits of the week",
        )
        val oldWords = listOf(
            "old", "evergreen", "classic", "90s", "80s", "70s",
            "retro", "golden", "all time", "best of",
        )
        return chartWords.any { it in n } && oldWords.none { it in n }
    }

    /**
     * v1.1.34 strict trending freshness: songs older than
     * currentYear-2 are DROPPED (not demoted). Unknown-year songs
     * survive only from a realtime chart list, capped at a
     * minority (at most 1 unknown per 3 dated songs kept).
     * Input order is preserved (chart order stays chart order).
     */
    fun freshTrending(
        tracks: List<AudioTrack>,
        currentYear: Int,
        fromChart: Boolean,
    ): List<AudioTrack> {
        val dated = tracks.filter {
            it.releaseYear >= currentYear - 2 && it.releaseYear > 0
        }
        if (!fromChart) return dated
        val unknownCap = dated.size / 3
        var unknownKept = 0
        return tracks.filter { track ->
            when {
                track.releaseYear >= currentYear - 2 && track.releaseYear > 0 -> true
                track.releaseYear <= 0 && unknownKept < unknownCap -> {
                    unknownKept++
                    true
                }
                else -> false
            }
        }
    }

    fun trendingQueriesFor(language: SuggestionLanguage): List<String> =
        TRENDING_QUERIES.map { languageQuery(it, language) }

    /**
     * v1.1.32: trending rotation. The feed used fixed queries in a
     * fixed order, so the same sequence came back every day and
     * every pull-refresh. The seed changes with the day and with
     * each pull-refresh, and stays stable within one day+refresh
     * so tab returns never reshuffle.
     */
    fun trendingRotationSeed(epochDay: Long, refreshCount: Int): Long =
        epochDay * 1_000_003L + refreshCount.toLong() * 97L + 17L

    /**
     * Deterministic seeded rotation of a trending list: same seed
     * gives the same order, a new day or pull-refresh gives a new
     * order, no song is lost or duplicated, and recently played
     * songs are demoted to the end (kept, not removed).
     */
    fun <T> rotateTrending(
        list: List<T>,
        seed: Long,
        recentIds: Set<String>,
        idOf: (T) -> String,
    ): List<T> {
        if (list.size < 2) return list
        val shuffled = list.shuffled(kotlin.random.Random(seed))
        if (recentIds.isEmpty()) return shuffled
        val (recent, fresh) = shuffled.partition { idOf(it) in recentIds }
        return fresh + recent
    }

    /**
     * v1.1.32: query rotation + live years. The canonical list's
     * hardcoded years are re-based on [currentYear] so new
     * releases surface every year, and the query order rotates by
     * [rotation] so different query chunks lead the feed.
     */
    fun trendingQueriesFor(
        language: SuggestionLanguage,
        rotation: Int,
        currentYear: Int,
    ): List<String> {
        val rebased = TRENDING_QUERIES.map { q ->
            q.replace("2026", currentYear.toString())
                .replace("2025", (currentYear - 1).toString())
                .replace("2024", (currentYear - 2).toString())
        }.map { languageQuery(it, language) }
        if (rebased.isEmpty()) return rebased
        // v1.1.33: rotate only inside the new-leaning head so an
        // old-leaning query can never lead the carousel.
        val headSize = minOf(TRENDING_HEAD, rebased.size)
        val head = rebased.take(headSize)
        val tail = rebased.drop(headSize)
        val shift = ((rotation % headSize) + headSize) % headSize
        return head.drop(shift) + head.take(shift) + tail
    }

    /** The broad movie-playlist query set (canonical Telugu forms). */
    val PLAYLIST_QUERIES: List<String> = listOf(
        "telugu", "telugu movie songs", "telugu hits", "tollywood hits",
        "telugu melody songs", "telugu love songs", "telugu mass songs",
        "telugu 2025 hits", "telugu 2024 hits", "telugu old songs",
        "telugu folk songs", "telugu romantic songs",
    )

    /**
     * [PLAYLIST_QUERIES] for [language]: slotted templates are
     * re-aimed; the slot-less Telugu-specific phrasing
     * ("tollywood hits" — Tollywood IS the Telugu industry) serves
     * the default language only and drops out for the others
     * instead of returning Telugu results under a Hindi label.
     */
    fun playlistQueriesFor(language: SuggestionLanguage): List<String> =
        PLAYLIST_QUERIES.mapNotNull { q ->
            val mapped = languageQuery(q, language)
            if (mapped == q && language != DEFAULT_SUGGESTION_LANGUAGE) null else mapped
        }

    /** The Archive movie-playlist query for [language] (Telugu form = [TELUGU_PLAYLIST_QUERY]). */
    fun archivePlaylistQuery(language: SuggestionLanguage): String =
        "mediatype:audio AND title:(${language.queryTerm}) " +
            "AND title:(songs OR soundtrack OR movie)"

    /**
     * The Home feed fetch stamp (v1.1.12's guard, v1.1.18 extended
     * with the suggestion language): a feed refetches only when its
     * stored stamp differs from this string.
     */
    fun homeFeedStamp(
        sourceSignature: String,
        languageKey: String,
        refreshToken: Int,
        epochDay: Long = 0L,
    ): String = "$sourceSignature|$languageKey|$refreshToken|$epochDay"

    /**
     * The one playlist-list dedupe (v1.1.11): by playlist key, then
     * by normalised name — the same playlist surfaces under several
     * phrasings with different ids. Used by the browse category
     * fetch; order is preserved (first occurrence wins).
     */
    fun dedupePlaylists(list: List<AlbumInfo>): List<AlbumInfo> =
        list.distinctBy { it.key }.distinctBy { it.name.trim().lowercase() }

    // ---------- v1.1.11: playlist pagination (pure, tested) ----------

    /**
     * The mirrors cap one playlist-detail response at 50 songs and
     * paginate with a 1-based `page` parameter (page 0 ≡ page 1;
     * verified live 24 Nov 2026). [PLAYLIST_PAGE_SIZE] is that cap;
     * [PLAYLIST_MAX_SONGS] is the hard stop so a pathological list
     * can never page forever.
     */
    const val PLAYLIST_PAGE_SIZE = 50
    const val PLAYLIST_MAX_SONGS = 500

    /**
     * Whether another playlist page should be fetched: only when
     * the last page came back FULL (a short page is the list's end)
     * and the hard cap has not been reached. The declared counts in
     * search metadata and in the detail payload are both unreliable
     * (live probe: search said 100, the detail echoed its own page
     * size, the playlist truly held 50), so neither gates paging —
     * the short page is the only terminator besides the cap.
     */
    fun shouldFetchNextPlaylistPage(loadedCount: Int, lastPageCount: Int): Boolean =
        lastPageCount >= PLAYLIST_PAGE_SIZE && loadedCount < PLAYLIST_MAX_SONGS

    // ---------- v1.1.10: name badge configuration (pure, tested) ----------

    /** Colour modes for the Home name badge. */
    const val BADGE_COLOR_RAINBOW = "rainbow"
    const val BADGE_COLOR_SINGLE = "single"
    const val BADGE_COLOR_GRADIENT = "gradient"
    const val BADGE_COLOR_THEME = "theme"

    /** Animation modes for the Home name badge. */
    const val BADGE_ANIM_BREATHE = "breathe"
    const val BADGE_ANIM_WAVE = "wave"
    const val BADGE_ANIM_PULSE = "pulse"
    const val BADGE_ANIM_NONE = "none"
    // v1.1.18 (Workstream C): two more animations.
    const val BADGE_ANIM_BOUNCE = "bounce"
    const val BADGE_ANIM_SHIMMER = "shimmer"

    // v1.1.18 (Workstream C): text-case modes.
    const val BADGE_CASE_ASIS = "asis"
    const val BADGE_CASE_UPPER = "upper"
    const val BADGE_CASE_LOWER = "lower"
    const val BADGE_CASE_CAPITALIZE = "capitalize"

    // v1.1.18 (Workstream C): rainbow palette keys.
    const val BADGE_PALETTE_CLASSIC = "classic"
    const val BADGE_PALETTE_NEON = "neon"
    const val BADGE_PALETTE_PASTEL = "pastel"
    const val BADGE_PALETTE_FIRE = "fire"
    const val BADGE_PALETTE_OCEAN = "ocean"

    // v1.1.18 (Workstream C): gradient directions.
    const val BADGE_GRAD_HORIZONTAL = "horizontal"
    const val BADGE_GRAD_VERTICAL = "vertical"
    const val BADGE_GRAD_DIAGONAL = "diagonal"

    // v1.1.18 (Workstream C): Home alignment.
    const val BADGE_ALIGN_LEFT = "left"
    const val BADGE_ALIGN_CENTRE = "centre"
    const val BADGE_ALIGN_RIGHT = "right"

    /** Glow colour modes: each letter's own colour, or one chosen colour. */
    const val BADGE_GLOW_MATCH = "match"
    const val BADGE_GLOW_SINGLE = "single"

    /**
     * The v1.1.9 M2 rainbow spread — seven hues assigned per
     * non-space letter, cycling. Dark-theme values first; the light
     * theme uses deeper shades of the same hues. For "Sai Teja"
     * these reproduce the shipped M2 look EXACTLY (S red-orange →
     * a amber → i green → T teal → e blue → j violet → a magenta).
     */
    val BADGE_RAINBOW_DARK: List<Long> = listOf(
        0xFFFF7043, 0xFFFFCA28, 0xFF66BB6A, 0xFF26C6DA,
        0xFF42A5F5, 0xFFAB47BC, 0xFFEC407A,
    )
    val BADGE_RAINBOW_LIGHT: List<Long> = listOf(
        0xFFE64A19, 0xFFF57F17, 0xFF2E7D32, 0xFF00838F,
        0xFF1565C0, 0xFF6A1B9A, 0xFFAD1457,
    )

    /** Swatch presets offered for single colours and gradient ends (ARGB). */
    val BADGE_SWATCHES: List<Long> = listOf(
        0xFFFF7043, 0xFFFFCA28, 0xFF66BB6A, 0xFF26C6DA,
        0xFF42A5F5, 0xFFAB47BC, 0xFFEC407A, 0xFFFF5252,
        0xFF1ED760, 0xFFFFB300, 0xFF8E6BF1, 0xFFFFFFFF,
    )

    // v1.1.18 (Workstream C): the extra rainbow palettes, seven
    // hues each like the classic spread, dark-theme values plus a
    // deeper light-theme cut of the same hues.
    val BADGE_NEON_DARK: List<Long> = listOf(
        0xFF00E5FF, 0xFF76FF03, 0xFFFFEA00, 0xFFFF4081,
        0xFF7C4DFF, 0xFF00FFA3, 0xFFFF6D00,
    )
    val BADGE_NEON_LIGHT: List<Long> = listOf(
        0xFF0097A7, 0xFF558B2F, 0xFFF9A825, 0xFFC2185B,
        0xFF4527A0, 0xFF00897B, 0xFFE65100,
    )
    val BADGE_PASTEL_DARK: List<Long> = listOf(
        0xFFFFB3BA, 0xFFFFDFBA, 0xFFFDFD96, 0xFFBAFFC9,
        0xFFBAE1FF, 0xFFE3BAFF, 0xFFFFC9DE,
    )
    val BADGE_PASTEL_LIGHT: List<Long> = listOf(
        0xFFE57373, 0xFFFFB74D, 0xFFFBC02D, 0xFF81C784,
        0xFF64B5F6, 0xFFBA68C8, 0xFFF06292,
    )
    val BADGE_FIRE_DARK: List<Long> = listOf(
        0xFFFFD600, 0xFFFFAB00, 0xFFFF9100, 0xFFFF6D00,
        0xFFFF3D00, 0xFFDD2C00, 0xFFFFAB91,
    )
    val BADGE_FIRE_LIGHT: List<Long> = listOf(
        0xFFF9A825, 0xFFFF8F00, 0xFFEF6C00, 0xFFE65100,
        0xFFD84315, 0xFFBF360C, 0xFF8E0000,
    )
    val BADGE_OCEAN_DARK: List<Long> = listOf(
        0xFF84FFFF, 0xFF4DD0E1, 0xFF29B6F6, 0xFF039BE5,
        0xFF3D5AFE, 0xFF00BFA5, 0xFF64FFDA,
    )
    val BADGE_OCEAN_LIGHT: List<Long> = listOf(
        0xFF00838F, 0xFF0097A7, 0xFF0288D1, 0xFF01579B,
        0xFF283593, 0xFF00796B, 0xFF00695C,
    )

    /** The rainbow palette for [paletteKey] (unknown keys fall back to Classic). */
    fun badgeRainbowPalette(paletteKey: String, dark: Boolean): List<Long> = when (paletteKey) {
        BADGE_PALETTE_NEON -> if (dark) BADGE_NEON_DARK else BADGE_NEON_LIGHT
        BADGE_PALETTE_PASTEL -> if (dark) BADGE_PASTEL_DARK else BADGE_PASTEL_LIGHT
        BADGE_PALETTE_FIRE -> if (dark) BADGE_FIRE_DARK else BADGE_FIRE_LIGHT
        BADGE_PALETTE_OCEAN -> if (dark) BADGE_OCEAN_DARK else BADGE_OCEAN_LIGHT
        else -> if (dark) BADGE_RAINBOW_DARK else BADGE_RAINBOW_LIGHT
    }

    /**
     * The complete name-badge configuration. [DEFAULT] is exactly
     * the v1.1.9 M2 look: "Sai Teja", system Sans, Bold, 22 sp (the
     * greeting's headlineSmall), rainbow letters, glow on at the
     * shipped alphas/radius, per-letter breathing on a 2.6 s loop.
     */
    data class BadgeConfig(
        val text: String = "Sai Teja",
        val fontKey: String = "sans",
        val weightKey: String = "bold",
        val italic: Boolean = false,
        val sizeSp: Float = 22f,
        val letterSpacingSp: Float = 0f,
        val colorMode: String = BADGE_COLOR_RAINBOW,
        val singleArgb: Long = 0xFFFFCA28,
        val gradStartArgb: Long = 0xFFFF7043,
        val gradEndArgb: Long = 0xFFAB47BC,
        val glowEnabled: Boolean = true,
        val glowIntensity: Float = 1.0f,
        val glowRadius: Float = 18f,
        val glowColorMode: String = BADGE_GLOW_MATCH,
        val glowArgb: Long = 0xFFFFCA28,
        val animMode: String = BADGE_ANIM_BREATHE,
        val animDurationMs: Int = 2600,
        // v1.1.18 (Workstream C): every default below reproduces
        // the current look exactly — the new controls change
        // nothing until the user touches them.
        val caseMode: String = BADGE_CASE_ASIS,
        val rainbowPalette: String = BADGE_PALETTE_CLASSIC,
        val rainbowReverse: Boolean = false,
        val gradDirection: String = BADGE_GRAD_HORIZONTAL,
        val outlineEnabled: Boolean = false,
        val outlineWidth: Float = 1.5f,
        val shadowEnabled: Boolean = false,
        val shadowStrength: Float = 0.5f,
        val homeAlign: String = BADGE_ALIGN_CENTRE,
        val underline: Boolean = false,
        val opacity: Float = 1.0f,
    ) {
        companion object {
            val DEFAULT = BadgeConfig()
        }
    }

    /** The text the badge actually renders: the case transform applied. */
    fun badgeDisplayText(text: String, caseMode: String): String = when (caseMode) {
        BADGE_CASE_UPPER -> text.uppercase()
        BADGE_CASE_LOWER -> text.lowercase()
        BADGE_CASE_CAPITALIZE -> text.lowercase().split(' ').joinToString(" ") { word ->
            word.replaceFirstChar { c -> c.uppercase() }
        }
        else -> text
    }

    /**
     * v1.1.18 (Workstream C — the letter-spacing fix): whether a
     * spacing gap belongs AFTER the character at [charIndex] in
     * [text]. Spacing lives strictly BETWEEN two letters of the
     * same word — never after the last letter, never next to a
     * space (the word space is its own gap). The composable
     * realises spacing as explicit spacers from this table instead
     * of TextStyle.letterSpacing, which appended the full spacing
     * after EVERY letter (last one included) and doubled it beside
     * spaces — the v1.1.10 "spacing not working properly" defect.
     */
    fun badgeHasGapAfter(text: String, charIndex: Int): Boolean {
        if (charIndex < 0 || charIndex >= text.length - 1) return false
        return text[charIndex] != ' ' && text[charIndex + 1] != ' '
    }

    /** The gradient interpolation parameter of one letter (0 at the first, 1 at the last). */
    fun badgeGradientT(letterIndex: Int, letterCount: Int): Float =
        if (letterCount <= 1) 0f else letterIndex.toFloat() / (letterCount - 1)

    private fun lerpArgb(a: Long, b: Long, t: Float): Long {
        val tt = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Long {
            val av = (a shr shift) and 0xFF
            val bv = (b shr shift) and 0xFF
            return av + ((bv - av) * tt).toLong()
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * The colour of one badge letter. [letterIndex] counts NON-SPACE
     * letters only (spaces take no colour); [letterCount] is the
     * total non-space letter count (gradient denominator).
     */
    fun badgeLetterArgb(
        config: BadgeConfig,
        letterIndex: Int,
        letterCount: Int,
        themeArgb: Long,
        dark: Boolean,
    ): Long = when (config.colorMode) {
        BADGE_COLOR_SINGLE -> config.singleArgb
        BADGE_COLOR_GRADIENT -> lerpArgb(
            config.gradStartArgb, config.gradEndArgb,
            badgeGradientT(letterIndex, letterCount),
        )
        BADGE_COLOR_THEME -> themeArgb
        else -> {
            // v1.1.18: palette choice + optional reversed order.
            // Reverse maps the letter onto the palette from the
            // other end of the name before the mod-7 cycle.
            val palette = badgeRainbowPalette(config.rainbowPalette, dark)
            val effective = if (config.rainbowReverse) {
                (letterCount - 1 - letterIndex).coerceAtLeast(0)
            } else {
                letterIndex
            }
            palette[((effective % 7) + 7) % 7]
        }
    }

    /**
     * The 0..1 "wave" driving one letter's glow/scale at animation
     * [phase] (radians, one full loop = 2π):
     * breathe = the v1.1.9 per-letter staggered sine; wave = the
     * same sine with a wider per-letter step, so the bright point
     * visibly travels; pulse = one shared sine for the whole name;
     * none = a flat mid value.
     */
    fun badgeLetterWave(animMode: String, phase: Float, letterIndex: Int): Float =
        when (animMode) {
            BADGE_ANIM_WAVE -> 0.5f + 0.5f * kotlin.math.sin(phase - letterIndex * 1.15f)
            BADGE_ANIM_PULSE -> 0.5f + 0.5f * kotlin.math.sin(phase)
            BADGE_ANIM_NONE -> 0.5f
            // v1.1.18: Bounce's glow/scale wave rides the hop curve;
            // Shimmer letters neither scale nor pulse (the sweep is
            // a colour effect, computed by badgeShimmerBoost).
            BADGE_ANIM_BOUNCE -> badgeLetterBounce(animMode, phase, letterIndex)
            BADGE_ANIM_SHIMMER -> 0.5f
            else -> 0.5f + 0.5f * kotlin.math.sin(phase - letterIndex * 0.55f)
        }

    /**
     * v1.1.18: Bounce hop height for one letter, 0..1 — a squared
     * half-sine staggered per letter, so the hop travels along the
     * name. 0 for every other animation mode.
     */
    fun badgeLetterBounce(animMode: String, phase: Float, letterIndex: Int): Float {
        if (animMode != BADGE_ANIM_BOUNCE) return 0f
        val s = kotlin.math.sin(phase - letterIndex * 0.9f)
        return if (s > 0f) s * s else 0f
    }

    /**
     * v1.1.18: Shimmer brightness boost for one letter, 0..1 — a
     * gaussian light spot whose centre sweeps from just before the
     * first letter to just past the last over one animation loop.
     */
    fun badgeShimmerBoost(phase: Float, letterIndex: Int, letterCount: Int): Float {
        if (letterCount <= 0) return 0f
        val cycle = ((phase / (2.0 * Math.PI)).toFloat() % 1f + 1f) % 1f
        val centre = -1f + cycle * (letterCount + 1f)
        val d = (letterIndex - centre) / 0.7f
        return kotlin.math.exp(-(d * d).toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /** A letter's colour under the Shimmer sweep: lerped toward white by [boost]. */
    fun badgeShimmerArgb(argb: Long, boost: Float): Long =
        lerpArgb(argb, 0xFFFFFFFF, (boost.coerceIn(0f, 1f) * 0.55f))

    /**
     * Glow shadow alpha for one letter at [wave]: the v1.1.9 curves
     * (dark 0.35+0.55·wave, light 0.15+0.35·wave) scaled by the
     * user's intensity, clamped to a valid alpha.
     */
    fun badgeGlowAlpha(wave: Float, dark: Boolean, intensity: Float): Float {
        val base = if (dark) 0.35f + 0.55f * wave else 0.15f + 0.35f * wave
        return (base * intensity).coerceIn(0f, 1f)
    }

    /** Letter scale at [wave] — the v1.1.9 breathing scale (0.97..1.02). */
    fun badgeLetterScale(wave: Float): Float = 0.97f + 0.05f * wave

    private object Rx {
        val MULTI_SPACE = Regex("\\s+")
        val NON_ALNUM_SPACE = Regex("[^a-z0-9 ]")
        val NON_ALNUM = Regex("[^a-z0-9]")
        val PAREN_BRACKET_CAPTURE = Regex("[\\(\\[]([^\\(\\)\\[\\]]*)[\\)\\]]")
        val PAREN_BRACKET_ANY = Regex("[\\(\\[][^\\(\\)\\[\\]]*[\\)\\]]")
        val FEAT_SPLIT = Regex("\\b(feat\\.?|ft\\.?|featuring)\\b")
        val FEAT_SPLIT_ICASE = Regex("(?i)\\b(feat\\.?|ft\\.?|featuring)\\b")
        val FILE_INVALID_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
        val SAAVN_SUCCESS = Regex("\"success\"\\s*:\\s*true")
        val CHART_SPAM_TITLE = Regex("^\\d{4}\\s*[-–].*(tollywood|bollywood|kollywood|hits|special)")
        val OMPS_PAREN = Regex("(?i)\\(original motion picture soundtrack\\)")
        val OMPS_DASH = Regex("(?i)[-–]\\s*original motion picture soundtrack\\s*$")
        val LUCENE_BOOL_OPS = setOf("AND", "OR", "NOT", "TO")
        val KNOWN_AUDIO_EXTS = setOf(
            "mp3", "m4a", "mp4", "aac", "flac", "ogg", "opus", "wav", "wma", "alac", "webm", "3gp",
        )
        val VERSION_WORDS_RX: Map<String, Regex> by lazy {
            VERSION_WORDS.associateWith { w -> Regex("\\b" + Regex.escape(w) + "\\b") }
        }
        val MOVIE_LANG_DASH_RX: List<Regex> by lazy {
            MOVIE_LANG_SUFFIXES.map { lang -> Regex("(?i)[-–]\\s*$lang\\s*$") }
        }
        val MOVIE_LANG_PAREN_RX: List<Regex> by lazy {
            MOVIE_LANG_SUFFIXES.map { lang -> Regex("(?i)\\($lang\\)\\s*$") }
        }
    }

}
