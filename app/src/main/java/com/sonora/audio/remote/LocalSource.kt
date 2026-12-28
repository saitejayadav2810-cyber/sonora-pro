package com.sonora.audio.remote

import com.sonora.audio.data.AlbumInfo
import com.sonora.audio.data.ArtistInfo
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import java.util.concurrent.atomic.AtomicReference

/** The device library behind the common [MusicSource] interface. */
class LocalSource : MusicSource {
    override val sourceType: String = SourceTypes.LOCAL

    private val tracksRef = AtomicReference<List<AudioTrack>>(emptyList())

    fun updateTracks(tracks: List<AudioTrack>) {
        tracksRef.set(tracks.toList())
    }

    fun tracks(): List<AudioTrack> = tracksRef.get()

    override suspend fun search(query: String): List<AudioTrack> =
        SonoraLogic.searchLocal(query, tracksRef.get()).tracks

    override suspend fun getTrending(): List<AudioTrack> = emptyList()

    override suspend fun getTrack(id: String): AudioTrack? =
        tracksRef.get().firstOrNull { it.id == id }

    override fun getStreamUrl(track: AudioTrack): String = track.mediaUri

    override suspend fun getAlbums(query: String): List<AlbumInfo> =
        SonoraLogic.searchLocal(query, tracksRef.get()).albums

    override suspend fun getArtists(query: String): List<ArtistInfo> =
        SonoraLogic.searchLocal(query, tracksRef.get()).artists
}
