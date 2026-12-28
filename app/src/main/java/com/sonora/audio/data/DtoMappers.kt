package com.sonora.audio.data

import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure DTO -> domain mappers for the remote catalogs (Phase 5).
 * Kept free of Android/network dependencies so the mapping rules are
 * unit-testable on the JVM; the source classes fetch JSON and delegate
 * here.
 */
object DtoMappers {

    /** v1.1.31 data saver: cap stream quality at 96 kbps. */
    @Volatile var dataSaver: Boolean = false

    private val IMAGE_DIM_REGEX = Regex("""(\d+)x(\d+)""")
    private val BITRATE_DIGITS_REGEX = Regex("""\d+""")

    private fun JSONObject.optStr(key: String): String {
        if (isNull(key)) return ""
        return when (val v = opt(key)) {
            null, JSONObject.NULL -> ""
            is JSONArray -> {
                if (v.length() == 0 || v.isNull(0)) "" else v.opt(0)?.toString().orEmpty()
            }
            else -> v.toString()
        }
    }

    private fun safeHttpUrl(raw: String?): String? {
        val u = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
        if (u.any { it.isWhitespace() || it.code < 0x20 }) return null
        return if (u.startsWith("https://", ignoreCase = true) ||
            u.startsWith("http://", ignoreCase = true)
        ) u else null
    }

    private fun safeEncodeSeg(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun safeDurationMs(sec: Double): Long =
        if (!sec.isFinite() || sec <= 0.0) 0L
        else (sec.coerceAtMost(86_400.0) * 1000.0).toLong().coerceAtLeast(0L)

    /** Audius /v1/tracks item -> unified Track. [streamHost] builds the stream URL. */
    fun audiusTrack(j: JSONObject, streamHost: String, appName: String): AudioTrack? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        val host = safeHttpUrl(streamHost)?.trimEnd('/') ?: return null
        val user = j.optJSONObject("user")
        val artwork = j.optJSONObject("artwork")
        val art = safeHttpUrl(artwork?.optStr("480x480"))
            ?: safeHttpUrl(artwork?.optStr("150x150"))
        val artistName = user?.optStr("name")?.takeIf { it.isNotBlank() } ?: "Audius Artist"
        val encId = safeEncodeSeg(id)
        val encApp = safeEncodeSeg(appName.ifBlank { "SonoraPro" })
        return AudioTrack(
            id = "audius_$id",
            sourceType = SourceTypes.AUDIUS,
            title = j.optStr("title").ifBlank { "Untitled" },
            artist = artistName,
            album = j.optStr("genre").ifBlank { "Audius" },
            durationMs = j.optLong("duration").coerceAtLeast(0L) * 1000L,
            mediaUri = "$host/v1/tracks/$encId/stream?app_name=$encApp",
            artworkUri = art,
            attribution = "Audius — " + (user?.optStr("name") ?: ""),
            isCacheable = j.optBoolean("is_downloadable", false),
            folderPath = "audius.co",
        )
    }

