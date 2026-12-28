package com.sonora.audio.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * Local persistence on framework SQLite (manual-build deviation: Room's
 * KSP codegen cannot run in this pipeline — same approach as Kharcha
 * Book and ReportBuddy). Holds favorites, playlists, play history,
 * queue state and search history. Track rows themselves are rescanned
 * from MediaStore on every launch; remote tracks (Phase 5) are kept as
 * JSON payloads so favorites/playlists/queue survive restarts.
 */
class LocalStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "sonora.db", null, 4) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE favorites(track_id TEXT PRIMARY KEY, added_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE playlist_tracks(playlist_id INTEGER NOT NULL, track_id TEXT NOT NULL, position INTEGER NOT NULL," +
                " PRIMARY KEY(playlist_id, track_id))"
        )
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, track_id TEXT NOT NULL, played_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE queue_state(id INTEGER PRIMARY KEY CHECK(id=1), payload TEXT NOT NULL)")
        db.execSQL("CREATE TABLE search_history(query TEXT PRIMARY KEY, ts INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE track_payloads(track_id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
        createV2Tables(db)
        createV3Indexes(db)
        createV4Tables(db)
    }

    private fun createV2Tables(db: SQLiteDatabase) {
        // Phase 6: custom EQ presets. Phase 7: offline cache records.
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS eq_presets(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL," +
                " bands TEXT NOT NULL, preamp REAL NOT NULL, bass INTEGER NOT NULL, virt INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS cached_tracks(track_id TEXT PRIMARY KEY, local_path TEXT NOT NULL," +
                " size_bytes INTEGER NOT NULL, format TEXT NOT NULL, status TEXT NOT NULL," +
                " progress INTEGER NOT NULL, cached_at INTEGER NOT NULL)"
        )
    }

    private fun createV3Indexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_played_at ON history(played_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_tracks_pid ON playlist_tracks(playlist_id, position)")
    }

    private fun createV4Tables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS feed_cache(cache_key TEXT PRIMARY KEY, payload TEXT NOT NULL, updated_at INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) createV2Tables(db)
        if (old < 3) createV3Indexes(db)
        if (old < 4) createV4Tables(db)
    }

    // ---------- track payloads (remote tracks + safety net) ----------

    private fun trackPayloadValues(track: AudioTrack): ContentValues {
        val json = JSONObject().apply {
            put("id", track.id); put("sourceType", track.sourceType); put("title", track.title)
            put("artist", track.artist); put("album", track.album); put("albumArtist", track.albumArtist)
            put("durationMs", track.durationMs); put("mediaUri", track.mediaUri)
            put("artworkUri", track.artworkUri ?: JSONObject.NULL); put("mimeType", track.mimeType ?: JSONObject.NULL)
            put("bitrateKbps", track.bitrateKbps); put("sampleRateHz", track.sampleRateHz)
            put("bitDepth", track.bitDepth); put("dateAddedSec", track.dateAddedSec)
            put("folderPath", track.folderPath); put("attribution", track.attribution ?: JSONObject.NULL)
            put("isCacheable", track.isCacheable); put("albumId", track.albumId)
            put("albumKey", track.albumKey)
            put("hiResFlac", track.hiResFlac)
            put("releaseYear", track.releaseYear)
        }
        return ContentValues().apply {
            put("track_id", track.id); put("payload", json.toString())
        }
    }

    fun saveTrackPayload(track: AudioTrack) {
        if (track.sourceType == SourceTypes.LOCAL) return
        writableDatabase.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Batch-saves remote track payloads in a single transaction to avoid per-row fsync stalls. */
    fun saveTrackPayloads(tracks: List<AudioTrack>) {
        val remote = tracks.filter { it.sourceType != SourceTypes.LOCAL }
        if (remote.isEmpty()) return
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for (track in remote) {
                db.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun trackPayload(id: String): AudioTrack? {
        readableDatabase.query("track_payloads", arrayOf("payload"), "track_id=?", arrayOf(id), null, null, null)
            .use { c ->
                if (!c.moveToFirst()) return null
                return try {
                    val j = JSONObject(c.getString(0))
                    AudioTrack(
                        id = j.getString("id"), sourceType = j.optString("sourceType", SourceTypes.LOCAL),
                        title = j.optString("title"), artist = j.optString("artist"),
                        album = j.optString("album"), albumArtist = j.optString("albumArtist"),
                        durationMs = j.optLong("durationMs"), mediaUri = j.optString("mediaUri"),
                        artworkUri = if (j.isNull("artworkUri")) null else j.optString("artworkUri"),
                        mimeType = if (j.isNull("mimeType")) null else j.optString("mimeType"),
                        bitrateKbps = j.optInt("bitrateKbps"), sampleRateHz = j.optInt("sampleRateHz"),
                        bitDepth = j.optInt("bitDepth"), dateAddedSec = j.optLong("dateAddedSec"),
                        folderPath = j.optString("folderPath"),
                        attribution = if (j.isNull("attribution")) null else j.optString("attribution"),
                        isCacheable = j.optBoolean("isCacheable"), albumId = j.optLong("albumId"),
                        albumKey = j.optString("albumKey"),
                        hiResFlac = j.optBoolean("hiResFlac"),
                        releaseYear = j.optInt("releaseYear"),
                    )
                } catch (_: Throwable) { null }
            }
    }

    // ---------- favorites ----------

    fun favoriteIds(): Set<String> {
        // LinkedHashSet: preserves the query's added_at DESC order
        // (most-recently-liked first) for ordered consumers like the
        // Home "Liked Songs" rail — a plain HashSet silently lost it.
        val out = LinkedHashSet<String>()
        readableDatabase.query("favorites", arrayOf("track_id"), null, null, null, null, "added_at DESC")
            .use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    fun isFavorite(id: String): Boolean =
        readableDatabase.query("favorites", arrayOf("track_id"), "track_id=?", arrayOf(id), null, null, null)
            .use { it.moveToFirst() }

    fun setFavorite(track: AudioTrack, fav: Boolean) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            if (fav) {
                if (track.sourceType != SourceTypes.LOCAL) {
                    db.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
                }
                val cv = ContentValues().apply {
                    put("track_id", track.id); put("added_at", System.currentTimeMillis())
                }
                db.insertWithOnConflict("favorites", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            } else {
                db.delete("favorites", "track_id=?", arrayOf(track.id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---------- playlists ----------

    fun playlists(): List<PlaylistInfo> {
        val out = ArrayList<PlaylistInfo>()
        val sql = "SELECT p.id, p.name, p.created_at, (SELECT COUNT(*) FROM playlist_tracks t WHERE t.playlist_id=p.id)" +
            " FROM playlists p ORDER BY p.name COLLATE NOCASE ASC, p.id ASC"
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) out += PlaylistInfo(c.getLong(0), c.getString(1), c.getInt(3), c.getLong(2))
        }
        return out
    }

    /** v1.1.9: rename in place — the one record every listing reads. */
    fun renamePlaylist(id: Long, name: String) {
        val clean = name.trim().ifBlank { return }
        val cv = ContentValues().apply { put("name", clean) }
        writableDatabase.update("playlists", cv, "id=?", arrayOf(id.toString()))
    }

    fun createPlaylist(name: String): Long {
        val clean = name.trim().ifBlank { "Playlist" }
        val cv = ContentValues().apply {
            put("name", clean); put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("playlists", null, cv)
    }

    fun deletePlaylist(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("playlist_tracks", "playlist_id=?", arrayOf(id.toString()))
            db.delete("playlists", "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun createPlaylistWithTracks(name: String, tracks: List<AudioTrack>): Long {
        val clean = name.trim().ifBlank { "Playlist" }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("name", clean); put("created_at", System.currentTimeMillis())
            }
            val id = db.insert("playlists", null, cv)
            if (id < 0) return -1
            tracks.forEachIndexed { index, track ->
                if (track.sourceType != SourceTypes.LOCAL) {
                    db.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
                }
                val row = ContentValues().apply {
                    put("playlist_id", id); put("track_id", track.id); put("position", index)
                }
                db.insertWithOnConflict("playlist_tracks", null, row, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    fun playlistTrackIds(playlistId: Long): List<String> {
        val out = ArrayList<String>()
        readableDatabase.query(
            "playlist_tracks", arrayOf("track_id"), "playlist_id=?",
            arrayOf(playlistId.toString()), null, null, "position ASC",
        ).use { c -> while (c.moveToNext()) out += c.getString(0) }
        return out
    }

    fun addToPlaylist(playlistId: Long, track: AudioTrack) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            if (track.sourceType != SourceTypes.LOCAL) {
                db.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
            }
            val pos = db.query(
                "playlist_tracks", arrayOf("COALESCE(MAX(position),-1)"), "playlist_id=?",
                arrayOf(playlistId.toString()), null, null, null,
            ).use { c -> if (c.moveToFirst()) c.getInt(0) + 1 else 0 }
            val cv = ContentValues().apply {
                put("playlist_id", playlistId); put("track_id", track.id); put("position", pos)
            }
            db.insertWithOnConflict("playlist_tracks", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun removeFromPlaylist(playlistId: Long, trackId: String) {
        writableDatabase.delete(
            "playlist_tracks", "playlist_id=? AND track_id=?",
            arrayOf(playlistId.toString(), trackId),
        )
    }

    // ---------- history ----------

    fun recordPlay(track: AudioTrack) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            if (track.sourceType != SourceTypes.LOCAL) {
                db.insertWithOnConflict("track_payloads", null, trackPayloadValues(track), SQLiteDatabase.CONFLICT_REPLACE)
            }
            val cv = ContentValues().apply {
                put("track_id", track.id); put("played_at", System.currentTimeMillis())
            }
            db.insert("history", null, cv)
            db.execSQL(
                "DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY played_at DESC LIMIT 500)",
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Recently played track ids, most recent first, de-duplicated. */
    fun recentTrackIds(limit: Int = 30): List<String> {
        val out = ArrayList<String>()
        readableDatabase.query(
            "history", arrayOf("track_id"), null, null, null, null,
            "played_at DESC", (limit * 5).coerceAtLeast(50).toString(),
        ).use { c ->
            val seen = HashSet<String>()
            while (c.moveToNext() && out.size < limit) {
                val id = c.getString(0)
                if (seen.add(id)) out += id
            }
        }
        return out
    }

    /** Most played track ids with their play counts, highest first. */
    fun mostPlayed(limit: Int = 30): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        readableDatabase.rawQuery(
            "SELECT track_id, COUNT(*) AS n FROM history GROUP BY track_id ORDER BY n DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c -> while (c.moveToNext()) out += c.getString(0) to c.getInt(1) }
        return out
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    // ---------- queue ----------

    fun saveQueue(payload: String) {
        val cv = ContentValues().apply { put("id", 1); put("payload", payload) }
        writableDatabase.insertWithOnConflict("queue_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun queuePayload(): String? =
        readableDatabase.query("queue_state", arrayOf("payload"), "id=1", null, null, null, null)
            .use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun clearQueue() {
        writableDatabase.delete("queue_state", null, null)
    }

    // ---------- search history ----------

    fun recentSearches(limit: Int = 10): List<String> {
        val out = ArrayList<String>()
        readableDatabase.query("search_history", arrayOf("query"), null, null, null, null, "ts DESC")
            .use { c -> while (c.moveToNext() && out.size < limit) out += c.getString(0) }
        return out
    }

    fun recordSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val cv = ContentValues().apply {
            put("query", q); put("ts", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearSearchHistory() {
        writableDatabase.delete("search_history", null, null)
    }

    /** Favorite by bare id (backup import — the track object may not be loaded). */
    fun setFavoriteById(id: String, fav: Boolean) {
        if (fav) {
            val cv = ContentValues().apply {
                put("track_id", id); put("added_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("favorites", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            writableDatabase.delete("favorites", "track_id=?", arrayOf(id))
        }
    }

    // ---------- EQ presets (Phase 6, custom) ----------

    private fun safeEqFloat(v: Float, lo: Float = -12f, hi: Float = 12f): Float =
        if (v.isFinite()) v.coerceIn(lo, hi) else 0f

    fun customEqPresets(): List<EqPreset> {
        val out = ArrayList<EqPreset>()
        readableDatabase.query("eq_presets", null, null, null, null, null, "name ASC").use { c ->
            while (c.moveToNext()) {
                val bands = c.getString(2).split(",")
                    .mapNotNull { it.toFloatOrNull()?.takeIf { f -> f.isFinite() }?.coerceIn(-12f, 12f) }
                    .toMutableList()
                while (bands.size < 10) bands += 0f
                out += EqPreset(
                    id = c.getLong(0), name = c.getString(1), isBuiltIn = false,
                    bandGainsDb = bands.take(10),
                    preampDb = safeEqFloat(c.getDouble(3).toFloat()),
                    bassBoost = c.getInt(4).coerceIn(0, 1000),
                    virtualizer = c.getInt(5).coerceIn(0, 1000),
                )
            }
        }
        return out
    }

    fun saveCustomEqPreset(preset: EqPreset): Long {
        val safeBands = (0 until 10).map { idx ->
            safeEqFloat(preset.bandGainsDb.getOrElse(idx) { 0f })
        }
        val safePreamp = safeEqFloat(preset.preampDb)
        val cv = ContentValues().apply {
            put("name", preset.name.trim().ifBlank { "Custom" })
            put("bands", safeBands.joinToString(",") { it.toString() })
            put("preamp", safePreamp.toDouble())
            put("bass", preset.bassBoost.coerceIn(0, 1000))
            put("virt", preset.virtualizer.coerceIn(0, 1000))
        }
        val existing = customEqPresets().firstOrNull { it.name.equals(preset.name.trim(), ignoreCase = true) }
        return if (existing != null) {
            writableDatabase.update("eq_presets", cv, "id=?", arrayOf(existing.id.toString()))
            existing.id
        } else {
            writableDatabase.insert("eq_presets", null, cv)
        }
    }

    fun deleteCustomEqPreset(id: Long) {
        writableDatabase.delete("eq_presets", "id=?", arrayOf(id.toString()))
    }

    // ---------- offline cache records (Phase 7) ----------

    fun upsertCached(info: CachedTrackInfo) {
        val cv = ContentValues().apply {
            put("track_id", info.trackId); put("local_path", info.localPath)
            put("size_bytes", info.sizeBytes); put("format", info.format)
            put("status", info.status); put("progress", info.progress)
            put("cached_at", info.cachedAt)
        }
        writableDatabase.insertWithOnConflict("cached_tracks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun cachedTracks(): List<CachedTrackInfo> {
        val out = ArrayList<CachedTrackInfo>()
        readableDatabase.query("cached_tracks", null, null, null, null, null, "cached_at DESC").use { c ->
            while (c.moveToNext()) {
                out += CachedTrackInfo(
                    trackId = c.getString(0), localPath = c.getString(1), sizeBytes = c.getLong(2),
                    format = c.getString(3), status = c.getString(4), progress = c.getInt(5),
                    cachedAt = c.getLong(6),
                )
            }
        }
        return out
    }

    fun cachedTrack(trackId: String): CachedTrackInfo? {
        // v1.1.9 (AUDIT P1-8): targeted single-row query — this used
        // to materialise the WHOLE cached_tracks table (plus a file
        // check per row in callers) for every media item built.
        readableDatabase.query(
            "cached_tracks", null, "track_id=? LIMIT 1", arrayOf(trackId), null, null, null,
        ).use { c ->
            if (!c.moveToFirst()) return null
            return CachedTrackInfo(
                trackId = c.getString(0), localPath = c.getString(1), sizeBytes = c.getLong(2),
                format = c.getString(3), status = c.getString(4), progress = c.getInt(5),
                cachedAt = c.getLong(6),
            )
        }
    }

    fun deleteCached(trackId: String) {
        writableDatabase.delete("cached_tracks", "track_id=?", arrayOf(trackId))
    }

    fun clearCached() {
        writableDatabase.delete("cached_tracks", null, null)
    }

    // ---------- persistent home/movies feed cache ----------

    fun getFeedCache(key: String): Pair<String, Long>? {
        readableDatabase.query(
            "feed_cache", arrayOf("payload", "updated_at"), "cache_key=? LIMIT 1",
            arrayOf(key), null, null, null,
        ).use { c ->
            if (!c.moveToFirst()) return null
            return c.getString(0) to c.getLong(1)
        }
    }

    fun saveFeedCache(key: String, payload: String, updatedAt: Long = System.currentTimeMillis()) {
        val cv = ContentValues().apply {
            put("cache_key", key)
            put("payload", payload)
            put("updated_at", updatedAt)
        }
        writableDatabase.insertWithOnConflict("feed_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearFeedCache() {
        writableDatabase.delete("feed_cache", null, null)
    }

    fun encodeAlbums(list: List<AlbumInfo>): String {
        val arr = org.json.JSONArray()
        for (a in list) {
            arr.put(JSONObject().apply {
                put("key", a.key)
                put("name", a.name)
                put("artist", a.artist)
                put("artworkUri", a.artworkUri ?: JSONObject.NULL)
                put("trackCount", a.trackCount)
                put("sourceType", a.sourceType)
                put("year", a.year)
                put("language", a.language)
                put("isPrivate", a.isPrivate)
                put("seedAlbumKey", a.seedAlbumKey)
            })
        }
        return arr.toString()
    }

    fun decodeAlbums(json: String): List<AlbumInfo>? = try {
        val arr = org.json.JSONArray(json)
        val out = ArrayList<AlbumInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out += AlbumInfo(
                key = o.getString("key"),
                name = o.optString("name"),
                artist = o.optString("artist"),
                artworkUri = if (o.isNull("artworkUri")) null else o.optString("artworkUri"),
                trackCount = o.optInt("trackCount"),
                sourceType = o.optString("sourceType", SourceTypes.SAAVN),
                year = o.optInt("year"),
                language = o.optString("language"),
                isPrivate = o.optBoolean("isPrivate"),
                seedAlbumKey = o.optString("seedAlbumKey"),
            )
        }
        out
    } catch (_: Throwable) { null }

    fun encodeAlbumMap(map: Map<String, List<AlbumInfo>>): String {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, org.json.JSONArray(encodeAlbums(v)))
        return obj.toString()
    }

    fun decodeAlbumMap(json: String): Map<String, List<AlbumInfo>>? = try {
        val obj = JSONObject(json)
        val out = LinkedHashMap<String, List<AlbumInfo>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val list = decodeAlbums(obj.getJSONArray(k).toString()) ?: emptyList()
            out[k] = list
        }
        out
    } catch (_: Throwable) { null }

    fun encodeTracks(list: List<AudioTrack>): String {
        val arr = org.json.JSONArray()
        for (t in list) {
            arr.put(JSONObject().apply {
                put("id", t.id); put("sourceType", t.sourceType); put("title", t.title)
                put("artist", t.artist); put("album", t.album); put("albumArtist", t.albumArtist)
                put("durationMs", t.durationMs); put("mediaUri", t.mediaUri)
                put("artworkUri", t.artworkUri ?: JSONObject.NULL)
                put("mimeType", t.mimeType ?: JSONObject.NULL)
                put("bitrateKbps", t.bitrateKbps); put("sampleRateHz", t.sampleRateHz)
                put("bitDepth", t.bitDepth); put("dateAddedSec", t.dateAddedSec)
                put("folderPath", t.folderPath)
                put("attribution", t.attribution ?: JSONObject.NULL)
                put("isCacheable", t.isCacheable); put("albumId", t.albumId)
                put("albumKey", t.albumKey); put("hiResFlac", t.hiResFlac)
                put("releaseYear", t.releaseYear)
            })
        }
        return arr.toString()
    }

    fun decodeTracks(json: String): List<AudioTrack>? = try {
        val arr = org.json.JSONArray(json)
        val out = ArrayList<AudioTrack>(arr.length())
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            out += AudioTrack(
                id = j.getString("id"), sourceType = j.optString("sourceType", SourceTypes.SAAVN),
                title = j.optString("title"), artist = j.optString("artist"),
                album = j.optString("album"), albumArtist = j.optString("albumArtist"),
                durationMs = j.optLong("durationMs"), mediaUri = j.optString("mediaUri"),
                artworkUri = if (j.isNull("artworkUri")) null else j.optString("artworkUri"),
                mimeType = if (j.isNull("mimeType")) null else j.optString("mimeType"),
                bitrateKbps = j.optInt("bitrateKbps"), sampleRateHz = j.optInt("sampleRateHz"),
                bitDepth = j.optInt("bitDepth"), dateAddedSec = j.optLong("dateAddedSec"),
                folderPath = j.optString("folderPath"),
                attribution = if (j.isNull("attribution")) null else j.optString("attribution"),
                isCacheable = j.optBoolean("isCacheable", true),
                albumId = j.optLong("albumId"), albumKey = j.optString("albumKey"),
                hiResFlac = j.optBoolean("hiResFlac"), releaseYear = j.optInt("releaseYear"),
            )
        }
        out
    } catch (_: Throwable) { null }

    companion object {
        @Volatile private var instance: LocalStore? = null
        fun get(context: Context): LocalStore =
            instance ?: synchronized(this) { instance ?: LocalStore(context).also { instance = it } }
    }
}
