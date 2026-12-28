package com.sonora.audio.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Android side of ReplayGain tag reading (Phase 6): reads the head of a
 * local file (up to 1 MB — Vorbis comments and ID3 tags live at the
 * start) and hands the bytes to the pure [TagParser]. Returns null for
 * remote tracks, unreadable files and files without ReplayGain tags.
 */
object TagReader {

    private const val MAX_HEAD_BYTES = 1_048_576

    fun readReplayGain(context: Context, track: AudioTrack): ReplayGainInfo? {
        if (track.sourceType != SourceTypes.LOCAL) return null
        return try {
            val bytes = readHead(context, track) ?: return null
            TagParser.parse(bytes)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * v1.1.3: FLAC STREAMINFO (true sample rate / bit depth / channels)
     * for a local FLAC track, parsed by the pure
     * [SonoraLogic.parseFlacStreamInfo]. Only the first KB is read —
     * STREAMINFO sits at the very start of the stream. Null when the
     * file is not FLAC or cannot be read.
     */
    fun readFlacInfo(context: Context, track: AudioTrack): SonoraLogic.FlacStreamInfo? {
        if (track.sourceType != SourceTypes.LOCAL) return null
        if (track.codecLabel != "FLAC") return null
        return try {
            val bytes = readBytes(context, track, 1024) ?: return null
            SonoraLogic.parseFlacStreamInfo(bytes)
        } catch (_: Throwable) {
            null
        }
    }

    private fun openTrackStream(context: Context, track: AudioTrack): InputStream? {
        if (track.filePath.isNotBlank()) {
            try {
                val f = File(track.filePath)
                if (f.canRead()) return FileInputStream(f)
            } catch (_: Throwable) {
                // Fall back to ContentResolver under Scoped Storage / races.
            }
        }
        if (track.mediaUri.isBlank()) return null
        return try {
            context.contentResolver.openInputStream(Uri.parse(track.mediaUri))
        } catch (_: Throwable) {
            null
        }
    }

    /** Reads up to [maxBytes] from the start of a local track's stream. */
    fun readBytes(context: Context, track: AudioTrack, maxBytes: Int): ByteArray? {
        if (maxBytes <= 0) return ByteArray(0)
        val stream = openTrackStream(context, track) ?: return null
        return stream.use { input ->
            val buffer = ByteArray(maxBytes)
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n <= 0) break
                total += n
            }
            buffer.copyOf(total)
        }
    }

    private fun readHead(context: Context, track: AudioTrack): ByteArray? {
        val stream = openTrackStream(context, track) ?: return null
        return stream.use { input ->
            val buffer = ByteArray(MAX_HEAD_BYTES)
            var total = 0
            var nextParseCheck = 65_536
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n <= 0) break
                total += n
                // FLAC/ID3/Ogg comment data sits well inside the first 64 KB;
                // stop early once we have a parseable header region.
                if (total >= nextParseCheck) {
                    if (TagParser.parse(buffer.copyOf(total)) != null) break
                    nextParseCheck = total + 131_072
                }
            }
            buffer.copyOf(total)
        }
    }

    /** Adjacent .lrc file for a local track (same folder, same base name). */
    fun localLrcFile(track: AudioTrack): File? {
        if (track.filePath.isBlank()) return null
        val base = track.filePath.substringBeforeLast('.', "")
        if (base.isBlank()) return null
        val f = File("$base.lrc")
        return if (f.canRead()) f else null
    }
}
