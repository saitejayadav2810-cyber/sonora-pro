package com.sonora.audio.data

import androidx.compose.runtime.Immutable

object SourceTypes {
    const val LOCAL = "LOCAL"
    const val ARCHIVE = "ARCHIVE"
    const val JAMENDO = "JAMENDO"
    const val AUDIUS = "AUDIUS"
    const val SAAVN = "SAAVN"
}

/**
 * Unified domain track for every source (spec: @Immutable AudioTrack).
 * Remote tracks carry their stream URL in [mediaUri]; local tracks carry
 * a content:// URI. [artworkUri] is a content:// URI for local tracks and
 * an https:// URL for remote ones.
 */
@Immutable
data class AudioTrack(
    val id: String,
    val sourceType: String = SourceTypes.LOCAL,
    val title: String,
    val artist: String = "Unknown Artist",
    val album: String = "Unknown Album",
    val albumArtist: String = "",
    val durationMs: Long = 0L,
    val mediaUri: String,
    val artworkUri: String? = null,
    val mimeType: String? = null,
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val dateAddedSec: Long = 0L,
    val folderPath: String = "",
    val attribution: String? = null,
    val isCacheable: Boolean = false,
    val albumId: Long = 0L,
    /**
     * v1.1.3 (items 18/19): the AlbumInfo key of this track's album
     * ("saavn_album_...", "archive_album_...", "local_album_..."),
     * "" when the source provides no album identity. Drives the
     * Search context queue and the dedupe keep-better rule.
     */
    val albumKey: String = "",
    /** Absolute file path for local tracks ("" for remote). Used for .lrc lookup and tag reading. */
    val filePath: String = "",
    /**
     * v1.1.3: true only when the search layer proved this track is the
     * lossless (Archive FLAC) twin of a lossy duplicate in the same
     * result set. Set by [SonoraLogic.promoteHiResFlac] — never by a
     * mapper guessing from the codec alone.
     */
    val hiResFlac: Boolean = false,
    /** v1.1.33: release year when the source provides it (0 = unknown). Drives trending new-song bias. */
    val releaseYear: Int = 0,
) {
    /** Short codec label derived from mime type or file extension. */
    val codecLabel: String get() = SonoraLogic.codecLabel(mimeType, mediaUri)
}

@Immutable
data class AlbumInfo(
    val key: String,
    val name: String,
    val artist: String,
    val artworkUri: String? = null,
    val trackCount: Int = 0,
    val sourceType: String = SourceTypes.LOCAL,
    /** v1.1.34: release year when the source provides it (0 = unknown). Movies timeline. */
    val year: Int = 0,
    /** v1.1.34: display language when known ("" = unknown). */
    val language: String = "",
    /** v1.1.36: private/independent single, not a movie. */
    val isPrivate: Boolean = false,
    /** v1.1.36: real saavn_album_* key behind a grouped movie/private card. */
    val seedAlbumKey: String = "",
)

@Immutable
data class ArtistInfo(
    val key: String,
    val name: String,
    val artworkUri: String? = null,
    val trackCount: Int = 0,
    val sourceType: String = SourceTypes.LOCAL,
)

@Immutable
data class PlaylistInfo(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val createdAt: Long,
)

@Immutable
data class AudioFormatInfo(
    val codec: String,
    val mimeType: String?,
    val sampleRateHz: Int,
    val bitDepth: Int,
    val bitrateKbps: Int,
    val channels: Int,
    val durationMs: Long,
    val pathOrUrl: String,
    val attribution: String?,
    val replayGain: ReplayGainInfo? = null,
)

/** A 10-band EQ preset (Phase 6). Band gains in dB, −12..+12, ordered as [DspLogic.BAND_FREQS]. */
@Immutable
data class EqPreset(
    val id: Long = 0L,
    val name: String,
    val isBuiltIn: Boolean = false,
    val bandGainsDb: List<Float> = List(10) { 0f },
    val preampDb: Float = 0f,
    val bassBoost: Int = 0,      // 0..100 (%), mapped to 0..1000 strength for BassBoost
    val virtualizer: Int = 0,    // 0..100 (%)
)

