package com.sonora.audio.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * Scans MediaStore.Audio for supported local files (spec Phase 3).
 * Bitrate comes from MediaStore where the device exposes it; sample
 * rate / bit depth are read lazily per track with
 * MediaMetadataRetriever (see [audioInfo]) so a large library scan
 * stays fast.
 */
object MediaStoreScanner {

    private val ALBUM_ART_URI: Uri = Uri.parse("content://media/external/audio/albumart")

    fun scan(context: Context): List<AudioTrack> {
        val out = ArrayList<AudioTrack>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ARTIST,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.IS_MUSIC,
        )
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.IS_PENDING} == 0"
        } else {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        }
        try {
            context.contentResolver.query(uri, projection, selection, null, null)?.use { c ->
                val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumArtistI = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
                val albumIdI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val mimeI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val dataI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val addedI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                while (c.moveToNext()) {
                    val mime = c.getString(mimeI)
                    val path = c.getString(dataI) ?: ""
                    if (!SonoraLogic.isSupported(mime, path)) continue
                    val id = c.getLong(idI)
                    val albumId = c.getLong(albumIdI)
                    val folder = path.substringBeforeLast('/', "")
                    val trackUri = ContentUris.withAppendedId(uri, id).toString()
                    val trackTitle = c.getString(titleI)?.ifBlank {
                        path.substringAfterLast('/').substringBeforeLast('.')
                    } ?: path.substringAfterLast('/')
                    val trackArtist = c.getString(artistI)?.ifBlank { "Unknown Artist" } ?: "Unknown Artist"
                    val trackAlbum = c.getString(albumI)?.ifBlank { "Unknown Album" } ?: "Unknown Album"
                    // Pass trackUri so Android 11+ Scoped Storage can read FLAC STREAMINFO via ContentResolver.
                    val flacInfo = if (mime?.lowercase()?.contains("flac") == true ||
                        path.lowercase().endsWith(".flac")
                    ) {
                        try {
                            TagReader.readBytes(
                                context,
                                AudioTrack(
                                    id = "local_$id", title = "", mediaUri = trackUri,
                                    sourceType = SourceTypes.LOCAL, filePath = path,
                                    mimeType = mime,
                                ),
                                1024,
                            )?.let { SonoraLogic.parseFlacStreamInfo(it) }
                        } catch (_: Throwable) { null }
                    } else null
                    out += AudioTrack(
                        id = "local_$id",
                        sourceType = SourceTypes.LOCAL,
                        title = trackTitle,
                        artist = trackArtist,
                        album = trackAlbum,
                        albumArtist = if (albumArtistI >= 0) c.getString(albumArtistI) ?: "" else "",
                        durationMs = c.getLong(durI).coerceAtLeast(0L),
                        mediaUri = trackUri,
                        artworkUri = if (albumId > 0) ContentUris.withAppendedId(ALBUM_ART_URI, albumId).toString() else null,
                        mimeType = mime,
                        sampleRateHz = flacInfo?.sampleRateHz ?: 0,
                        bitDepth = flacInfo?.bitDepth ?: 0,
                        dateAddedSec = c.getLong(addedI).coerceAtLeast(0L),
                        folderPath = folder,
                        isCacheable = false,
                        albumId = albumId,
                        albumKey = "local_album_${trackAlbum.lowercase()}|${trackArtist.lowercase()}",
                        filePath = path,
                    )
                }
            }
        } catch (_: Throwable) {
            // A device with a broken media provider yields an empty
            // library + the empty state, never a crash.
        }
        return out
    }

    /**
     * Detailed format info for the Audio Info dialog: reads the file
     * with MediaMetadataRetriever (sample rate, bitrate). Bit depth
     * comes from the FLAC STREAMINFO parse (scan time, retried here);
     * for other codecs it stays 0 and the dialog omits the row rather
     * than guessing.
     */
    fun audioInfo(context: Context, track: AudioTrack): AudioFormatInfo {
        var sampleRate = track.sampleRateHz
        var bitDepth = track.bitDepth
        var bitrate = track.bitrateKbps
        var duration = track.durationMs
        if (track.sourceType == SourceTypes.LOCAL && track.codecLabel == "FLAC" &&
            (sampleRate <= 0 || bitDepth <= 0)
        ) {
            TagReader.readFlacInfo(context, track)?.let { flac ->
                if (sampleRate <= 0) sampleRate = flac.sampleRateHz
                if (bitDepth <= 0) bitDepth = flac.bitDepth
            }
        }
        if (track.sourceType == SourceTypes.LOCAL) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(track.mediaUri))
                sampleRate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull() ?: sampleRate
                val bps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull() ?: 0
                if (bps > 0) bitrate = bps / 1000
                val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                if (dur > 0) duration = dur
            } catch (_: Throwable) {
                // Keep the MediaStore values.
            } finally {
                try { retriever.release() } catch (_: Throwable) {}
            }
        }
        return AudioFormatInfo(
            codec = track.codecLabel,
            mimeType = track.mimeType,
            sampleRateHz = sampleRate,
            bitDepth = bitDepth,
            bitrateKbps = bitrate,
            channels = 0,
            durationMs = duration,
            pathOrUrl = if (track.sourceType == SourceTypes.LOCAL) track.folderPath else track.mediaUri,
            attribution = track.attribution,
            replayGain = TagReader.readReplayGain(context, track),
        )
    }
}