    /** Jamendo /v3.0/tracks item -> unified Track. */
    fun jamendoTrack(j: JSONObject): AudioTrack? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        val mediaUri = safeHttpUrl(j.optStr("audio")) ?: return null
        return AudioTrack(
            id = "jamendo_$id",
            sourceType = SourceTypes.JAMENDO,
            title = j.optStr("name").ifBlank { "Untitled" },
            artist = j.optStr("artist_name").ifBlank { "Jamendo Artist" },
            album = j.optStr("album_name").ifBlank { "Jamendo" },
            durationMs = j.optLong("duration").coerceAtLeast(0L) * 1000L,
            mediaUri = mediaUri,
            artworkUri = safeHttpUrl(j.optStr("image")),
            attribution = "Jamendo — " + j.optStr("artist_name"),
            // Offline caching (Phase 7) must respect this flag.
            isCacheable = j.optBoolean("audiodownload_allowed", false),
            folderPath = "jamendo.com",
        )
    }

    /**
     * Internet Archive /metadata/{id} document -> unified Track.
     * Picks the highest-quality audio file (FLAC > MP3 > OGG via
     * [SonoraLogic.selectBestArchiveFile]) and builds the encoded
     * archive.org/download stream URL.
     */
    fun archiveTrack(
        root: JSONObject,
        identifier: String,
        fallbackTitle: String,
        fallbackCreator: String,
    ): AudioTrack? {
        if (identifier.isBlank() || root.optJSONArray("files") == null) return null
        val files = archiveFiles(root)
        val best = SonoraLogic.selectBestArchiveFile(files) ?: return null
        val meta = root.optJSONObject("metadata")
        val realTitle = meta?.optStr("title")?.ifBlank { null } ?: fallbackTitle
        val realCreator = meta?.optStr("creator")?.ifBlank { null } ?: fallbackCreator
        val encId = safeEncodeSeg(identifier)
        return AudioTrack(
            id = "archive_$identifier",
            sourceType = SourceTypes.ARCHIVE,
            title = realTitle,
            artist = realCreator,
            album = "Internet Archive",
            durationMs = safeDurationMs(best.lengthSec),
            mediaUri = SonoraLogic.archiveStreamUrl(identifier, best.name),
            artworkUri = "https://archive.org/services/img/$encId",
            mimeType = when (SonoraLogic.archiveFormatRank(best.format)) {
                0 -> "audio/flac"; 1 -> "audio/mpeg"; 2 -> "audio/ogg"; else -> null
            },
            // v1.1.3: real values only when the metadata states them.
            sampleRateHz = best.sampleRateHz.coerceAtLeast(0),
            bitDepth = best.bitDepth.coerceAtLeast(0),
            attribution = "Internet Archive — $identifier",
            isCacheable = true,
            // v1.1.3 (item 18): matches the AlbumInfo key ArchiveSource
            // derives from this track ("archive_album_" + track.id).
            albumKey = "archive_album_archive_$identifier",
            folderPath = "archive.org/$identifier",
        )
    }

    /** Parses the "files" array of an Archive metadata document. */
    fun archiveFiles(root: JSONObject): List<ArchiveFile> {
        val filesJson = root.optJSONArray("files") ?: return emptyList()
        val files = ArrayList<ArchiveFile>()
        for (i in 0 until filesJson.length()) {
            val f = filesJson.optJSONObject(i) ?: continue
            val name = f.optStr("name")
            if (name.isBlank()) continue
            val lenSec = f.optStr("length").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            files += ArchiveFile(
                name = name,
                format = f.optStr("format"),
                sizeBytes = f.optStr("size").toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                lengthSec = lenSec,
                original = f.optStr("original"),
                fileTitle = f.optStr("title"),
                // Rare but real: some Archive metadata entries state
                // these explicitly. Absent = 0 = unknown, never guessed.
                sampleRateHz = (f.optStr("sample_rate").toIntOrNull()
                    ?: f.optStr("samplerate").toIntOrNull() ?: 0).coerceAtLeast(0),
                bitDepth = (f.optStr("bit_depth").toIntOrNull()
                    ?: f.optStr("bitdepth").toIntOrNull() ?: 0).coerceAtLeast(0),
            )
        }
        return files
    }

    /** Unique-song count of an Archive item (derivatives collapsed). */
    fun archiveSongCount(root: JSONObject): Int =
        SonoraLogic.uniqueArchiveSongs(archiveFiles(root)).size

    /** Why archiveTrack() would return null for this document, or null if it succeeds. */
    fun archiveDropReason(root: JSONObject): String? {
        val filesJson = root.optJSONArray("files") ?: return "metadata has no files array"
        if (filesJson.length() == 0) return "metadata files array is empty"
        val songs = SonoraLogic.uniqueArchiveSongs(archiveFiles(root))
        if (songs.isEmpty()) return "no playable audio file in metadata"
        return null
    }

    /**
     * v1.1.1: an Archive item as an ALBUM — one track per unique song
     * (best format per song), each with its own stream URL, album set to
     * the item title so detail screens group naturally.
     */
    fun archiveAlbumTracks(
        root: JSONObject,
        identifier: String,
        fallbackTitle: String,
        fallbackCreator: String,
    ): List<AudioTrack> {
        if (identifier.isBlank()) return emptyList()
        val songs = SonoraLogic.uniqueArchiveSongs(archiveFiles(root))
        val meta = root.optJSONObject("metadata")
        val albumTitle = meta?.optStr("title")?.ifBlank { null } ?: fallbackTitle
        val creator = meta?.optStr("creator")?.ifBlank { null } ?: fallbackCreator
        val encId = safeEncodeSeg(identifier)
        return songs.mapIndexed { index, file ->
            val songTitle = file.fileTitle.ifBlank {
                file.name.substringBeforeLast('.').replace('_', ' ').trim()
            }
            AudioTrack(
                id = "archive_${identifier}_$index",
                sourceType = SourceTypes.ARCHIVE,
                title = songTitle.ifBlank { albumTitle },
                artist = creator,
                album = albumTitle,
                durationMs = safeDurationMs(file.lengthSec),
                mediaUri = SonoraLogic.archiveStreamUrl(identifier, file.name),
                artworkUri = "https://archive.org/services/img/$encId",
                mimeType = when (SonoraLogic.archiveFormatRank(file.format)) {
                    0 -> "audio/flac"; 1 -> "audio/mpeg"; 2 -> "audio/ogg"; else -> null
                },
                sampleRateHz = file.sampleRateHz.coerceAtLeast(0),
                bitDepth = file.bitDepth.coerceAtLeast(0),
                attribution = "Internet Archive — $identifier",
                isCacheable = true,
                albumKey = "archive_album_archive_$identifier",
                folderPath = "archive.org/$identifier",
            )
        }
    }

    // ---------- v1.1.2: JioSaavn (unofficial public API mirrors) ----------
    // Live-verified shapes (23 Nov 2026, saavn.sumit.co): song objects
    // carry downloadUrl[] (12..320kbps) and image[] (50/150/500px)
    // directly in search results; names arrive HTML-entity-encoded
    // (&quot; etc.) and need decoding; language is a plain string.

    /** Decodes the handful of HTML entities the Saavn API emits in names. */
    fun decodeHtml(s: String): String = s
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    /** Best image URL from a Saavn image array: largest dimension wins (500x500 > 150x150 > 50x50). */
    fun saavnImage(j: JSONObject): String? {
        val arr = j.optJSONArray("image") ?: return null
        var best: String? = null
        var bestRank = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = safeHttpUrl(o.optStr("url")) ?: continue
            val quality = o.optStr("quality")
            val m = IMAGE_DIM_REGEX.find(quality)
            val rank = if (m != null) {
                (m.groupValues[1].toIntOrNull() ?: 0) * (m.groupValues[2].toIntOrNull() ?: 0)
            } else {
                when (quality) {
                    "500x500" -> 250_000
                    "150x150" -> 22_500
                    "50x50" -> 2_500
                    else -> 1
                }
            }
            if (rank > bestRank) { bestRank = rank; best = url }
        }
        return best
    }

    private fun saavnStreamSelection(j: JSONObject, useDataSaver: Boolean): Pair<String, Int>? {
        val arr = j.optJSONArray("downloadUrl") ?: return null
        var best: String? = null
        var bestKbps = -1
        var saverBest: String? = null
        var saverBestKbps = -1
        var lowest: String? = null
        var lowestKbps = Int.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = safeHttpUrl(o.optStr("url")) ?: continue
            val kbps = BITRATE_DIGITS_REGEX.find(o.optStr("quality"))?.value?.toIntOrNull() ?: 0
            if (kbps > bestKbps) { bestKbps = kbps; best = url }
            if (kbps in 1..96 && kbps > saverBestKbps) { saverBestKbps = kbps; saverBest = url }
            if (kbps in 1 until lowestKbps) { lowestKbps = kbps; lowest = url }
        }
        return if (useDataSaver) {
            when {
                saverBest != null -> saverBest to saverBestKbps.coerceAtLeast(0)
                lowest != null -> lowest to lowestKbps.coerceAtLeast(0)
                best != null -> best to bestKbps.coerceAtLeast(0)
                else -> null
            }
        } else {
            best?.let { it to bestKbps.coerceAtLeast(0) }
        }
    }

    /** Highest-quality stream URL from a downloadUrl array (or <=96 kbps in data-saver mode). */
    fun saavnStreamUrl(j: JSONObject): String? =
        saavnStreamSelection(j, dataSaver)?.first

    /** Chosen stream bitrate (kbps) for a song object, 0 when no downloadUrl. */
    fun saavnBitrateKbps(j: JSONObject): Int =
        saavnStreamSelection(j, dataSaver)?.second ?: 0

    /** Primary artist names of a Saavn song/album object, joined for display. */
    fun saavnArtists(j: JSONObject): String {
        val artists = j.optJSONObject("artists") ?: return ""
        val primary = artists.optJSONArray("primary")
        val names = ArrayList<String>()
        if (primary != null) {
            for (i in 0 until primary.length()) {
                val n = primary.optJSONObject(i)?.optStr("name")?.let { decodeHtml(it) }
                if (!n.isNullOrBlank() && n !in names) names += n
            }
        }
        if (names.isEmpty()) {
            val all = artists.optJSONArray("all")
            if (all != null) {
                for (i in 0 until all.length()) {
                    val o = all.optJSONObject(i) ?: continue
                    if (o.optStr("role") != "singer") continue
                    val n = decodeHtml(o.optStr("name"))
                    if (n.isNotBlank() && n !in names) names += n
                }
            }
        }
        return names.joinToString(", ")
    }

    /** Saavn song object -> unified Track. Stream URL comes from the payload's downloadUrl. */
    fun saavnTrack(j: JSONObject, useDataSaver: Boolean = dataSaver): AudioTrack? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        val (stream, kbps) = saavnStreamSelection(j, useDataSaver) ?: return null
        val albumObj = j.optJSONObject("album")
        // v1.1.9 (brand sweep): no JioSaavn branding in ANY mapped
        // field — these strings render across the whole UI. The
        // attribution is the artist alone (older persisted payloads
        // with the brand prefix are stripped at display time by
        // SonoraLogic.displayAttribution).
        val artist = saavnArtists(j).ifBlank { "Unknown Artist" }
        val year = (j.optStr("year").toIntOrNull() ?: j.optInt("year", 0)).coerceAtLeast(0)
        return AudioTrack(
            id = "saavn_$id",
            sourceType = SourceTypes.SAAVN,
            title = decodeHtml(j.optStr("name")).ifBlank { "Untitled" },
            artist = artist,
            album = albumObj?.optStr("name")?.let { decodeHtml(it) }
                ?.ifBlank { "Unknown Album" } ?: "Unknown Album",
            durationMs = j.optLong("duration").coerceAtLeast(0L) * 1000L,
            mediaUri = stream,
            artworkUri = saavnImage(j),
            mimeType = "audio/mp4",
            bitrateKbps = kbps,
            attribution = artist,
            // Unofficial API: no download-permission signal; streaming only.
            isCacheable = false,
            // v1.1.3 (item 18): the song's own album id from the API,
            // as the AlbumInfo key the detail path expects.
            albumKey = albumObj?.optStr("id")?.trim()?.takeIf { it.isNotBlank() }
                ?.let { "saavn_album_$it" } ?: "",
            folderPath = "jiosaavn.com",
            // v1.1.33: release year for trending new-song bias.
            releaseYear = year,
        )
    }

    /**
     * Maps a Saavn songs array. When [preferTelugu] is set, tracks whose
     * language is "telugu" come first (stable partition — nothing is
     * dropped, order inside each group is the API's own ranking).
     */
    fun saavnTracks(
        items: List<JSONObject>,
        preferTelugu: Boolean,
        // v1.1.18 (Workstream D): the language whose tracks pin
        // first when [preferTelugu] is set — the flag's name is
        // historical (Telugu was the only suggestion language
        // before v1.1.18); the pinned language now follows the
        // query's language.
        preferLanguage: String = "telugu",
        useDataSaver: Boolean = dataSaver,
    ): List<AudioTrack> {
        val mapped = items.mapNotNull { j ->
            val t = saavnTrack(j, useDataSaver) ?: return@mapNotNull null
            (j.optStr("language").equals(preferLanguage, ignoreCase = true)) to t
        }
        if (!preferTelugu) return mapped.map { it.second }
        val (preferred, rest) = mapped.partition { it.first }
        return (preferred + rest).map { it.second }
    }

    /** Saavn album search/detail object -> AlbumInfo card (key saavn_album_{id}). */
    fun saavnAlbum(j: JSONObject): AlbumInfo? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        return AlbumInfo(
            key = "saavn_album_$id",
            name = decodeHtml(j.optStr("name")).ifBlank { "Album" },
            artist = saavnArtists(j).ifBlank { "Unknown Artist" },
            artworkUri = saavnImage(j),
            trackCount = saavnSongCount(j),
            sourceType = SourceTypes.SAAVN,
            // v1.1.34: Movies timeline fields (year may be string or int).
            year = (j.optStr("year").toIntOrNull() ?: j.optInt("year", 0)).coerceAtLeast(0),
            language = j.optStr("language").trim()
                .replaceFirstChar { it.uppercase() },
        )
    }

    /** Saavn playlist object -> AlbumInfo card (key saavn_playlist_{id}). */
    fun saavnPlaylist(j: JSONObject): AlbumInfo? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        return AlbumInfo(
            key = "saavn_playlist_$id",
            name = decodeHtml(j.optStr("name")).ifBlank { "Playlist" },
            artist = "Online playlist",
            artworkUri = saavnImage(j),
            trackCount = saavnSongCount(j),
            sourceType = SourceTypes.SAAVN,
        )
    }

    /**
     * v1.1.35: real song count from any field the mirrors use.
     * Live-verified 24 Dec 2026: album SEARCH objects carry NO
     * count field at all (keys: artists/description/explicitContent/
     * id/image/language/name/playCount/type/url/year) — that is why
     * every Movies card showed "0 songs". Detail objects carry a
     * songs array. 0 = unknown, never displayed for Movies.
     */
    fun saavnSongCount(j: JSONObject): Int {
        j.optJSONArray("songs")?.let { if (it.length() > 0) return it.length() }
        j.optJSONArray("list")?.let { if (it.length() > 0) return it.length() }
        for (key in listOf("songCount", "song_count", "totalSongs", "total_songs", "count")) {
            val v = j.optInt(key, 0)
            if (v > 0) return v
            val s = j.optStr(key).toIntOrNull() ?: 0
            if (s > 0) return s
        }
        return 0
    }

    /**
     * v1.1.3 (item 9): song objects inside a Saavn album/playlist
     * DETAIL response, tolerant of every shape the mirrors actually
     * return: data.songs (sumit/vercel, live-verified 23 Nov 2026 on
     * playlist 1170578801 "Telugu 1990s"), data.list (the original
     * JioSaavn API names the playlist song array "list"; some mirror
     * builds pass it through), data as a bare array (songs-endpoint
     * style), or a top-level songs array. First non-empty wins.
     */
    fun saavnDetailSongs(root: JSONObject?): List<JSONObject> {
        if (root == null) return emptyList()
        val dataObj = root.optJSONObject("data")
        val candidates = listOfNotNull(
            dataObj?.optJSONArray("songs"),
            dataObj?.optJSONArray("list"),
            root.optJSONArray("data"),
            root.optJSONArray("songs"),
        )
        for (arr in candidates) {
            if (arr.length() == 0) continue
            val out = ArrayList<JSONObject>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out += it }
            if (out.isNotEmpty()) return out
        }
        return emptyList()
    }

    /** Saavn artist search object -> ArtistInfo (key saavn_artist_{id}). */
    fun saavnArtist(j: JSONObject): ArtistInfo? {
        val id = j.optStr("id").trim()
        if (id.isBlank()) return null
        return ArtistInfo(
            key = "saavn_artist_$id",
            name = decodeHtml(j.optStr("name")).ifBlank { "Artist" },
            artworkUri = saavnImage(j),
            trackCount = 0,
            sourceType = SourceTypes.SAAVN,
        )
    }
}