/**
 * v1.1.18: the Adaptive Hearing profile + Tone dials as one stored
 * value, persisted per output route (see SettingsStore). Band gains
 * are the FINAL per-ear 10-band corrections (lifts interpolated to
 * the band centres, Clear/Soft tilt already applied), so the DSP
 * layer consumes them verbatim. [source] is one of the
 * DspLogic.HEARING_SOURCE_* values, or "" when no profile exists.
 */
@Immutable
data class HearingProfileState(
    val enabled: Boolean = false,
    val source: String = "",
    val leftBands: List<Float> = List(10) { 0f },
    val rightBands: List<Float> = List(10) { 0f },
    /** The ACTIVE profile's lifts at the 7 test frequencies (the bands derive from these + clearSoft). */
    val leftLifts: List<Float> = List(7) { 0f },
    val rightLifts: List<Float> = List(7) { 0f },
    val clearSoft: String = "none",
    /** The last TEST result, kept in its own slot so an age preset never erases it. */
    val testLeftLifts: List<Float> = List(7) { 0f },
    val testRightLifts: List<Float> = List(7) { 0f },
    val testTakenMs: Long = 0L,
    val toneBassTreble: Int = 0,       // −50..+50 (Bass −, Treble +)
    val toneInstrumentVocal: Int = 0,  // −50..+50 (Instrument −, Vocal +)
    val strengthPct: Int = 100,        // 25..100 (%) comfort scaling over hearing lifts
)

/** ReplayGain tags parsed from a local file (Phase 6). Null fields = tag absent. */
data class ReplayGainInfo(
    val trackGainDb: Double? = null,
    val albumGainDb: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
)

/** A downloaded offline track record (Phase 7). Status: DOWNLOADING / DONE / FAILED. */
@Immutable
data class CachedTrackInfo(
    val trackId: String,
    val localPath: String,
    val sizeBytes: Long = 0L,
    val format: String = "",
    val status: String = STATUS_DONE,
    val progress: Int = 0,       // 0..100 while DOWNLOADING
    val cachedAt: Long = 0L,
) {
    companion object {
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_DONE = "DONE"
        const val STATUS_FAILED = "FAILED"
    }
}

/** One timestamped lyrics line (Phase 7). */
data class LrcLine(val timeMs: Long, val text: String)

/** One file entry from an Internet Archive item's metadata (Phase 5). */
data class ArchiveFile(
    val name: String,
    val format: String,
    val sizeBytes: Long,
    /** Playback length in seconds from the metadata "length" field (0 if unknown). */
    val lengthSec: Double = 0.0,
    /** For derivative files, the name of the original file they were derived from. */
    val original: String = "",
    /** Per-file title tag from the metadata, if present. */
    val fileTitle: String = "",
    /** Sample rate / bit depth when the metadata entry states them (usually absent — 0 = unknown). */
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
)

/** A measured Audius discovery host (Phase 5 failover ordering). */
data class HostLatency(val host: String, val latencyMs: Long, val ok: Boolean)

/**
 * v1.1.16: a point-in-time copy of the two playback facts a
 * background reader needs — which track is current and where
 * its playhead is. Assembled ONLY on the MediaController's
 * thread (PlayerController polls it on its main-dispatcher
 * scope into a StateFlow) and consumed as pure data, so no
 * reader ever calls a MediaController method from a wrong
 * thread ("MediaController method is called from a wrong
 * thread"). KEPT in v1.1.17 after the karaoke removal: the
 * same poll discharges the tap-to-sound instrument and the
 * pending-row indicator. [trackId] null = nothing current /
 * not connected.
 */
data class PlaybackSnapshot(
    val trackId: String?,
    val positionMs: Long,
)
