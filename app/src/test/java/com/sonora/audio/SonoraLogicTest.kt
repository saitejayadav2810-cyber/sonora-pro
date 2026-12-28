package com.sonora.audio

import com.sonora.audio.data.ArchiveFile
import com.sonora.audio.data.AudioTrack
import com.sonora.audio.data.BackupLogic
import com.sonora.audio.data.DspLogic
import com.sonora.audio.data.DtoMappers
import com.sonora.audio.data.EqPreset
import com.sonora.audio.data.HostLatency
import com.sonora.audio.data.ReplayGainInfo
import com.sonora.audio.data.SonoraLogic
import com.sonora.audio.data.SourceTypes
import com.sonora.audio.data.TagParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonoraLogicTest {

    private fun track(
        id: String = "local_1",
        title: String = "Song",
        artist: String = "Artist",
        album: String = "Album",
        durationMs: Long = 180_000,
        mime: String? = "audio/flac",
        uri: String = "content://media/external/audio/media/1",
        bitrate: Int = 0,
        sampleRate: Int = 0,
        bitDepth: Int = 0,
        dateAdded: Long = 0,
    ) = AudioTrack(
        id = id, title = title, artist = artist, album = album, durationMs = durationMs,
        mediaUri = uri, mimeType = mime, bitrateKbps = bitrate, sampleRateHz = sampleRate,
        bitDepth = bitDepth, dateAddedSec = dateAdded,
    )

    // ---- duration filter ----

    @Test fun durationFilter_default30s_dropsShortFiles() {
        assertFalse(SonoraLogic.passesDurationFilter(29_999, 30))
        assertTrue(SonoraLogic.passesDurationFilter(30_000, 30))
        assertTrue(SonoraLogic.passesDurationFilter(180_000, 30))
    }

    @Test fun durationFilter_zero_disablesFilter() {
        assertTrue(SonoraLogic.passesDurationFilter(500, 0))
    }

    @Test fun filterByDuration_appliesToList() {
        val tracks = listOf(track("a", durationMs = 5_000), track("b", durationMs = 90_000))
        val out = SonoraLogic.filterByDuration(tracks, 30)
        assertEquals(listOf("b"), out.map { it.id })
    }

    // ---- supported formats ----

    @Test fun supportedFormats_byMimeAndExtension() {
        assertTrue(SonoraLogic.isSupported("audio/flac", null))
        assertTrue(SonoraLogic.isSupported("audio/mpeg", null))
        assertTrue(SonoraLogic.isSupported(null, "/music/song.opus"))
        assertTrue(SonoraLogic.isSupported(null, "/music/song.m4a"))
        assertFalse(SonoraLogic.isSupported("video/mp4", "/music/clip.mp4"))
        assertFalse(SonoraLogic.isSupported("audio/aac-adts", "/music/voice.aac"))
    }

    // ---- formatting ----

    @Test fun formatDuration_minutesAndHours() {
        assertEquals("0:00", SonoraLogic.formatDuration(0))
        assertEquals("1:05", SonoraLogic.formatDuration(65_000))
        assertEquals("1:02:03", SonoraLogic.formatDuration(3_723_000))
    }

    @Test fun formatBadge_fullHiRes() {
        val t = track(sampleRate = 96_000, bitDepth = 24, bitrate = 921)
        assertEquals("FLAC • 96 kHz / 24-bit • 921 kbps", SonoraLogic.formatBadge(t))
    }

    @Test fun formatBadge_mp3BitrateOnly() {
        val t = track(mime = "audio/mpeg", bitrate = 320)
        assertEquals("MP3 • 320 kbps", SonoraLogic.formatBadge(t))
    }

    @Test fun formatBadge_unknownSampleRate_omitsRate() {
        val t = track(mime = "audio/ogg")
        assertEquals("OGG", SonoraLogic.formatBadge(t))
    }

    @Test fun codecLabel_fromExtensionWhenMimeMissing() {
        assertEquals("OPUS", SonoraLogic.codecLabel(null, "content://x/song.opus"))
        assertEquals("FLAC", SonoraLogic.codecLabel("audio/x-flac", "content://x"))
    }

    // ---- sorting ----

    @Test fun sort_byTitleAndDuration() {
        val a = track("a", title = "Beta", durationMs = 100)
        val b = track("b", title = "Alpha", durationMs = 300)
        assertEquals(listOf("b", "a"), SonoraLogic.sortTracks(listOf(a, b), SonoraLogic.SortMode.TITLE).map { it.id })
        assertEquals(listOf("b", "a"), SonoraLogic.sortTracks(listOf(a, b), SonoraLogic.SortMode.DURATION).map { it.id })
    }

    // ---- queue persistence ----

    @Test fun queue_serializeParse_roundTrip() {
        val payload = SonoraLogic.serializeQueue(listOf("local_1", "audius_X y", "archive_a,b"), 2, 45_000)
        val restored = SonoraLogic.parseQueue(payload)!!
        assertEquals(listOf("local_1", "audius_X y", "archive_a,b"), restored.trackIds)
        assertEquals(2, restored.currentIndex)
        assertEquals(45_000L, restored.positionMs)
    }

    @Test fun queue_parse_rejectsGarbage() {
        assertNull(SonoraLogic.parseQueue(null))
        assertNull(SonoraLogic.parseQueue(""))
        assertNull(SonoraLogic.parseQueue("v9|0|0|x"))
        assertNull(SonoraLogic.parseQueue("v1|x|y"))
    }

    @Test fun queue_parse_clampsIndex() {
        val restored = SonoraLogic.parseQueue(SonoraLogic.serializeQueue(listOf("a"), 9, 0))!!
        assertEquals(0, restored.currentIndex)
    }

    // ---- sleep timer ----

    @Test fun sleep_deadlineAndRemaining() {
        val now = 1_000_000L
        val deadline = SonoraLogic.sleepDeadline(now, 30)
        assertEquals(now + 30 * 60_000L, deadline)
        assertEquals(30 * 60_000L, SonoraLogic.sleepRemainingMs(deadline, now))
        assertEquals(0L, SonoraLogic.sleepRemainingMs(deadline, deadline + 5))
        assertEquals(0L, SonoraLogic.sleepDeadline(now, 0))
    }

    // ---- local search grouping ----

    @Test fun searchLocal_groupsAlbumsAndArtists() {
        val tracks = listOf(
            track("1", title = "One", artist = "Asha", album = "First"),
            track("2", title = "Two", artist = "Asha", album = "First"),
            track("3", title = "Three", artist = "Ravi", album = "Second"),
        )
        val groups = SonoraLogic.searchLocal("asha", tracks)
        assertEquals(2, groups.tracks.size)
        assertEquals(1, groups.albums.size)
        assertEquals(2, groups.albums.first().trackCount)
        assertEquals(1, groups.artists.size)
    }

    // ---- Phase 5: Archive file selection ----

    @Test fun archive_prefersFlacOverMp3OverOgg() {
        val files = listOf(
            ArchiveFile("song.mp3", "VBR MP3", 5_000_000),
            ArchiveFile("song.ogg", "Ogg Vorbis", 4_000_000),
            ArchiveFile("song.flac", "Flac", 20_000_000),
        )
        assertEquals("song.flac", SonoraLogic.selectBestArchiveFile(files)!!.name)
        val noFlac = files.filter { !it.name.endsWith(".flac") }
        assertEquals("song.mp3", SonoraLogic.selectBestArchiveFile(noFlac)!!.name)
    }

    @Test fun archive_sameFormat_picksLargest() {
        val files = listOf(
            ArchiveFile("a.mp3", "MP3", 1_000),
            ArchiveFile("b.mp3", "MP3", 9_000),
        )
        assertEquals("b.mp3", SonoraLogic.selectBestArchiveFile(files)!!.name)
    }

    @Test fun archive_noAudio_returnsNull() {
        val files = listOf(ArchiveFile("cover.jpg", "JPEG", 100), ArchiveFile("notes.txt", "Text", 10))
        assertNull(SonoraLogic.selectBestArchiveFile(files))
    }

    @Test fun archive_streamUrl_encodesSpaces() {
        assertEquals(
            "https://archive.org/download/item1/my%20song.flac",
            SonoraLogic.archiveStreamUrl("item1", "my song.flac"),
        )
    }

    // ---- Phase 5: Audius host ordering / failover ----

    @Test fun audius_orderHosts_fastestOkFirst_failedLast() {
        val candidates = listOf("h1", "h2", "h3", "h4")
        val measured = listOf(
            HostLatency("h1", 300, true),
            HostLatency("h2", 100, true),
            HostLatency("h3", 50, false),
        )
        assertEquals(listOf("h2", "h1", "h4", "h3"), SonoraLogic.orderHosts(candidates, measured))
    }

    @Test fun audius_failover_onlyOnTimeoutOr5xx() {
        assertTrue(SonoraLogic.isFailoverStatus(-1))
        assertTrue(SonoraLogic.isFailoverStatus(500))
        assertTrue(SonoraLogic.isFailoverStatus(503))
        assertFalse(SonoraLogic.isFailoverStatus(404))
        assertFalse(SonoraLogic.isFailoverStatus(200))
    }

    // ---- Phase 5: Jamendo key handling ----

    @Test fun jamendo_blankKey_disabled() {
        assertFalse(SonoraLogic.jamendoEnabled(""))
        assertFalse(SonoraLogic.jamendoEnabled("   "))
        assertTrue(SonoraLogic.jamendoEnabled("abc123"))
    }

    // ---- Phase 5: unified merge ----

    @Test fun merge_dedupesById_keepsOrder() {
        val a = track("x", title = "A")
        val b = track("y", title = "B")
        val aDup = track("x", title = "A duplicate")
        val merged = SonoraLogic.mergeTracks(listOf(a, b), listOf(aDup))
        assertEquals(listOf("x", "y"), merged.map { it.id })
        assertEquals("A", merged.first().title)
    }

    @Test fun merge_oneEmptySource_stillReturnsOthers() {
        val a = track("x")
        val merged = SonoraLogic.mergeTracks(emptyList(), listOf(a), emptyList())
        assertEquals(listOf("x"), merged.map { it.id })
    }

    // ---- Phase 6: biquad math ----

    @Test fun biquad_zeroGain_isIdentity() {
        val c = DspLogic.peakingCoeffs(1000, 0.0, DspLogic.BAND_Q, 44100)
        assertEquals(1.0, c.b0, 1e-12)
        assertEquals(0.0, c.b1, 1e-12)
        assertEquals(0.0, DspLogic.magnitudeDb(c, 1000.0, 44100), 1e-9)
    }

    @Test fun biquad_gainAtBandCentre_matchesRequestedDb() {
        val c = DspLogic.peakingCoeffs(1000, 6.0, DspLogic.BAND_Q, 44100)
        assertEquals(6.0, DspLogic.magnitudeDb(c, 1000.0, 44100), 0.35)
        val c2 = DspLogic.peakingCoeffs(1000, -8.0, DspLogic.BAND_Q, 44100)
        assertEquals(-8.0, DspLogic.magnitudeDb(c2, 1000.0, 44100), 0.35)
    }

    @Test fun biquad_farFromCentre_smallEffect() {
        val c = DspLogic.peakingCoeffs(1000, 6.0, DspLogic.BAND_Q, 44100)
        assertTrue(kotlin.math.abs(DspLogic.magnitudeDb(c, 60.0, 44100)) < 1.5)
    }

    @Test fun eqChain_unityGain_passesSamplesUnchanged() {
        val chain = DspLogic.EqChain()
        chain.configure(44100, FloatArray(10), 0.0)
        for (i in 0 until 500) {
            val x = 0.1 * kotlin.math.sin(2 * Math.PI * 440 * i / 44100.0)
            assertEquals(x, chain.process(x), 1e-9)
        }
    }

    @Test fun eqChain_boostRaisesLevel() {
        val chain = DspLogic.EqChain()
        val gains = FloatArray(10); gains[5] = 6f // 1 kHz band
        chain.configure(44100, gains, 0.0)
        var maxOut = 0.0
        for (i in 0 until 8000) {
            val x = 0.1 * kotlin.math.sin(2 * Math.PI * 1000 * i / 44100.0)
            val y = chain.process(x)
            if (i > 6000) maxOut = maxOf(maxOut, kotlin.math.abs(y))
        }
        // +6 dB at band centre ≈ ×1.41 in steady state (soft clip is identity at this level).
        assertTrue("expected boosted max > 0.13, was $maxOut", maxOut > 0.13)
    }

    @Test fun softClip_identityBelowThreshold_andSaturatesAbove() {
        assertEquals(0.5, DspLogic.softClip(0.5), 1e-12)
        assertEquals(-0.5, DspLogic.softClip(-0.5), 1e-12)
        val hot = DspLogic.softClip(4.0)
        assertTrue(hot > 0.9 && hot < 1.0)
        assertEquals(-hot, DspLogic.softClip(-4.0), 1e-12)
    }

    // ---- Phase 6: gain staging / ReplayGain ----

    @Test fun autoPreamp_matchesHighestBoost() {
        assertEquals(-6.0, DspLogic.autoPreampDb(floatArrayOf(0f, 6f, 3f, -2f)), 1e-9)
        assertEquals(0.0, DspLogic.autoPreampDb(floatArrayOf(-3f, -1f)), 1e-9)
        assertEquals(0.0, DspLogic.autoPreampDb(FloatArray(10)), 1e-9)
    }

    // ---- v1.1.30: Sound Tuner curve ----

    @Test fun tunerCurve_zeroIntensity_isFlat() {
        val bass = DspLogic.TUNER_PROFILES.first { it.first == "Bass" }.second
        val curve = DspLogic.tunerCurve(bass, 0f, 6f, 6f, 6f)
        assertTrue(curve.all { it == 0f })
    }

    @Test fun tunerCurve_bassControl_liftsLowBandsMost() {
        val curve = DspLogic.tunerCurve(FloatArray(10), 1f, 6f, 0f, 0f)
        assertEquals(6f, curve[0], 1e-6f)
        assertTrue(curve[0] > curve[3])
        assertEquals(0f, curve[9], 1e-6f)
    }

    @Test fun tunerCurve_clampsToBandRange() {
        val curve = DspLogic.tunerCurve(FloatArray(10) { 12f }, 1f, 6f, 6f, 6f)
        assertTrue(curve.all { it <= 12f })
    }

    @Test fun replayGain_trackMode_appliesTag() {
        val info = ReplayGainInfo(trackGainDb = -6.0, trackPeak = 0.5)
        assertEquals(0.5012, DspLogic.replayGainLinear("track", info, 0f), 0.01)
    }

    @Test fun replayGain_peakClamp_limitsBoost() {
        val info = ReplayGainInfo(trackGainDb = 6.0, trackPeak = 0.9)
        // +6 dB would be ×1.995; peak limit caps at 1/0.9 = 1.111.
        assertEquals(1.0 / 0.9, DspLogic.replayGainLinear("track", info, 0f), 0.001)
    }

    @Test fun replayGain_offOrMissingTag_isUnity() {
        val info = ReplayGainInfo(trackGainDb = -6.0, trackPeak = 0.5)
        assertEquals(1.0, DspLogic.replayGainLinear("off", info, 0f), 1e-12)
        assertEquals(1.0, DspLogic.replayGainLinear("track", null, 0f), 1e-12)
        assertEquals(1.0, DspLogic.replayGainLinear("track", ReplayGainInfo(), 0f), 1e-12)
    }

    @Test fun replayGain_albumFallsBackToTrack() {
        val info = ReplayGainInfo(trackGainDb = -3.0, albumGainDb = null, trackPeak = 0.4)
        assertEquals(0.7079, DspLogic.replayGainLinear("album", info, 0f), 0.01)
    }

    // ---- Phase 6: AutoEq parser ----

    @Test fun autoEq_parametricProfile_mapsToBands() {
        val text = """
            Preamp: -5.5 dB
            Filter 1: ON PK Fc 62 Hz Gain 2.0 dB Q 1.41
            Filter 2: ON PK Fc 1000 Hz Gain 3.0 dB Q 1.41
            Filter 3: ON LS Fc 100 Hz Gain 4.0 dB Q 0.70
            Filter 4: OFF PK Fc 4000 Hz Gain 9.0 dB Q 1.41
        """.trimIndent()
        val p = DspLogic.parseAutoEq(text)
        assertEquals(-5.5, p.preampDb, 1e-9)
        assertEquals(3, p.filtersParsed)
        assertEquals(4f, p.bandGainsDb[0], 0.001f)  // low shelf -> 31 Hz band
        assertEquals(2f, p.bandGainsDb[1], 0.001f)  // 62 Hz
        assertEquals(3f, p.bandGainsDb[5], 0.001f)  // 1 kHz
        assertEquals(0f, p.bandGainsDb[8], 0.001f)  // OFF filter ignored
    }

    @Test fun autoEq_graphicEqLine() {
        val p = DspLogic.parseAutoEq("GraphicEQ: 31 -1.5; 62 0.5; 16000 2.5")
        assertEquals(3, p.filtersParsed)
        assertEquals(-1.5f, p.bandGainsDb[0], 0.001f)
        assertEquals(0.5f, p.bandGainsDb[1], 0.001f)
        assertEquals(2.5f, p.bandGainsDb[9], 0.001f)
    }

    @Test fun autoEq_garbage_yieldsZeroProfile() {
        val p = DspLogic.parseAutoEq("not an eq file at all")
        assertEquals(0, p.filtersParsed)
        assertTrue(p.bandGainsDb.all { it == 0f })
    }

    // ---- Phase 7: LRC lyrics ----

    @Test fun lrc_parsesTimestampsAndSorts() {
        val text = """
            [ti:Some Song]
            [00:10.50]Second line
            [00:05.25]First line
            [00:20.00][00:30.00]Repeated line
            no timestamp here
        """.trimIndent()
        val lines = DspLogic.parseLrc(text)
        assertEquals(4, lines.size)
        assertEquals(5250L, lines[0].timeMs)
        assertEquals("First line", lines[0].text)
        assertEquals(10500L, lines[1].timeMs)
        assertEquals(20000L, lines[2].timeMs)
        assertEquals(30000L, lines[3].timeMs)
    }

    @Test fun lrc_indexAtPosition() {
        val lines = DspLogic.parseLrc("[00:05.00]A\n[00:10.00]B\n[00:20.00]C")
        assertEquals(-1, DspLogic.lrcIndexAt(lines, 4999))
        assertEquals(0, DspLogic.lrcIndexAt(lines, 5000))
        assertEquals(1, DspLogic.lrcIndexAt(lines, 15000))
        assertEquals(2, DspLogic.lrcIndexAt(lines, 999999))
    }

    // ---- Phase 6: ReplayGain tag parsers (synthetic fixtures) ----

    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun vorbisCommentBytes(entries: List<String>): ByteArray {
        var out = le32(0) // vendor length 0
        out += le32(entries.size)
        entries.forEach { e ->
            val b = e.toByteArray(Charsets.UTF_8)
            out += le32(b.size) + b
        }
        return out
    }

    @Test fun tagParser_flacVorbisComments() {
        val comment = vorbisCommentBytes(
            listOf("REPLAYGAIN_TRACK_GAIN=-7.50 dB", "REPLAYGAIN_TRACK_PEAK=0.980000", "TITLE=X"),
        )
        var bytes = "fLaC".toByteArray(Charsets.US_ASCII)
        bytes += byteArrayOf(
            (0x80 or 4).toByte(),
            ((comment.size shr 16) and 0xFF).toByte(),
            ((comment.size shr 8) and 0xFF).toByte(),
            (comment.size and 0xFF).toByte(),
        )
        bytes += comment
        val info = TagParser.parse(bytes)!!
        assertEquals(-7.5, info.trackGainDb!!, 1e-9)
        assertEquals(0.98, info.trackPeak!!, 1e-9)
    }

    @Test fun tagParser_id3Txxx() {
        val desc = "REPLAYGAIN_TRACK_GAIN".toByteArray(Charsets.UTF_8)
        val value = "-6.00 dB".toByteArray(Charsets.UTF_8)
        val payload = byteArrayOf(3) + desc + byteArrayOf(0) + value // encoding 3 = UTF-8
        var frame = "TXXX".toByteArray(Charsets.US_ASCII)
        frame += byteArrayOf(
            ((payload.size shr 24) and 0xFF).toByte(), ((payload.size shr 16) and 0xFF).toByte(),
            ((payload.size shr 8) and 0xFF).toByte(), (payload.size and 0xFF).toByte(),
        )
        frame += byteArrayOf(0, 0) // flags
        frame += payload
        var bytes = "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(3, 0, 0)
        // syncsafe tag size
        bytes += byteArrayOf(
            ((frame.size shr 21) and 0x7F).toByte(), ((frame.size shr 14) and 0x7F).toByte(),
            ((frame.size shr 7) and 0x7F).toByte(), (frame.size and 0x7F).toByte(),
        )
        bytes += frame
        val info = TagParser.parse(bytes)!!
        assertEquals(-6.0, info.trackGainDb!!, 1e-9)
    }

    @Test fun tagParser_oggVorbisComment() {
        val comment = vorbisCommentBytes(listOf("REPLAYGAIN_ALBUM_GAIN=-9.25 dB"))
        var bytes = "OggS".toByteArray(Charsets.US_ASCII) + ByteArray(40)
        bytes += byteArrayOf(0x03) + "vorbis".toByteArray(Charsets.US_ASCII) + comment
        val info = TagParser.parse(bytes)!!
        assertEquals(-9.25, info.albumGainDb!!, 1e-9)
    }

    @Test fun tagParser_unknownData_returnsNull() {
        assertNull(TagParser.parse(byteArrayOf(1, 2, 3, 4, 5)))
        assertNull(TagParser.parse("fLaC".toByteArray(Charsets.US_ASCII)))
    }

    // ---- Phase 7/8 helpers ----

    @Test fun shortContentFolder_detection() {
        assertTrue(DspLogic.isShortContentFolder("/storage/Music/Call Recordings"))
        assertTrue(DspLogic.isShortContentFolder("/storage/WhatsApp/Media/WhatsApp Audio"))
        assertFalse(DspLogic.isShortContentFolder("/storage/Music/FLAC Albums"))
        assertFalse(DspLogic.isShortContentFolder("/storage/Recordings Live Concerts"))
    }

    @Test fun cacheAllowed_onlyRemoteCacheable() {
        val local = track("l1")
        val remoteOk = track("a1").copy(sourceType = SourceTypes.AUDIUS, isCacheable = true)
        val remoteNo = track("a2").copy(sourceType = SourceTypes.AUDIUS, isCacheable = false)
        assertFalse(DspLogic.cacheAllowed(local))
        assertTrue(DspLogic.cacheAllowed(remoteOk))
        assertFalse(DspLogic.cacheAllowed(remoteNo))
    }

    @Test fun downloadFileName_sanitizesTitleAndKeepsExtension() {
        assertEquals(
            "Veera Veera Live.m4a",
            SonoraLogic.downloadFileName(
                "Veera/Veera: Live?", "https://cdn.example/song_320.m4a?x=1", "audio/mp4",
            ),
        )
        assertEquals(
            "Sonora song.flac",
            SonoraLogic.downloadFileName("   ", "https://cdn.example/stream", "audio/flac"),
        )
    }

    @Test fun downloadIconState_precedence() {
        assertEquals(
            SonoraLogic.DownloadIconState.DONE,
            SonoraLogic.downloadIconState(false, true, true, true, true),
        )
        assertEquals(
            SonoraLogic.DownloadIconState.DOWNLOADING,
            SonoraLogic.downloadIconState(false, true, false, true, true),
        )
        assertEquals(
            SonoraLogic.DownloadIconState.NOT_ALLOWED,
            SonoraLogic.downloadIconState(false, true, false, false, true),
        )
        assertEquals(
            SonoraLogic.DownloadIconState.HIDDEN,
            SonoraLogic.downloadIconState(false, false, false, false, true),
        )
        assertEquals(
            SonoraLogic.DownloadIconState.WAITING_WIFI,
            SonoraLogic.downloadIconState(true, true, false, false, true),
        )
        assertEquals(
            SonoraLogic.DownloadIconState.READY,
            SonoraLogic.downloadIconState(true, true, false, false, false),
        )
    }

    @Test fun downloadProgressFraction_clamps() {
        assertEquals(0f, SonoraLogic.downloadProgressFraction(null), 1e-6f)
        assertEquals(0.42f, SonoraLogic.downloadProgressFraction(42), 1e-6f)
        assertEquals(1f, SonoraLogic.downloadProgressFraction(140), 1e-6f)
    }

    @Test fun startupTabIndex_mapsKeysWithLibraryFallback() {
        assertEquals(SonoraLogic.TAB_HOME, SonoraLogic.startupTabIndex("home", true))
        assertEquals(SonoraLogic.TAB_SEARCH, SonoraLogic.startupTabIndex("search", true))
        assertEquals(SonoraLogic.TAB_LIBRARY, SonoraLogic.startupTabIndex("library", true))
        assertEquals(SonoraLogic.TAB_HOME, SonoraLogic.startupTabIndex("library", false))
        assertEquals(SonoraLogic.TAB_HOME, SonoraLogic.startupTabIndex("unknown", true))
    }

    @Test fun textScaleFor_mapsModes() {
        assertEquals(0.9f, SonoraLogic.textScaleFor("small"), 1e-6f)
        assertEquals(1.0f, SonoraLogic.textScaleFor("default"), 1e-6f)
        assertEquals(1.15f, SonoraLogic.textScaleFor("large"), 1e-6f)
        assertEquals(1.0f, SonoraLogic.textScaleFor("unknown"), 1e-6f)
    }

    @Test fun artworkCornerDp_mapsShapes() {
        assertEquals(8f, SonoraLogic.artworkCornerDp("rounded", 48f, 8f), 1e-6f)
        assertEquals(0f, SonoraLogic.artworkCornerDp("square", 48f, 8f), 1e-6f)
        assertEquals(24f, SonoraLogic.artworkCornerDp("circle", 48f, 8f), 1e-6f)
    }

    @Test fun gridColumnsFor_mapsModes() {
        assertEquals(2, SonoraLogic.gridColumnsFor("2"))
        assertEquals(3, SonoraLogic.gridColumnsFor("3"))
        assertEquals(2, SonoraLogic.gridColumnsFor("unknown"))
    }

    @Test fun libraryStartSection_mapsKeys() {
        assertEquals(0, SonoraLogic.libraryStartSection("songs"))
        assertEquals(1, SonoraLogic.libraryStartSection("offline"))
        assertEquals(0, SonoraLogic.libraryStartSection("unknown"))
    }

    @Test fun backup_roundTrip_restoresEverything() {
        val data = BackupLogic.BackupData(
            playlists = listOf(
                BackupLogic.BackupPlaylist("Road trip", listOf("local_1", "audius_x")),
                BackupLogic.BackupPlaylist("Empty", emptyList()),
            ),
            favoriteIds = listOf("local_9", "archive_abc"),
            eqPresets = listOf(
                EqPreset(0, "My EQ", false, listOf(1f, 2f, 3f, 0f, 0f, 0f, 0f, 0f, -1f, -2f), -3f, 25, 10),
            ),
            currentEq = EqPreset(0, "Current", false, List(10) { 0.5f }, -1f, 0, 0),
        )
        val parsed = BackupLogic.parseBackup(BackupLogic.buildBackup(data))!!
        assertEquals(2, parsed.playlists.size)
        assertEquals("Road trip", parsed.playlists[0].name)
        assertEquals(listOf("local_1", "audius_x"), parsed.playlists[0].trackIds)
        assertEquals(listOf("local_9", "archive_abc"), parsed.favoriteIds)
        assertEquals(1, parsed.eqPresets.size)
        assertEquals("My EQ", parsed.eqPresets[0].name)
        assertEquals(3f, parsed.eqPresets[0].bandGainsDb[2], 0.001f)
        assertEquals(25, parsed.eqPresets[0].bassBoost)
        assertEquals("Current", parsed.currentEq!!.name)
    }

    @Test fun backup_rejectsForeignOrGarbageJson() {
        assertNull(BackupLogic.parseBackup("{\"app\":\"other\",\"playlists\":[]}"))
        assertNull(BackupLogic.parseBackup("not json"))
        assertNull(BackupLogic.parseBackup(""))
    }

    @Test fun backup_tagsSonoraProAndImportsLegacySonoraAudio() {
        val encoded = BackupLogic.buildBackup(
            BackupLogic.BackupData(favoriteIds = listOf("local_1")),
        )
        assertTrue(org.json.JSONObject(encoded).getString("app") == "sonora-pro")
        val legacyJson = """{"app":"sonora-audio","playlists":[],"favorites":["local_42"],"eqPresets":[]}"""
        val parsed = BackupLogic.parseBackup(legacyJson)!!
        assertEquals(listOf("local_42"), parsed.favoriteIds)
    }

    // ---- Phase 5 DTO -> domain mapper tests (Extension A) ----

    @Test fun mapper_audius_fullFixture() {
        val j = org.json.JSONObject(
            """
            {"id":"abc123","title":"Blue Sky","duration":213,"genre":"Electronic",
             "is_downloadable":true,
             "user":{"name":"Sky Artist"},
             "artwork":{"480x480":"https://img/480.jpg","150x150":"https://img/150.jpg"}}
            """.trimIndent(),
        )
        val t = DtoMappers.audiusTrack(j, "https://host.example", "SonoraAudio")!!
        assertEquals("audius_abc123", t.id)
        assertEquals(SourceTypes.AUDIUS, t.sourceType)
        assertEquals("Blue Sky", t.title)
        assertEquals("Sky Artist", t.artist)
        assertEquals(213_000L, t.durationMs)
        assertEquals(
            "https://host.example/v1/tracks/abc123/stream?app_name=SonoraAudio",
            t.mediaUri,
        )
        assertEquals("https://img/480.jpg", t.artworkUri)
        assertTrue(t.isCacheable)
    }

    @Test fun mapper_audius_notDownloadable_notCacheable_andMissingIdNull() {
        val j = org.json.JSONObject("""{"id":"x1","title":"T","duration":10,"is_downloadable":false}""")
        assertFalse(DtoMappers.audiusTrack(j, "https://h", "App")!!.isCacheable)
        assertNull(DtoMappers.audiusTrack(org.json.JSONObject("""{"title":"no id"}"""), "https://h", "App"))
    }

    @Test fun mapper_jamendo_fieldsAndDownloadFlag() {
        val j = org.json.JSONObject(
            """
            {"id":"77","name":"Indie Song","artist_name":"The Band","album_name":"First",
             "duration":180,"audio":"https://cdn/track.mp3","image":"https://img/x.jpg",
             "audiodownload_allowed":true}
            """.trimIndent(),
        )
        val t = DtoMappers.jamendoTrack(j)!!
        assertEquals("jamendo_77", t.id)
        assertEquals(SourceTypes.JAMENDO, t.sourceType)
        assertEquals("Indie Song", t.title)
        assertEquals("The Band", t.artist)
        assertEquals(180_000L, t.durationMs)
        assertEquals("https://cdn/track.mp3", t.mediaUri)
        assertTrue(t.isCacheable)
        val blocked = org.json.JSONObject(
            """{"id":"78","name":"No DL","audio":"https://cdn/y.mp3","audiodownload_allowed":false}""",
        )
        assertFalse(DtoMappers.jamendoTrack(blocked)!!.isCacheable)
        assertNull(DtoMappers.jamendoTrack(org.json.JSONObject("""{"name":"no id"}""")))
    }

    @Test fun mapper_archive_picksFlac_encodesUrl_readsDuration() {
        val root = org.json.JSONObject(
            """
            {"metadata":{"title":"Symphony No.5","creator":"Orchestra"},
             "files":[
               {"name":"sym.mp3","format":"VBR MP3","size":"5000000","length":"300.0"},
               {"name":"sym part1.flac","format":"Flac","size":"40000000","length":"301.5"},
               {"name":"cover.jpg","format":"JPEG","size":"1000"}
             ]}
            """.trimIndent(),
        )
        val t = DtoMappers.archiveTrack(root, "sym5", "fallback", "fb")!!
        assertEquals("archive_sym5", t.id)
        assertEquals(SourceTypes.ARCHIVE, t.sourceType)
        assertEquals("Symphony No.5", t.title)
        assertEquals("Orchestra", t.artist)
        assertEquals("audio/flac", t.mimeType)
        assertEquals(301_500L, t.durationMs)
        assertEquals(
            "https://archive.org/download/sym5/sym%20part1.flac",
            t.mediaUri,
        )
        assertTrue(t.isCacheable)
    }

    @Test fun mapper_archive_noAudioFiles_returnsNull() {
        val root = org.json.JSONObject(
            """{"metadata":{"title":"x"},"files":[{"name":"a.txt","format":"Text","size":"10"}]}""",
        )
        assertNull(DtoMappers.archiveTrack(root, "id1", "t", "c"))
    }

    // ---------- v1.1.1: Archive query builder + fallback ----------

    @Test fun queryWords_stripsLuceneOperators() {
        assertEquals(listOf("telugu", "songs"), SonoraLogic.queryWords("  telugu   songs "))
        assertEquals(listOf("Baahubali", "2"), SonoraLogic.queryWords("Baahubali: (2)"))
    }

    @Test fun archiveQueries_shapes() {
        assertEquals("mediatype:audio AND title:(telugu songs)", SonoraLogic.archiveTitleQuery("telugu songs"))
        assertEquals("mediatype:audio AND (telugu songs)", SonoraLogic.archiveFullTextQuery("telugu songs"))
        assertEquals("mediatype:audio AND (telugu OR songs)", SonoraLogic.archiveFallbackQuery("telugu songs"))
        assertEquals("mediatype:audio AND title:(Baahubali)", SonoraLogic.archiveTitleQuery("Baahubali"))
    }

    @Test fun archiveFallback_onlyWhenStrictEmpty() {
        assertTrue(SonoraLogic.archiveShouldFallback(0))
        assertTrue(!SonoraLogic.archiveShouldFallback(1))
        assertTrue(!SonoraLogic.archiveShouldFallback(20))
    }

    // ---------- v1.1.1: multi-file item -> album mapping ----------

    private fun albumFixture(): org.json.JSONObject {
        val files = org.json.JSONArray()
        fun f(name: String, format: String, size: Long, length: String, original: String = "", title: String = "") {
            val o = org.json.JSONObject()
            o.put("name", name); o.put("format", format); o.put("size", size.toString())
            o.put("length", length)
            if (original.isNotEmpty()) o.put("original", original)
            if (title.isNotEmpty()) o.put("title", title)
            files.put(o)
        }
        f("01 First Song.mp3", "VBR MP3", 5_000_000, "200.5", title = "First Song")
        f("01 First Song.ogg", "Ogg Vorbis", 4_000_000, "200.4", original = "01 First Song.mp3")
        f("02 Second Song.flac", "Flac", 20_000_000, "180.0", title = "Second Song")
        f("03 Third Song.mp3", "VBR MP3", 6_000_000, "210.0", title = "Third Song")
        f("cover.jpg", "JPEG", 100_000, "0")
        val root = org.json.JSONObject()
        root.put("files", files)
        val meta = org.json.JSONObject(); meta.put("title", "Test Movie OST"); meta.put("creator", "Test Composer")
        root.put("metadata", meta)
        return root
    }

    @Test fun uniqueArchiveSongs_collapsesDerivatives() {
        val files = DtoMappers.archiveFiles(albumFixture())
        val songs = SonoraLogic.uniqueArchiveSongs(files)
        assertEquals(3, songs.size)
        // MP3 (rank 1) beats OGG (rank 2) for the first song.
        assertEquals("01 First Song.mp3", songs[0].name)
        assertEquals("02 Second Song.flac", songs[1].name)
    }

    @Test fun archiveAlbumTracks_oneTrackPerSong() {
        val tracks = DtoMappers.archiveAlbumTracks(albumFixture(), "testmovie", "Fallback", "Fallback Artist")
        assertEquals(3, tracks.size)
        assertEquals("First Song", tracks[0].title)
        assertEquals("Test Movie OST", tracks[0].album)
        assertEquals("Test Composer", tracks[0].artist)
        assertEquals(200_500L, tracks[0].durationMs)
        assertTrue(tracks[0].mediaUri.startsWith("https://archive.org/download/testmovie/"))
        assertTrue(tracks[1].mediaUri.endsWith("02%20Second%20Song.flac"))
        assertEquals(3, tracks.map { it.id }.distinct().size)
    }

    @Test fun archiveSongCount_andPlaylistThreshold() {
        assertEquals(3, DtoMappers.archiveSongCount(albumFixture()))
        assertTrue(SonoraLogic.isPlaylistSongCount(3))
        assertTrue(!SonoraLogic.isPlaylistSongCount(2))
        assertTrue(!SonoraLogic.isPlaylistSongCount(0))
    }

    @Test fun archiveDropReason_explainsEmptyItems() {
        val empty = org.json.JSONObject(); empty.put("files", org.json.JSONArray())
        assertEquals("metadata files array is empty", DtoMappers.archiveDropReason(empty))
        assertNull(DtoMappers.archiveDropReason(albumFixture()))
    }

    // ---------- v1.1.2: JioSaavn mappers (real live fixtures) ----------

    private fun fixture(name: String): org.json.JSONObject =
        org.json.JSONObject(java.io.File("src/test/resources/$name").readText())

    @Test fun mapper_saavnSong_fieldsArtworkAndStream() {
        // Real capture: "Singari (From "Dude (Telugu)")" via /api/search/songs.
        val t = DtoMappers.saavnTrack(fixture("saavn_song.json"))!!
        assertEquals("saavn_YRuU_7tl", t.id)
        assertEquals(SourceTypes.SAAVN, t.sourceType)
        assertEquals("Singari (From \"Dude (Telugu)\")", t.title) // &quot; decoded
        assertEquals("Sai Abhyankkar", t.artist)
        assertEquals("Singari (From \"Dude (Telugu)\")", t.album)
        assertEquals(208_000L, t.durationMs)
        assertEquals(320, t.bitrateKbps)
        assertEquals("audio/mp4", t.mimeType)
        assertTrue(t.mediaUri.endsWith("_320.mp4"))
        assertTrue(t.artworkUri!!.contains("500x500"))
        assertFalse(t.isCacheable)
    }

    @Test fun mapper_saavnSong_picksHighestDownloadQuality() {
        val j = fixture("saavn_song.json")
        assertEquals(320, DtoMappers.saavnBitrateKbps(j))
        assertTrue(DtoMappers.saavnStreamUrl(j)!!.endsWith("_320.mp4"))
        // Remove the 320 entry -> falls back to 160.
        val arr = j.getJSONArray("downloadUrl")
        val trimmed = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("quality") != "320kbps") trimmed.put(o)
        }
        j.put("downloadUrl", trimmed)
        assertEquals(160, DtoMappers.saavnBitrateKbps(j))
        assertTrue(DtoMappers.saavnStreamUrl(j)!!.endsWith("_160.mp4"))
        // No downloadUrl at all -> unmappable.
        j.remove("downloadUrl")
        assertNull(DtoMappers.saavnTrack(j))
    }

    @Test fun mapper_saavnAlbumAndPlaylist() {
        val a = DtoMappers.saavnAlbum(fixture("saavn_album.json"))!!
        assertEquals("saavn_album_1689471", a.key)
        assertEquals("Govinda Namalu", a.name)
        assertEquals(SourceTypes.SAAVN, a.sourceType)
        assertTrue(a.artworkUri!!.contains("500x500"))
        val p = DtoMappers.saavnPlaylist(fixture("saavn_playlist.json"))!!
        assertEquals("saavn_playlist_1170578801", p.key)
        assertEquals("Telugu 1990s", p.name)
        assertEquals(100, p.trackCount)
        assertEquals(SourceTypes.SAAVN, p.sourceType)
    }

    @Test fun saavnTracks_teluguFirstPartition() {
        fun song(id: String, lang: String) = org.json.JSONObject(
            """{"id":"$id","name":"S$id","language":"$lang","duration":100,""" +
                """"downloadUrl":[{"quality":"320kbps","url":"https://aac.saavncdn.com/x_$id.mp4"}]}""",
        )
        val items = listOf(song("h1", "hindi"), song("t1", "telugu"), song("h2", "hindi"), song("t2", "telugu"))
        val partitioned = DtoMappers.saavnTracks(items, preferTelugu = true)
        assertEquals(
            listOf("saavn_t1", "saavn_t2", "saavn_h1", "saavn_h2"),
            partitioned.map { it.id },
        )
        // Nothing dropped, and without the preference the API order stands.
        assertEquals(4, partitioned.size)
        assertEquals(
            listOf("saavn_h1", "saavn_t1", "saavn_h2", "saavn_t2"),
            DtoMappers.saavnTracks(items, preferTelugu = false).map { it.id },
        )
    }

    @Test fun saavnMirrorOrdering_lastWorkingFirst() {
        val mirrors = listOf("https://saavn.sumit.co", "https://saavn.dev")
        assertEquals(mirrors, SonoraLogic.orderMirrors(mirrors, null))
        assertEquals(mirrors, SonoraLogic.orderMirrors(mirrors, "https://unknown.example"))
        assertEquals(
            listOf("https://saavn.dev", "https://saavn.sumit.co"),
            SonoraLogic.orderMirrors(mirrors, "https://saavn.dev"),
        )
        // Usability gate: 2xx + success:true only.
        assertTrue(SonoraLogic.saavnResponseUsable(200, """{"success":true,"data":{}}"""))
        assertFalse(SonoraLogic.saavnResponseUsable(200, """{"success":false}"""))
        assertFalse(SonoraLogic.saavnResponseUsable(200, ""))
        assertFalse(SonoraLogic.saavnResponseUsable(200, null))
        assertFalse(SonoraLogic.saavnResponseUsable(503, """{"success":true}"""))
    }

    // ---- v1.1.3: FLAC STREAMINFO parser ----

    /** Builds a minimal FLAC head: magic + block header + 34-byte STREAMINFO. */
    private fun flacHead(sampleRate: Int, channelsMinus1: Int, bpsMinus1: Int): ByteArray {
        val si = ByteArray(34)
        // bytes 10..17 pack: sampleRate(20) | channels-1(3) | bps-1(5) | totalSamples(36)
        val packed = (sampleRate.toLong() shl 44) or
            (channelsMinus1.toLong() shl 41) or
            (bpsMinus1.toLong() shl 36)
        for (i in 0 until 8) {
            si[10 + i] = (packed shr (56 - 8 * i)).toByte()
        }
        return byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()) +
            byteArrayOf(0x80.toByte(), 0, 0, 34) + si
    }

    @Test fun flacStreamInfo_parsesHiResHeader() {
        val info = SonoraLogic.parseFlacStreamInfo(flacHead(96000, 1, 23))
        assertEquals(96000, info?.sampleRateHz)
        assertEquals(24, info?.bitDepth)
        assertEquals(2, info?.channels)
    }

    @Test fun flacStreamInfo_cdQuality() {
        val info = SonoraLogic.parseFlacStreamInfo(flacHead(44100, 1, 15))
        assertEquals(44100, info?.sampleRateHz)
        assertEquals(16, info?.bitDepth)
    }

    @Test fun flacStreamInfo_unspecifiedBitDepth_staysUnknown() {
        // bps field 0 = "unspecified" in the FLAC spec — must stay 0, never invented.
        val info = SonoraLogic.parseFlacStreamInfo(flacHead(48000, 1, 0))
        assertEquals(48000, info?.sampleRateHz)
        assertEquals(0, info?.bitDepth)
    }

    @Test fun flacStreamInfo_rejectsNonFlacAndTruncated() {
        assertNull(SonoraLogic.parseFlacStreamInfo(ByteArray(64) { 0 }))
        assertNull(SonoraLogic.parseFlacStreamInfo(flacHead(96000, 1, 23).copyOf(20)))
        assertNull(SonoraLogic.parseFlacStreamInfo(ByteArray(0)))
    }

    @Test fun flacStreamInfo_toleratesId3Prefix() {
        val id3 = ByteArray(10) { 0x49 } // "III..." junk standing in for an ID3v2 header
        val info = SonoraLogic.parseFlacStreamInfo(id3 + flacHead(192000, 1, 23))
        assertEquals(192000, info?.sampleRateHz)
        assertEquals(24, info?.bitDepth)
    }

    // ---- v1.1.3: search category split ----

    @Test fun splitAlbumsPlaylists_byKeyPrefix() {
        fun card(key: String) = com.sonora.audio.data.AlbumInfo(key = key, name = key, artist = "A")
        val cards = listOf(
            card("saavn_album_1"), card("saavn_playlist_2"), card("archive_album_archive_x"),
            card("archive_playlist_y"), card("audius_playlist_z"), card("local_album_song|artist"),
            card("audius_album_legacy"), card("jamendo_album_j"),
        )
        val (albums, playlists) = SonoraLogic.splitAlbumsPlaylists(cards)
        assertEquals(
            listOf("saavn_playlist_2", "archive_playlist_y", "audius_playlist_z"),
            playlists.map { it.key },
        )
        assertEquals(
            listOf("saavn_album_1", "archive_album_archive_x", "local_album_song|artist", "audius_album_legacy", "jamendo_album_j"),
            albums.map { it.key },
        )
    }

    // ---- v1.1.3: queue reorder math ----

    @Test fun reorderIndex_currentFollowsMovedItem() {
        assertEquals(4, SonoraLogic.reorderIndexAfterMove(currentIndex = 2, from = 2, to = 4))
        assertEquals(0, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 3, to = 0))
    }

    @Test fun reorderIndex_shiftsWhenItemCrossesCurrent() {
        // Item moved from before current to at/after current: current shifts down one.
        assertEquals(2, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 1, to = 3))
        assertEquals(2, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 0, to = 5))
        // Item moved from after current to at/before current: current shifts up one.
        assertEquals(4, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 5, to = 3))
        assertEquals(2, SonoraLogic.reorderIndexAfterMove(currentIndex = 1, from = 4, to = 0))
        // Moves that never cross current leave it alone.
        assertEquals(3, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 0, to = 1))
        assertEquals(3, SonoraLogic.reorderIndexAfterMove(currentIndex = 3, from = 4, to = 5))
    }

    @Test fun dragTargetIndex_roundsAndClamps() {
        // 100px rows: +260px ≈ +3 rows (rounds), -50px = no full row.
        assertEquals(5, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = 260f, itemHeightPx = 100, size = 10))
        assertEquals(2, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = -50f, itemHeightPx = 100, size = 10))
        assertEquals(1, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = -140f, itemHeightPx = 100, size = 10))
        // Clamped at both ends; unknown height = no move.
        assertEquals(9, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = 5000f, itemHeightPx = 100, size = 10))
        assertEquals(0, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = -5000f, itemHeightPx = 100, size = 10))
        assertEquals(2, SonoraLogic.dragTargetIndex(startIndex = 2, dragDyPx = 300f, itemHeightPx = 0, size = 10))
    }

    @Test fun queueItemKey_distinguishesDuplicateTracks() {
        val first = remoteTrack("same_id", SourceTypes.SAAVN, "Song", "Artist", "audio/mp4")
        val second = remoteTrack("same_id", SourceTypes.SAAVN, "Song", "Artist", "audio/mp4")
        val other = remoteTrack("other_id", SourceTypes.SAAVN, "Other", "Artist", "audio/mp4")
        val queue = listOf(first, other, second)
        assertEquals("same_id#1", SonoraLogic.queueItemKey(queue, 0))
        assertEquals("other_id#1", SonoraLogic.queueItemKey(queue, 1))
        assertEquals("same_id#2", SonoraLogic.queueItemKey(queue, 2))
        assertEquals("queue_missing_9", SonoraLogic.queueItemKey(queue, 9))
    }

    // ---- v1.1.3: Hi-Res FLAC promotion ----

    private fun remoteTrack(id: String, source: String, title: String, artist: String, mime: String?) =
        AudioTrack(
            id = id, sourceType = source, title = title, artist = artist,
            mediaUri = "https://example.com/$id", mimeType = mime,
        )

    @Test fun promoteHiResFlac_marksFlacTwinAndMovesItAboveLossy() {
        val saavn = remoteTrack("saavn_1", SourceTypes.SAAVN, "Singari", "Anirudh", "audio/mp4")
        val flac = remoteTrack("archive_1", SourceTypes.ARCHIVE, "Singari", "Anirudh", "audio/flac")
        val other = remoteTrack("saavn_2", SourceTypes.SAAVN, "Other Song", "Someone", "audio/mp4")
        val out = SonoraLogic.promoteHiResFlac(listOf(saavn, other, flac))
        assertEquals(listOf("archive_1", "saavn_1", "saavn_2"), out.map { it.id })
        assertTrue(out.first { it.id == "archive_1" }.hiResFlac)
        assertFalse(out.first { it.id == "saavn_1" }.hiResFlac)
    }

    @Test fun promoteHiResFlac_loneFlacStaysUnmarked() {
        val flac = remoteTrack("archive_1", SourceTypes.ARCHIVE, "Solo", "Artist", "audio/flac")
        val out = SonoraLogic.promoteHiResFlac(listOf(flac))
        assertFalse(out[0].hiResFlac)
        assertEquals(listOf("archive_1"), out.map { it.id })
    }

    @Test fun promoteHiResFlac_matchIgnoresCaseAndPunctuation() {
        val lossy = remoteTrack("audius_1", SourceTypes.AUDIUS, "My Song!", "The Band", "audio/mpeg")
        val flac = remoteTrack("archive_9", SourceTypes.ARCHIVE, "my song", "the band", "audio/flac")
        val out = SonoraLogic.promoteHiResFlac(listOf(lossy, flac))
        assertTrue(out.first { it.id == "archive_9" }.hiResFlac)
        assertEquals("archive_9", out[0].id)
    }

    // ---- v1.1.3: quality badge honesty + short URL ----

    @Test fun formatBadge_missingFields_omitsThem() {
        // Only a codec is known: badge is the codec alone — no invented rate/depth/bitrate.
        assertEquals("MP3", SonoraLogic.formatBadge(track(mime = "audio/mpeg")))
        // Rate without depth: rate shows, depth does not appear.
        assertEquals("FLAC • 96 kHz", SonoraLogic.formatBadge(track(sampleRate = 96000)))
        // Depth without rate: depth alone after the codec.
        assertEquals("FLAC • 24-bit", SonoraLogic.formatBadge(track(bitDepth = 24)))
    }

    // ---- v1.1.3 item 9: Saavn detail shapes (real captured fixture) ----

    /**
     * Trimmed from the LIVE response of
     * GET saavn.sumit.co/api/playlists?id=1170578801&limit=100
     * ("Telugu 1990s", captured 23 Nov 2026): success/data.songs shape,
     * first song verbatim (ids, names, CDN urls), second song reduced.
     */
    private val saavnPlaylistFixture = """
        {"success":true,"data":{"id":"1170578801","name":"Telugu 1990s","songCount":50,
        "type":"playlist","language":"",
        "songs":[
          {"id":"dbu-2WCC","name":"Ee Manase Se Se","duration":265,"language":"telugu","type":"song",
           "album":{"id":"12345678","name":"Tholiprema","url":"https://www.jiosaavn.com/album/tholiprema/"},
           "artists":{"primary":[{"id":"741999","name":"S.P. Balasubrahmanyam","role":"primary_artists","type":"artist","image":[],"url":""}]},
           "image":[{"quality":"500x500","url":"https://c.saavncdn.com/252/Tholiprema-Telugu-2014-500x500.jpg"}],
           "downloadUrl":[
             {"quality":"12kbps","url":"https://aac.saavncdn.com/252/c086f0cf5ab8996412d8d60f52bd059b_12.mp4"},
             {"quality":"320kbps","url":"https://aac.saavncdn.com/252/c086f0cf5ab8996412d8d60f52bd059b_320.mp4"}]},
          {"id":"xYz12345","name":"Second Song","duration":240,"language":"telugu","type":"song",
           "album":{"id":"87654321","name":"Other Album","url":""},
           "artists":{"primary":[{"id":"42","name":"Chitra","role":"primary_artists","type":"artist","image":[],"url":""}]},
           "image":[],
           "downloadUrl":[{"quality":"320kbps","url":"https://aac.saavncdn.com/999/abcdef_320.mp4"}]}
        ]}}
    """.trimIndent()

    @Test fun saavnDetailSongs_dataSongsShape_realFixture() {
        val songs = DtoMappers.saavnDetailSongs(org.json.JSONObject(saavnPlaylistFixture))
        assertEquals(2, songs.size)
        assertEquals("Ee Manase Se Se", songs[0].optString("name"))
        // And the full mapping path yields playable tracks at 320 kbps.
        val tracks = DtoMappers.saavnTracks(songs, preferTelugu = false)
        assertEquals(2, tracks.size)
        assertEquals("Ee Manase Se Se", tracks[0].title)
        assertTrue(tracks[0].mediaUri.endsWith("_320.mp4"))
        assertEquals(320, tracks[0].bitrateKbps)
    }

    @Test fun saavnDetailSongs_dataListShape() {
        // The original JioSaavn API names the playlist song array "list".
        val root = org.json.JSONObject(
            """{"success":true,"data":{"id":"1","list":[{"id":"a","name":"One"},{"id":"b","name":"Two"}]}}""",
        )
        val songs = DtoMappers.saavnDetailSongs(root)
        assertEquals(listOf("One", "Two"), songs.map { it.optString("name") })
    }

    @Test fun saavnDetailSongs_bareArrayShape() {
        val root = org.json.JSONObject(
            """{"success":true,"data":[{"id":"a","name":"One"}]}""",
        )
        assertEquals(1, DtoMappers.saavnDetailSongs(root).size)
    }

    @Test fun saavnDetailSongs_emptyAndGarbage() {
        assertTrue(DtoMappers.saavnDetailSongs(null).isEmpty())
        assertTrue(DtoMappers.saavnDetailSongs(org.json.JSONObject("""{"success":false}""")).isEmpty())
        assertTrue(
            DtoMappers.saavnDetailSongs(
                org.json.JSONObject("""{"success":true,"data":{"id":"1","songs":[]}}"""),
            ).isEmpty(),
        )
    }

    // ---- v1.1.3 item 11: EQ direction proofs (time-domain RMS) ----

    /** Steady-state RMS of a sine through an EqChain with one band set. */
    private fun chainRms(freqHz: Double, bandIndex: Int, gainDb: Float, sampleRate: Int = 44100): Double {
        val chain = DspLogic.EqChain()
        val gains = FloatArray(10)
        if (bandIndex >= 0) gains[bandIndex] = gainDb
        chain.configure(sampleRate, gains, 0.0)
        var sumSq = 0.0
        var n = 0
        val total = sampleRate // 1 s: plenty for the 31 Hz transient to settle
        for (i in 0 until total) {
            val x = 0.1 * kotlin.math.sin(2 * Math.PI * freqHz * i / sampleRate)
            val y = chain.process(x)
            if (i >= total - 16384) { sumSq += y * y; n++ }
        }
        return kotlin.math.sqrt(sumSq / n)
    }

    @Test fun eqDirection_31hzBoostRaisesRms_cutLowersRms() {
        val unity = chainRms(31.0, -1, 0f)
        val boostRatio = chainRms(31.0, 0, 10f) / unity
        val cutRatio = chainRms(31.0, 0, -10f) / unity
        // +10 dB at band centre = x3.16 amplitude; tolerance for the
        // peaking skirt + finite measurement window.
        assertTrue("31 Hz +10 dB ratio $boostRatio must be ~3.16", boostRatio in 2.4..4.0)
        assertTrue("31 Hz -10 dB ratio $cutRatio must be ~0.316", cutRatio in 0.24..0.40)
    }

    @Test fun eqDirection_62hzBoostRaisesRms() {
        val unity = chainRms(62.0, -1, 0f)
        val boostRatio = chainRms(62.0, 1, 10f) / unity
        assertTrue("62 Hz +10 dB ratio $boostRatio must be ~3.16", boostRatio in 2.4..4.0)
    }

    @Test fun eqDirection_1khzCutLowersRms() {
        val unity = chainRms(1000.0, -1, 0f)
        val cutRatio = chainRms(1000.0, 5, -10f) / unity
        assertTrue("1 kHz -10 dB ratio $cutRatio must be ~0.316", cutRatio in 0.24..0.40)
    }

    @Test fun bandSliderMapping_topIsPlus12_bottomIsMinus12() {
        assertEquals(12f, DspLogic.bandSliderGainDb(0f), 1e-6f)
        assertEquals(-12f, DspLogic.bandSliderGainDb(1f), 1e-6f)
        assertEquals(0f, DspLogic.bandSliderGainDb(0.5f), 1e-6f)
        assertEquals(6f, DspLogic.bandSliderGainDb(0.25f), 1e-6f)
        assertEquals(-6f, DspLogic.bandSliderGainDb(0.75f), 1e-6f)
        // Out-of-travel drags clamp, never wrap or invert.
        assertEquals(12f, DspLogic.bandSliderGainDb(-0.3f), 1e-6f)
        assertEquals(-12f, DspLogic.bandSliderGainDb(1.4f), 1e-6f)
    }

    @Test fun presetState_flatIsTrueZeroState() {
        val s = DspLogic.presetState(DspLogic.BUILT_IN_PRESETS.first { it.name == "Flat" })
        assertTrue(s.bandGainsDb.all { it == 0f })
        assertEquals(0f, s.preampDb, 1e-6f)
        assertEquals(0, s.bassBoost)
        assertEquals(0, s.virtualizer)
    }

    @Test fun presetState_carriesPresetValuesExactly() {
        val bass = DspLogic.BUILT_IN_PRESETS.first { it.name == "Bass" }
        val s = DspLogic.presetState(bass)
        assertEquals(listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f), s.bandGainsDb.toList())
        // v1.1.18: the Bass & Stage card is gone — the preset's
        // stored bassBoost/virtualizer fields are IGNORED on apply
        // (kept in the data class for file compatibility only).
        assertEquals(0, s.bassBoost)
        assertEquals(0, s.virtualizer)
        assertEquals(0f, s.preampDb, 1e-6f)
    }

    @Test fun effectivePreamp_autoOnlyWhenToggleOn() {
        val boosted = floatArrayOf(0f, 0f, 0f, 0f, 0f, 12f, 0f, 0f, 0f, 0f)
        // Toggle OFF: the boost must NOT pull the preamp down.
        assertEquals(0.0, DspLogic.effectivePreampDb(0f, false, boosted), 1e-9)
        assertEquals(-2.0, DspLogic.effectivePreampDb(-2f, false, boosted), 1e-9)
        // Toggle ON: preamp drops by the largest boost.
        assertEquals(-12.0, DspLogic.effectivePreampDb(0f, true, boosted), 1e-9)
    }

    @Test fun totalGainDb_modeOff_ignoresReplayGain() {
        val info = ReplayGainInfo(trackGainDb = -6.0, trackPeak = 0.5)
        assertEquals(
            0.0,
            DspLogic.totalGainDb(0f, false, FloatArray(10), "off", info, 0f),
            1e-9,
        )
        assertEquals(
            -6.0,
            DspLogic.totalGainDb(0f, true, floatArrayOf(6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), "off", null, 0f),
            1e-9,
        )
    }

    // ---- v1.1.19: route-aware overall effects gate ----

    @Test fun effectsGate_speakerDefaultsOff_otherRoutesOn() {
        assertFalse(DspLogic.defaultEffectsEnabled("SPEAKER"))
        assertTrue(DspLogic.defaultEffectsEnabled("WIRED_HEADSET"))
        assertTrue(DspLogic.defaultEffectsEnabled("BLUETOOTH"))
        assertTrue(DspLogic.defaultEffectsEnabled("USB_DAC"))
        assertFalse(DspLogic.effectsEnabledForRoute("SPEAKER", null))
        assertTrue(DspLogic.effectsEnabledForRoute("BLUETOOTH", null))
        // Stored choices win over defaults in both directions.
        assertTrue(DspLogic.effectsEnabledForRoute("SPEAKER", true))
        assertFalse(DspLogic.effectsEnabledForRoute("BLUETOOTH", false))
    }

    @Test fun effectsGate_overallOff_bypassesEveryEqualizerLayer() {
        assertFalse(DspLogic.equalizerCardActive(false, true, false))
        assertFalse(DspLogic.equalizerCardActive(true, false, false))
        assertFalse(DspLogic.equalizerCardActive(true, true, true))
        assertTrue(DspLogic.equalizerCardActive(true, true, false))

        assertFalse(DspLogic.hearingLayerActive(false, true, true, false))
        assertFalse(DspLogic.hearingLayerActive(true, false, true, false))
        assertFalse(DspLogic.hearingLayerActive(true, true, false, false))
        assertTrue(DspLogic.hearingLayerActive(true, true, true, false))

        assertFalse(DspLogic.toneLayerActive(false, false, 10, 0))
        assertFalse(DspLogic.toneLayerActive(true, false, 0, 0))
        assertTrue(DspLogic.toneLayerActive(true, false, -10, 0))

        assertEquals(0f to false, DspLogic.effectiveStageSettings(false, false, 0.5f, true))
        assertEquals(0f to false, DspLogic.effectiveStageSettings(true, true, 0.5f, true))
        assertEquals(0.5f to true, DspLogic.effectiveStageSettings(true, false, 0.5f, true))
    }

    // ---- v1.1.3 item 13: clear-cache-on-close selection ----

    @Test fun clearableCache_neverSelectsUserContent() {
        val entries = listOf(
            SonoraLogic.CacheEntry("stream_cache", 5_000_000L, userContent = false),
            SonoraLogic.CacheEntry("temp_files", 2_000_000L, userContent = false),
            SonoraLogic.CacheEntry("offline_downloads", 900_000_000L, userContent = true),
            SonoraLogic.CacheEntry("favourites_db", 40_000L, userContent = true),
            SonoraLogic.CacheEntry("settings_prefs", 4_000L, userContent = true),
        )
        assertEquals(
            listOf("stream_cache", "temp_files"),
            SonoraLogic.clearableCachePaths(entries),
        )
        // Byte accounting matches the selection exactly: downloads excluded.
        assertEquals(7_000_000L, SonoraLogic.clearableCacheBytes(entries))
    }

    // ---- v1.1.3 item 16: theme resolution ----

    @Test fun resolveDarkTheme_modeWins_systemFollows() {
        assertTrue(SonoraLogic.resolveDarkTheme("dark", systemDark = false))
        assertTrue(SonoraLogic.resolveDarkTheme("dark", systemDark = true))
        assertFalse(SonoraLogic.resolveDarkTheme("light", systemDark = true))
        assertFalse(SonoraLogic.resolveDarkTheme("light", systemDark = false))
        assertTrue(SonoraLogic.resolveDarkTheme("system", systemDark = true))
        assertFalse(SonoraLogic.resolveDarkTheme("system", systemDark = false))
        // Unknown values behave like "system" rather than breaking.
        assertTrue(SonoraLogic.resolveDarkTheme("anything", systemDark = true))
    }

    @Test fun resolveAccentArgb_namesAndDynamicFallback() {
        assertEquals(0xFF1ED760, SonoraLogic.resolveAccentArgb("green", null))
        assertEquals(0xFF00BCD4, SonoraLogic.resolveAccentArgb("cyan", null))
        assertEquals(0xFFFFB300, SonoraLogic.resolveAccentArgb("amber", null))
        assertEquals(0xFF8E6BF1, SonoraLogic.resolveAccentArgb("violet", null))
        // Dynamic wins when a Material You primary exists…
        assertEquals(0xFF123456, SonoraLogic.resolveAccentArgb("dynamic", 0xFF123456))
        // …and falls back to brand green when it doesn't (pre-API 31).
        assertEquals(0xFF1ED760, SonoraLogic.resolveAccentArgb("dynamic", null))
        assertEquals(0xFF1ED760, SonoraLogic.resolveAccentArgb("unknown", null))
    }

    @Test fun motionDurations_modesAndSystemGate() {
        assertEquals(
            SonoraLogic.MotionDurations(260, 220),
            SonoraLogic.motionDurations("smooth", systemAnimationsOn = true),
        )
        assertEquals(
            SonoraLogic.MotionDurations(150, 120),
            SonoraLogic.motionDurations("reduced", systemAnimationsOn = true),
        )
        assertEquals(
            SonoraLogic.MotionDurations(0, 0),
            SonoraLogic.motionDurations("off", systemAnimationsOn = true),
        )
        assertEquals(
            SonoraLogic.MotionDurations(0, 0),
            SonoraLogic.motionDurations("smooth", systemAnimationsOn = false),
        )
        assertEquals(
            SonoraLogic.MotionDurations(260, 220),
            SonoraLogic.motionDurations("unknown", systemAnimationsOn = true),
        )
    }

    // ---------- v1.1.3 item 19: content-level dedupe ----------

    private fun song(
        id: String, title: String, artist: String, durSec: Long,
        albumKey: String = "", kbps: Int = 320, art: String? = null,
    ) = AudioTrack(
        id = id, title = title, artist = artist, durationMs = durSec * 1000,
        mediaUri = "https://x/$id", albumKey = albumKey, bitrateKbps = kbps,
        artworkUri = art,
    )

    @Test fun dedupe_sameRecordingDifferentIds_merged() {
        // His screenshot case: same title/artist/duration, different
        // Saavn ids and different cover art.
        val a = song("s1", "Endhayya Saami", "Anurag Kulkarni", 214, art = "https://img/1")
        val b = song("s2", "Endhayya Saami", "Anurag Kulkarni", 215, art = "https://img/2")
        val out = SonoraLogic.dedupeSongs(listOf(a, b))
        assertEquals(1, out.size)
        assertEquals("s1", out[0].id) // first occurrence wins ties
    }

    @Test fun dedupe_movieTagSuffix_merged() {
        val a = song("s1", "Yeshanagula (From \"Upendra\")", "S. P. Balasubrahmanyam", 260)
        val b = song("s2", "Yeshanagula", "S. P. Balasubrahmanyam", 260)
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
        val c = song("s3", "Ala Bolelo - Telugu", "Shankar Mahadevan", 240)
        val d = song("s4", "Ala Bolelo", "Shankar Mahadevan", 241)
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(c, d)).size)
    }

    @Test fun dedupe_versionVariants_keptSeparate() {
        // v1.1.34 fingerprint rule: version tags alone do not keep
        // copies separate — only a clearly different duration does
        // (see fingerprint_remixDiffDuration_keptSeparate).
        val orig = song("s1", "Boom Boom", "Devi Sri Prasad", 200)
        val reprise = song("s2", "Boom Boom (Reprise)", "Devi Sri Prasad", 200)
        val remix = song("s3", "Boom Boom - Remix", "Devi Sri Prasad", 200)
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(orig, reprise, remix)).size)
    }

    @Test fun dedupe_durationTooFarApart_keptSeparate() {
        val a = song("s1", "Boom Boom", "Devi Sri Prasad", 200)
        val b = song("s2", "Boom Boom", "Devi Sri Prasad", 206) // 6 s apart
        assertEquals(2, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    @Test fun dedupe_missingDuration_titleArtistDecides() {
        val a = song("s1", "Boom Boom", "Devi Sri Prasad", 0)
        val b = song("s2", "Boom Boom", "Devi Sri Prasad", 200)
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    @Test fun dedupe_keepsBetterCopy_albumThenBitrate() {
        val plain = song("s1", "Boom Boom", "Devi Sri Prasad", 200, kbps = 320)
        val withAlbum = song("s2", "Boom Boom", "Devi Sri Prasad", 200,
            albumKey = "saavn_album_9", kbps = 160, art = "https://img/album")
        val out = SonoraLogic.dedupeSongs(listOf(plain, withAlbum))
        assertEquals(1, out.size)
        assertEquals("s2", out[0].id) // album id beats bitrate
        assertEquals("https://img/album", out[0].artworkUri) // survivor keeps its art
        val hi = song("s3", "Boom Boom", "Devi Sri Prasad", 200, kbps = 320)
        val lo = song("s4", "Boom Boom", "Devi Sri Prasad", 200, kbps = 96)
        assertEquals("s3", SonoraLogic.dedupeSongs(listOf(lo, hi))[0].id)
    }

    @Test fun dedupe_differentArtists_keptSeparate() {
        // v1.1.34 fingerprint rule: same title + same duration is
        // the same song even when artist details differ (the
        // duplicate-with-different-details report). Different
        // duration AND different artist stays separate (see
        // fingerprint_sameTitleDiffDurationAndArtist_bothKept).
        val a = song("s1", "Boom Boom", "Devi Sri Prasad", 200)
        val b = song("s2", "Boom Boom", "Another Singer", 200)
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    // ---------- v1.1.3 item 18: search context decision ----------

    @Test fun searchContextKind_priority() {
        val withAlbum = song("s1", "T", "Artist A", 100, albumKey = "saavn_album_1")
        assertEquals(
            SonoraLogic.SearchContext.ALBUM,
            SonoraLogic.searchContextKind(withAlbum),
        )
        val artistOnly = song("s2", "T", "Artist A", 100)
        assertEquals(
            SonoraLogic.SearchContext.ARTIST,
            SonoraLogic.searchContextKind(artistOnly),
        )
        val neither = song("s3", "T", "Unknown Artist", 100)
        assertEquals(
            SonoraLogic.SearchContext.SAME_QUERY,
            SonoraLogic.searchContextKind(neither),
        )
    }

    @Test fun buildContextQueue_tappedInside_staysAtPosition() {
        val ctx = listOf(
            song("a", "A", "X", 100), song("b", "B", "X", 100), song("c", "C", "X", 100),
        )
        val (queue, index) = SonoraLogic.buildContextQueue(ctx, ctx[1])
        assertEquals(listOf("a", "b", "c"), queue.map { it.id })
        assertEquals(1, index)
    }

    @Test fun buildContextQueue_tappedMissing_leadsQueue() {
        val tapped = song("t", "T", "X", 100)
        val ctx = listOf(song("a", "A", "X", 100), song("b", "B", "X", 100))
        val (queue, index) = SonoraLogic.buildContextQueue(ctx, tapped)
        assertEquals(listOf("t", "a", "b"), queue.map { it.id })
        assertEquals(0, index)
    }

    @Test fun appendUnique_dedupesById_keepsOrder() {
        fun t(id: String) = AudioTrack(id = id, title = id, mediaUri = "https://x/$id")
        val merged = SonoraLogic.appendUnique(
            listOf(t("a"), t("b")),
            listOf(t("b"), t("c"), t("a"), t("d")),
        )
        assertEquals(listOf("a", "b", "c", "d"), merged.map { it.id })
        assertEquals(listOf("a", "b"), SonoraLogic.appendUnique(listOf(t("a"), t("b")), emptyList()).map { it.id })
    }

    @Test fun shortenUrl_hostAndFileOnly() {
        assertEquals(
            "aac.saavncdn.com/…/3d34604c_320.mp4",
            SonoraLogic.shortenUrl("https://aac.saavncdn.com/218/3d34604c_320.mp4"),
        )
        assertEquals(
            "archive.org/…/song.flac",
            SonoraLogic.shortenUrl("https://archive.org/download/item1/song.flac"),
        )
        assertEquals("example.com/a.mp3", SonoraLogic.shortenUrl("https://example.com/a.mp3"))
        // Local paths pass through untouched.
        assertEquals("/storage/emulated/0/Music", SonoraLogic.shortenUrl("/storage/emulated/0/Music"))
    }

    // ---- v1.1.4 regression: Search context-swap state machine ----
    // The exact sequence behind the v1.1.3 "songs are not playing"
    // report: tap a song (playQueue with a one-item timeline), the
    // album context arrives async, and the timeline is edited around
    // the playing item. These tests pin the invariant that the swap
    // can never remove, replace or lose the playing item, in both
    // playback modes, including slow/failed context fetches.

    /** Applies a swap plan to a timeline exactly as PlayerController does. */
    private fun applyPlan(
        timeline: List<String>,
        currentIndex: Int,
        plan: SonoraLogic.ContextSwapPlan,
    ): Pair<List<String>, Int> {
        val out = timeline.toMutableList()
        while (out.size > plan.removeTailFrom) out.removeAt(plan.removeTailFrom)
        out.addAll(currentIndex + 1, plan.tailIds)
        repeat(plan.removeHeadCount) { out.removeAt(0) }
        out.addAll(0, plan.headIds)
        return out to plan.newCurrentIndex
    }

    @Test fun contextSwap_afterSingleItemPlay_keepsSongPlaying() {
        // Search tap: timeline is exactly the tapped song.
        val timeline = listOf("t")
        // Its album arrives: the song sits mid-album.
        val context = listOf("a1", "a2", "t", "a4", "a5")
        val plan = SonoraLogic.planContextSwap(timeline, 0, context, "t")
        assertTrue(plan != null)
        val (newTimeline, newIndex) = applyPlan(timeline, 0, plan!!)
        assertEquals(context, newTimeline)
        assertEquals(2, newIndex)
        assertEquals("t", newTimeline[newIndex])
    }

    @Test fun contextSwap_midQueue_replacesSurroundingsOnly() {
        // A queue was already playing; the tapped song is at index 1.
        val timeline = listOf("x", "t", "y")
        val context = listOf("t", "b2", "b3")
        val plan = SonoraLogic.planContextSwap(timeline, 1, context, "t")!!
        val (newTimeline, newIndex) = applyPlan(timeline, 1, plan)
        assertEquals(context, newTimeline)
        assertEquals(0, newIndex)
        assertEquals("t", newTimeline[newIndex])
    }

    @Test fun contextSwap_contextIsJustTheSong_isIdentity() {
        val plan = SonoraLogic.planContextSwap(listOf("t"), 0, listOf("t"), "t")!!
        val (newTimeline, newIndex) = applyPlan(listOf("t"), 0, plan)
        assertEquals(listOf("t"), newTimeline)
        assertEquals(0, newIndex)
    }

    @Test fun contextSwap_refused_whenContextMissesTheSong() {
        // A failed/foreign context must leave the playing queue alone.
        assertNull(SonoraLogic.planContextSwap(listOf("t"), 0, listOf("a", "b"), "t"))
    }

    @Test fun contextSwap_refused_whenNewerPlaySuperseded() {
        // The user already tapped another song before the context for
        // the first one landed: the timeline's current item no longer
        // matches, so the stale swap is dropped, never applied.
        assertNull(
            SonoraLogic.planContextSwap(listOf("other"), 0, listOf("t", "a"), "t"),
        )
        assertNull(
            SonoraLogic.planContextSwap(listOf("t", "u"), 5, listOf("t", "a"), "t"),
        )
        assertNull(
            SonoraLogic.planContextSwap(emptyList(), -1, listOf("t"), "t"),
        )
    }

    // ---------- (E) artwork swipe direction + force-previous ----------

    @Test fun swipe_leftIsNext_rightIsPrevious() {
        // Displacement measured end − start from absolute pointer
        // positions: finger ending LEFT of start is negative.
        assertEquals(SonoraLogic.SwipeAction.NEXT, SonoraLogic.swipeAction(-61f))
        assertEquals(SonoraLogic.SwipeAction.NEXT, SonoraLogic.swipeAction(-400f))
        assertEquals(SonoraLogic.SwipeAction.PREVIOUS, SonoraLogic.swipeAction(61f))
        assertEquals(SonoraLogic.SwipeAction.PREVIOUS, SonoraLogic.swipeAction(400f))
        assertEquals(SonoraLogic.SwipeAction.NONE, SonoraLogic.swipeAction(0f))
        assertEquals(SonoraLogic.SwipeAction.NONE, SonoraLogic.swipeAction(-59f))
        assertEquals(SonoraLogic.SwipeAction.NONE, SonoraLogic.swipeAction(59f))
        assertEquals(SonoraLogic.SwipeAction.NEXT, SonoraLogic.swipeAction(-60f))
        assertEquals(SonoraLogic.SwipeAction.PREVIOUS, SonoraLogic.swipeAction(60f))
    }

    @Test fun mediaButtonNav_nextPreviousPressOnly() {
        // Earbud / Bluetooth next and previous presses map to
        // navigation; releases and other keys keep default handling.
        assertEquals(
            SonoraLogic.MediaButtonNav.NEXT,
            SonoraLogic.mediaButtonNav(SonoraLogic.MEDIA_KEY_NEXT, SonoraLogic.MEDIA_ACTION_DOWN),
        )
        assertEquals(
            SonoraLogic.MediaButtonNav.PREVIOUS,
            SonoraLogic.mediaButtonNav(SonoraLogic.MEDIA_KEY_PREVIOUS, SonoraLogic.MEDIA_ACTION_DOWN),
        )
        assertEquals(null, SonoraLogic.mediaButtonNav(SonoraLogic.MEDIA_KEY_NEXT, 1))
        assertEquals(null, SonoraLogic.mediaButtonNav(SonoraLogic.MEDIA_KEY_PREVIOUS, 1))
        assertEquals(null, SonoraLogic.mediaButtonNav(85, SonoraLogic.MEDIA_ACTION_DOWN))
        assertEquals(null, SonoraLogic.mediaButtonNav(79, SonoraLogic.MEDIA_ACTION_DOWN))
    }

    @Test fun playRecovery_idlePrepares_endedRestarts() {
        assertEquals(
            SonoraLogic.PlayRecovery.PREPARE,
            SonoraLogic.playRecoveryAction(SonoraLogic.PLAYER_STATE_IDLE, 5),
        )
        assertEquals(
            SonoraLogic.PlayRecovery.RESTART_CURRENT,
            SonoraLogic.playRecoveryAction(SonoraLogic.PLAYER_STATE_ENDED, 5),
        )
        assertEquals(SonoraLogic.PlayRecovery.NONE, SonoraLogic.playRecoveryAction(3, 5))
        assertEquals(SonoraLogic.PlayRecovery.NONE, SonoraLogic.playRecoveryAction(2, 5))
        assertEquals(
            SonoraLogic.PlayRecovery.NONE,
            SonoraLogic.playRecoveryAction(SonoraLogic.PLAYER_STATE_IDLE, 0),
        )
        assertEquals(
            SonoraLogic.PlayRecovery.NONE,
            SonoraLogic.playRecoveryAction(SonoraLogic.PLAYER_STATE_ENDED, 0),
        )
    }

    @Test fun endedRecovery_nextOnlyWhenQueueHasNext() {
        assertEquals(1, SonoraLogic.endedRecoveryIndex(0, 5, 0))
        assertEquals(4, SonoraLogic.endedRecoveryIndex(3, 5, 2))
        assertEquals(-1, SonoraLogic.endedRecoveryIndex(4, 5, 0))
        assertEquals(-1, SonoraLogic.endedRecoveryIndex(0, 1, 0))
        assertEquals(-1, SonoraLogic.endedRecoveryIndex(0, 5, SonoraLogic.REPEAT_MODE_ONE))
        assertEquals(-1, SonoraLogic.endedRecoveryIndex(-1, 5, 0))
    }

    // ---- v1.1.31: manual queue block + shuffle bag + stall ----

    @Test fun manualInsert_keepsTapOrderAfterCurrent() {
        // No block yet: first manual song lands right after current.
        assertEquals(3, SonoraLogic.manualInsertIndex(2, -1, 10))
        // Block exists (ends at 5): next manual song joins its end.
        assertEquals(5, SonoraLogic.manualInsertIndex(2, 5, 10))
        // Stale block behind current is ignored.
        assertEquals(3, SonoraLogic.manualInsertIndex(2, 1, 10))
        // Clamped to queue size.
        assertEquals(10, SonoraLogic.manualInsertIndex(9, -1, 10))
    }

    @Test fun shuffleBag_noRepeatUntilCycleComplete() {
        // Played {0,1}, current 2: only 3 and 4 remain.
        val pick = SonoraLogic.shuffleBagPick(5, 2, setOf(0, 1), 0)
        assertEquals(3, pick)
        val pick2 = SonoraLogic.shuffleBagPick(5, 2, setOf(0, 1), 1)
        assertEquals(4, pick2)
        // Cycle complete: fresh bag, still never the current song.
        val fresh = SonoraLogic.shuffleBagPick(5, 2, setOf(0, 1, 3, 4), 0)
        assertTrue(fresh in listOf(0, 1, 3, 4))
        assertEquals(-1, SonoraLogic.shuffleBagPick(1, 0, emptySet(), 0))
    }

    @Test fun bufferingStall_thresholds() {
        assertTrue(SonoraLogic.isBufferingStall(12_500L, 0L))
        assertFalse(SonoraLogic.isBufferingStall(5_000L, 0L))
        assertFalse(SonoraLogic.isBufferingStall(20_000L, 3_000L))
    }

    @Test fun forcePrevious_jumpsStraightToPreviousIndex() {
        // Mid-queue: always current − 1, never "restart current".
        assertEquals(1, SonoraLogic.previousItemIndex(2, 5, wrap = false))
        assertEquals(0, SonoraLogic.previousItemIndex(1, 5, wrap = false))
        // First item without wrap: nowhere to go (−1 → caller
        // restarts the first item, the only sane target).
        assertEquals(-1, SonoraLogic.previousItemIndex(0, 5, wrap = false))
        // First item with repeat-all wrap: last item.
        assertEquals(4, SonoraLogic.previousItemIndex(0, 5, wrap = true))
        // Single-song queue: no previous exists either way.
        assertEquals(-1, SonoraLogic.previousItemIndex(0, 1, wrap = true))
        assertEquals(-1, SonoraLogic.previousItemIndex(0, 1, wrap = false))
        // Invalid inputs refuse rather than guess.
        assertEquals(-1, SonoraLogic.previousItemIndex(0, 0, wrap = true))
        assertEquals(-1, SonoraLogic.previousItemIndex(7, 5, wrap = true))
        assertEquals(-1, SonoraLogic.previousItemIndex(-1, 5, wrap = true))
    }

    @Test fun contextSwap_failedFetch_leavesQueueUntouched() {
        // searchContextQueue's failure contract: empty context ->
        // buildContextQueue still yields the tapped song alone, and a
        // size-1 result never triggers a swap in MainActivity.
        val tapped = track(id = "t")
        val (queue, index) = SonoraLogic.buildContextQueue(emptyList(), tapped)
        assertEquals(listOf("t"), queue.map { it.id })
        assertEquals(0, index)
    }

    // ---- v1.1.5: EQ curve + stereo stage (crossfeed / balance / limiter) ----

    @Test fun responseCurve_flatGains_flatLine() {
        val freqs = doubleArrayOf(20.0, 62.0, 250.0, 1000.0, 4000.0, 16000.0)
        val curve = DspLogic.responseCurveDb(FloatArray(10), 44100, freqs)
        assertTrue("flat EQ must draw a flat line: ${curve.toList()}", curve.all { kotlin.math.abs(it) < 0.01 })
    }

    @Test fun responseCurve_boost62_peaksNear62() {
        val gains = FloatArray(10)
        gains[1] = 10f // 62 Hz band
        val freqs = doubleArrayOf(31.0, 62.0, 125.0, 1000.0, 8000.0)
        val curve = DspLogic.responseCurveDb(gains, 44100, freqs)
        assertTrue("62 Hz point ${curve[1]} must be ≈ +10 dB", curve[1] in 9.0..10.5)
        assertTrue("1 kHz point ${curve[3]} must be small", kotlin.math.abs(curve[3]) < 3.0)
        assertTrue("peak must be at 62 Hz", curve[1] == curve.max())
    }

    /** Runs a stereo signal through a configured stage; returns (leftRms, rightRms, maxAbs). */
    private fun stageRun(
        balance: Float, limiter: Boolean,
        freqHz: Double = 1000.0, ampL: Double = 0.5, ampR: Double = 0.5,
        seconds: Double = 0.5, sampleRate: Int = 44100,
    ): Triple<Double, Double, Double> {
        val stage = DspLogic.StereoStage()
        stage.configure(sampleRate, balance, limiter)
        var sumL = 0.0; var sumR = 0.0; var maxAbs = 0.0; var n = 0
        val total = (sampleRate * seconds).toInt()
        for (i in 0 until total) {
            val t = 2 * Math.PI * freqHz * i / sampleRate
            val (l, r) = stage.processFrame(ampL * kotlin.math.sin(t), ampR * kotlin.math.sin(t))
            if (i >= total / 2) {
                sumL += l * l; sumR += r * r; n++
                maxAbs = maxOf(maxAbs, kotlin.math.abs(l), kotlin.math.abs(r))
            }
        }
        return Triple(kotlin.math.sqrt(sumL / n), kotlin.math.sqrt(sumR / n), maxAbs)
    }

    @Test fun stereoStage_neutral_isExactIdentity() {
        val stage = DspLogic.StereoStage()
        stage.configure(44100, 0f, false)
        assertTrue(stage.inactive)
        val (l, r) = stage.processFrame(0.3, -0.7)
        assertEquals(0.3, l, 0.0)
        assertEquals(-0.7, r, 0.0)
    }

    // v1.1.18: the crossfeed test is gone with the crossfeed itself
    // (Bass & Stage card removed; the stage is balance + limiter).

    @Test fun balance_centreUnchanged_fullRightSilencesLeft() {
        val centre = stageRun(balance = 0f, limiter = false)
        val plain = stageRun(balance = 0f, limiter = false, ampL = 0.5, ampR = 0.5)
        assertEquals(plain.first, centre.first, 1e-9)
        val right = stageRun(balance = 1f, limiter = false)
        assertEquals(0.0, right.first, 1e-12)
        assertEquals(centre.second, right.second, 1e-9)
        val left = stageRun(balance = -1f, limiter = false)
        assertEquals(0.0, left.second, 1e-12)
        assertEquals(centre.first, left.first, 1e-9)
    }

    @Test fun limiter_quietSignal_passesUnchanged() {
        val stage = DspLogic.StereoStage()
        stage.configure(44100, 0f, true)
        // Peak 0.5 < ceiling 0.891: every sample must pass bit-exact.
        for (i in 0 until 4410) {
            val x = 0.5 * kotlin.math.sin(2 * Math.PI * 440.0 * i / 44100)
            val (l, r) = stage.processFrame(x, x)
            assertEquals(x, l, 0.0)
            assertEquals(x, r, 0.0)
        }
    }

    @Test fun limiter_overCeilingSine_staysAtOrBelowCeiling() {
        val loud = stageRun(balance = 0f, limiter = true, ampL = 1.5, ampR = 1.5)
        assertTrue(
            "limited peak ${loud.third} must be ≤ ceiling ${DspLogic.LIMITER_CEILING_LINEAR}",
            loud.third <= DspLogic.LIMITER_CEILING_LINEAR + 1e-9,
        )
        // And it must actually be limiting (not just muting).
        assertTrue("limited RMS ${loud.first} must stay substantial", loud.first > 0.4)
    }

    // ---- v1.1.5: single-item mode session (tap -> next -> next) ----

    @Test fun singleMode_session_playsThreeSongsInOrder_thenStops() {
        // Simulated single-item session over a 3-song queue, repeat
        // off: tap plays index 0, track-end advance walks 1, 2, and
        // then reports "finished" (-1) — never an empty timeline.
        var idx = 0
        val visited = mutableListOf(idx)
        repeat(2) {
            idx = SonoraLogic.singleModeNextIndex(idx, 3, shuffle = false, repeatAll = false, shufflePick = -1)
            visited += idx
        }
        assertEquals(listOf(0, 1, 2), visited)
        assertEquals(-1, SonoraLogic.singleModeNextIndex(2, 3, shuffle = false, repeatAll = false, shufflePick = -1))
    }

    @Test fun singleMode_repeatAll_wrapsToFirst() {
        assertEquals(0, SonoraLogic.singleModeNextIndex(2, 3, shuffle = false, repeatAll = true, shufflePick = -1))
        assertEquals(0, SonoraLogic.singleModeNextIndex(0, 1, shuffle = false, repeatAll = true, shufflePick = -1))
    }

    @Test fun singleMode_edges_neverInvalid() {
        assertEquals(-1, SonoraLogic.singleModeNextIndex(0, 0, shuffle = false, repeatAll = true, shufflePick = -1))
        assertEquals(-1, SonoraLogic.singleModeNextIndex(0, 1, shuffle = false, repeatAll = false, shufflePick = -1))
        assertEquals(-1, SonoraLogic.singleModeNextIndex(5, 3, shuffle = false, repeatAll = true, shufflePick = -1))
        assertEquals(-1, SonoraLogic.singleModeNextIndex(-1, 3, shuffle = false, repeatAll = true, shufflePick = -1))
    }

    @Test fun singleMode_shuffle_usesPick_neverCurrent() {
        assertEquals(2, SonoraLogic.singleModeNextIndex(0, 3, shuffle = true, repeatAll = false, shufflePick = 2))
        // A pick equal to the current index steps forward instead of replaying.
        assertEquals(1, SonoraLogic.singleModeNextIndex(0, 3, shuffle = true, repeatAll = false, shufflePick = 0))
        assertEquals(0, SonoraLogic.singleModeNextIndex(2, 3, shuffle = true, repeatAll = false, shufflePick = 2))
    }

    @Test fun headroom_flatIsZero_boostsReduceIt() {
        assertEquals(0.0, DspLogic.headroomDb(0f, FloatArray(10), 0), 1e-9)
        val gains = FloatArray(10)
        gains[5] = 6f
        gains[0] = -3f // cuts do not add to the peak estimate
        // −(preamp 2 + max boost 6 + bass estimate 40% × 0.1 = 4) = −12
        assertEquals(-12.0, DspLogic.headroomDb(2f, gains, 40), 1e-9)
        // A negative preamp ADDS headroom back but never above 0 here:
        // −(−6 + 6 + 0) = 0
        assertEquals(0.0, DspLogic.headroomDb(-6f, gains, 0), 1e-9)
    }

    // ---------- v1.1.8 (item 9): Like pop + burst ----------

    @Test fun likePopScale_endpointsAndKeyframes() {
        assertEquals(1f, SonoraLogic.likePopScale(0f), 1e-6f)
        assertEquals(1.45f, SonoraLogic.likePopScale(0.35f), 1e-6f)
        assertEquals(0.92f, SonoraLogic.likePopScale(0.65f), 1e-6f)
        assertEquals(1f, SonoraLogic.likePopScale(1f), 1e-6f)
    }

    @Test fun likePopScale_interpolatesAndClamps() {
        // Halfway up the overshoot ramp: 1 + 0.45 * 0.5.
        assertEquals(1.225f, SonoraLogic.likePopScale(0.175f), 1e-6f)
        // Out-of-range t clamps to the end keyframes.
        assertEquals(1f, SonoraLogic.likePopScale(-0.5f), 1e-6f)
        assertEquals(1f, SonoraLogic.likePopScale(1.5f), 1e-6f)
    }

    @Test fun likeBurst_startsAtCentreOpaque_endsOutFaded() {
        val start = SonoraLogic.likeBurstParticles(0f)
        assertEquals(6, start.size)
        start.forEach {
            assertEquals(0f, it.distanceFraction, 1e-6f)
            assertEquals(1f, it.alpha, 1e-6f)
            assertEquals(1f, it.scale, 1e-6f)
        }
        val end = SonoraLogic.likeBurstParticles(1f)
        end.forEach {
            assertEquals(1f, it.distanceFraction, 1e-6f)
            assertEquals(0f, it.alpha, 1e-6f)
            assertEquals(0.6f, it.scale, 1e-6f)
        }
    }

    @Test fun likeBurst_anglesFanEvenly_distanceEasesOut() {
        val mid = SonoraLogic.likeBurstParticles(0.5f)
        // Ease-out: halfway in time is 75% of the radius.
        mid.forEach { assertEquals(0.75f, it.distanceFraction, 1e-6f) }
        val angles = mid.map { it.angleDeg }
        assertEquals(listOf(-60f, 0f, 60f, 120f, 180f, 240f), angles)
    }

    @Test fun likeBurst_edgeCases() {
        assertEquals(0, SonoraLogic.likeBurstParticles(0.5f, count = 0).size)
        assertEquals(3, SonoraLogic.likeBurstParticles(0.5f, count = 3).size)
        // Progress clamps: negative behaves as 0, >1 as 1.
        assertEquals(0f, SonoraLogic.likeBurstParticles(-1f)[0].distanceFraction, 1e-6f)
        assertEquals(0f, SonoraLogic.likeBurstParticles(2f)[0].alpha, 1e-6f)
    }

    // ---- v1.1.9: restore index remapping (AUDIT P1-3) ----

    @Test fun remapRestoredIndex_currentSurvives() {
        // Nothing dropped: index unchanged.
        assertEquals(2, SonoraLogic.remapRestoredIndex(listOf("a", "b", "c"), 2, listOf("a", "b", "c")))
        // A track BEFORE the current one dropped: the pointer follows
        // the saved current ID, not the raw number (the v1.1.8 bug
        // resumed the wrong song here).
        assertEquals(1, SonoraLogic.remapRestoredIndex(listOf("a", "b", "c"), 2, listOf("b", "c")))
    }

    @Test fun remapRestoredIndex_currentDropped_successorThenPredecessor() {
        // Current dropped, a later track survives -> nearest successor.
        assertEquals(1, SonoraLogic.remapRestoredIndex(listOf("a", "b", "c", "d"), 1, listOf("a", "c", "d")))
        // Current and everything after it dropped -> nearest predecessor.
        assertEquals(0, SonoraLogic.remapRestoredIndex(listOf("a", "b", "c"), 2, listOf("a")))
        // Nothing of the saved list survives in the resolved list -> 0.
        assertEquals(0, SonoraLogic.remapRestoredIndex(listOf("a", "b"), 1, listOf("x", "y")))
        // Empty resolution -> -1 (caller must not restore).
        assertEquals(-1, SonoraLogic.remapRestoredIndex(listOf("a"), 0, emptyList()))
    }

    // ---- v1.1.9: watchdog verdict (AUDIT P0-1/P0-3) ----

    @Test fun watchdogVerdict_healthyPlaybackIsOk() {
        // READY, right index, playing.
        assertEquals(
            SonoraLogic.WatchdogVerdict.OK,
            SonoraLogic.watchdogVerdict(true, 3, 16, 4, 4, true),
        )
        // BUFFERING the tapped item is fine too.
        assertEquals(
            SonoraLogic.WatchdogVerdict.OK,
            SonoraLogic.watchdogVerdict(true, 2, 16, 4, 4, true),
        )
        // ENDED: the tap landed and a short track already finished.
        assertEquals(
            SonoraLogic.WatchdogVerdict.OK,
            SonoraLogic.watchdogVerdict(true, 4, 16, 4, 4, false),
        )
    }

    @Test fun watchdogVerdict_zombieAndSilentFailuresRecover() {
        // Disconnected (zombie) controller — the headline bug.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(false, 3, 16, 4, 4, true),
        )
        // Connected but timeline empty: setMediaItems never landed.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(true, 1, 0, 0, 4, false),
        )
        // IDLE with items: prepare/play never landed.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(true, 1, 16, 4, 4, true),
        )
        // READY but playWhenReady false: play() never landed.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(true, 3, 16, 4, 4, false),
        )
        // Wrong timeline index: the tap's item is not current.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(true, 3, 16, 2, 4, true),
        )
    }

    // ---- v1.1.9: artwork sample size (AUDIT P1-9) ----

    @Test fun artworkSampleSize_powersOfTwo() {
        assertEquals(1, SonoraLogic.artworkSampleSize(600, 400, 720)) // already small enough
        assertEquals(1, SonoraLogic.artworkSampleSize(720, 720, 720))
        assertEquals(2, SonoraLogic.artworkSampleSize(1440, 1440, 720))
        assertEquals(4, SonoraLogic.artworkSampleSize(3000, 2000, 720))
        assertEquals(8, SonoraLogic.artworkSampleSize(6000, 6000, 720))
        assertEquals(1, SonoraLogic.artworkSampleSize(0, 0, 720)) // degenerate input
        assertEquals(1, SonoraLogic.artworkSampleSize(100, 100, 0))
    }

    // ---- v1.1.9: neutral source display names (brand sweep) ----

    @Test fun sourceDisplayName_hidesSaavnBrand() {
        assertEquals("Online", SonoraLogic.sourceDisplayName("SAAVN"))
        assertEquals("Local", SonoraLogic.sourceDisplayName("LOCAL"))
        assertEquals("Archive", SonoraLogic.sourceDisplayName("ARCHIVE"))
        assertEquals("Audius", SonoraLogic.sourceDisplayName("AUDIUS"))
        assertEquals("Jamendo", SonoraLogic.sourceDisplayName("JAMENDO"))
    }

    @Test fun displayAttribution_stripsJioSaavnPrefix() {
        assertEquals("A. R. Rahman", SonoraLogic.displayAttribution("JioSaavn — A. R. Rahman"))
        assertEquals("A. R. Rahman", SonoraLogic.displayAttribution("JioSaavn - A. R. Rahman"))
        assertEquals(null, SonoraLogic.displayAttribution("JioSaavn"))
        assertEquals(null, SonoraLogic.displayAttribution(null))
        assertEquals(null, SonoraLogic.displayAttribution("  "))
        assertEquals(
            "Internet Archive — Some Uploader",
            SonoraLogic.displayAttribution("Internet Archive — Some Uploader"),
        )
    }

    // ---- v1.1.10: central navigation model ----

    @Test fun visibleTabs_localOn_showsAllFourInOrder() {
        assertEquals(
            listOf(
                SonoraLogic.TAB_HOME, SonoraLogic.TAB_SEARCH,
                SonoraLogic.TAB_LIBRARY, SonoraLogic.TAB_SETTINGS,
            ),
            SonoraLogic.visibleTabs(localSourceOn = true),
        )
    }

    @Test fun visibleTabs_localOff_dropsLibraryOnly() {
        assertEquals(
            listOf(
                SonoraLogic.TAB_HOME, SonoraLogic.TAB_SEARCH,
                SonoraLogic.TAB_SETTINGS,
            ),
            SonoraLogic.visibleTabs(localSourceOn = false),
        )
    }

    @Test fun tabAfterLocalSourceOff_libraryLandsHome_othersStay() {
        assertEquals(
            SonoraLogic.TAB_HOME,
            SonoraLogic.tabAfterLocalSourceOff(SonoraLogic.TAB_LIBRARY),
        )
        assertEquals(
            SonoraLogic.TAB_SEARCH,
            SonoraLogic.tabAfterLocalSourceOff(SonoraLogic.TAB_SEARCH),
        )
        assertEquals(
            SonoraLogic.TAB_SETTINGS,
            SonoraLogic.tabAfterLocalSourceOff(SonoraLogic.TAB_SETTINGS),
        )
        assertEquals(
            SonoraLogic.TAB_HOME,
            SonoraLogic.tabAfterLocalSourceOff(SonoraLogic.TAB_HOME),
        )
    }

    // ---- v1.1.10: Library fixed A->Z order ----

    @Test fun sortForLibrary_titleAZ_caseInsensitive() {
        val tracks = listOf(
            track("1", title = "banana"),
            track("2", title = "Apple"),
            track("3", title = "cherry"),
            track("4", title = "apricot"),
        )
        assertEquals(
            listOf("2", "4", "1", "3"),
            SonoraLogic.sortForLibrary(tracks).map { it.id },
        )
    }

    @Test fun sortForLibrary_tiesBreakByArtistThenId() {
        val tracks = listOf(
            track("b", title = "Same", artist = "Zed"),
            track("a", title = "Same", artist = "Amy"),
            track("c", title = "same", artist = "Amy"),
        )
        // "Same"/"same" tie on title -> Amy before Zed; Amy pair ties
        // on artist -> id order a < c.
        assertEquals(
            listOf("a", "c", "b"),
            SonoraLogic.sortForLibrary(tracks).map { it.id },
        )
    }

    // ---- v1.1.10: name badge ----

    @Test fun badgeDefault_isTheShippedM2Look() {
        val d = SonoraLogic.BadgeConfig.DEFAULT
        assertEquals("Sai Teja", d.text)
        assertEquals("sans", d.fontKey)
        assertEquals("bold", d.weightKey)
        assertFalse(d.italic)
        assertEquals(22f, d.sizeSp)
        assertEquals(0f, d.letterSpacingSp)
        assertEquals(SonoraLogic.BADGE_COLOR_RAINBOW, d.colorMode)
        assertTrue(d.glowEnabled)
        assertEquals(1.0f, d.glowIntensity)
        assertEquals(18f, d.glowRadius)
        assertEquals(SonoraLogic.BADGE_GLOW_MATCH, d.glowColorMode)
        assertEquals(SonoraLogic.BADGE_ANIM_BREATHE, d.animMode)
        assertEquals(2600, d.animDurationMs)
    }

    @Test fun badgeRainbow_saiTeja_matchesShippedM2Palette() {
        val cfg = SonoraLogic.BadgeConfig.DEFAULT
        // "Sai Teja" non-space letters: S a i T e j a -> palette 0..6.
        val expectedDark = listOf(
            0xFFFF7043, 0xFFFFCA28, 0xFF66BB6A, 0xFF26C6DA,
            0xFF42A5F5, 0xFFAB47BC, 0xFFEC407A,
        )
        val expectedLight = listOf(
            0xFFE64A19, 0xFFF57F17, 0xFF2E7D32, 0xFF00838F,
            0xFF1565C0, 0xFF6A1B9A, 0xFFAD1457,
        )
        for (i in 0..6) {
            assertEquals(
                expectedDark[i],
                SonoraLogic.badgeLetterArgb(cfg, i, 7, 0xFFFFFFFF, dark = true),
            )
            assertEquals(
                expectedLight[i],
                SonoraLogic.badgeLetterArgb(cfg, i, 7, 0xFF111116, dark = false),
            )
        }
        // The palette cycles for longer names.
        assertEquals(
            expectedDark[0],
            SonoraLogic.badgeLetterArgb(cfg, 7, 9, 0xFFFFFFFF, dark = true),
        )
    }

    @Test fun badgeSingleAndThemeModes_returnTheChosenColor() {
        val single = SonoraLogic.BadgeConfig.DEFAULT.copy(
            colorMode = SonoraLogic.BADGE_COLOR_SINGLE, singleArgb = 0xFF123456,
        )
        assertEquals(
            0xFF123456,
            SonoraLogic.badgeLetterArgb(single, 3, 7, 0xFFFFFFFF, dark = true),
        )
        val theme = SonoraLogic.BadgeConfig.DEFAULT.copy(
            colorMode = SonoraLogic.BADGE_COLOR_THEME,
        )
        assertEquals(
            0xFF111116,
            SonoraLogic.badgeLetterArgb(theme, 0, 7, 0xFF111116, dark = false),
        )
    }

    @Test fun badgeGradient_endpointsExact_midpointBlends() {
        val cfg = SonoraLogic.BadgeConfig.DEFAULT.copy(
            colorMode = SonoraLogic.BADGE_COLOR_GRADIENT,
            gradStartArgb = 0xFF000000, gradEndArgb = 0xFFFFFFFF,
        )
        assertEquals(
            0xFF000000,
            SonoraLogic.badgeLetterArgb(cfg, 0, 3, 0L, dark = true),
        )
        assertEquals(
            0xFFFFFFFF,
            SonoraLogic.badgeLetterArgb(cfg, 2, 3, 0L, dark = true),
        )
        val mid = SonoraLogic.badgeLetterArgb(cfg, 1, 3, 0L, dark = true)
        val midChannel = (mid shr 16) and 0xFF
        assertTrue("mid channel $midChannel should be ~127", midChannel in 126..129)
        // A single letter takes the gradient start.
        assertEquals(
            0xFF000000,
            SonoraLogic.badgeLetterArgb(cfg, 0, 1, 0L, dark = true),
        )
    }

    @Test fun badgeWave_breatheStaggers_pulseUniform_noneFlat() {
        val phase = 1.3f
        val b0 = SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_BREATHE, phase, 0)
        val b3 = SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_BREATHE, phase, 3)
        assertTrue("breathe must stagger per letter", b0 != b3)
        val p0 = SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_PULSE, phase, 0)
        val p5 = SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_PULSE, phase, 5)
        assertEquals(p0, p5, 0.0001f)
        assertEquals(
            0.5f,
            SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_NONE, phase, 2),
            0.0001f,
        )
        // Wave travels with a wider step than breathe.
        val w1 = SonoraLogic.badgeLetterWave(SonoraLogic.BADGE_ANIM_WAVE, phase, 1)
        assertTrue(w1 != b0)
    }

    @Test fun badgeGlowAlpha_shippedCurvesAndIntensityClamp() {
        // v1.1.9 curves at intensity 1: dark 0.35+0.55w, light 0.15+0.35w.
        assertEquals(0.35f, SonoraLogic.badgeGlowAlpha(0f, dark = true, 1.0f), 0.001f)
        assertEquals(0.90f, SonoraLogic.badgeGlowAlpha(1f, dark = true, 1.0f), 0.001f)
        assertEquals(0.15f, SonoraLogic.badgeGlowAlpha(0f, dark = false, 1.0f), 0.001f)
        assertEquals(0.50f, SonoraLogic.badgeGlowAlpha(1f, dark = false, 1.0f), 0.001f)
        // Intensity scales, and the result clamps to a valid alpha.
        assertEquals(0.45f, SonoraLogic.badgeGlowAlpha(1f, dark = true, 0.5f), 0.001f)
        assertEquals(1.0f, SonoraLogic.badgeGlowAlpha(1f, dark = true, 2.0f), 0.001f)
        assertEquals(0.0f, SonoraLogic.badgeGlowAlpha(1f, dark = true, 0.0f), 0.001f)
    }

    @Test fun badgeLetterScale_matchesShippedBreathing() {
        assertEquals(0.97f, SonoraLogic.badgeLetterScale(0f), 0.001f)
        assertEquals(1.02f, SonoraLogic.badgeLetterScale(1f), 0.001f)
    }

    @Test fun moods_eightCategoriesWithTeluguQueries() {
        assertEquals(8, SonoraLogic.MOODS.size)
        assertEquals(
            listOf("Party", "Chill", "Melody", "Love", "Sad", "Folk", "Devotional", "Mass / Energy"),
            SonoraLogic.MOODS.map { it.label },
        )
        assertTrue(SonoraLogic.MOODS.all { it.query.startsWith("telugu ") })
        assertEquals(SonoraLogic.MOODS.size, SonoraLogic.MOODS.map { it.key }.distinct().size)
    }

    // ---- v1.1.11: All Playlists browse categories ----

    @Test fun browseCategories_godsErasTypesComplete() {
        val cats = SonoraLogic.PLAYLIST_CATEGORIES
        assertEquals(19, cats.size)
        assertEquals(
            10, cats.count { it.group == SonoraLogic.BROWSE_GROUP_GODS },
        )
        assertEquals(
            listOf("Shiva", "Vishnu", "Venkateswara", "Ayyappa", "Ganesh",
                "Hanuman", "Krishna", "Lakshmi", "Durga", "Sai Baba"),
            cats.filter { it.group == SonoraLogic.BROWSE_GROUP_GODS }.map { it.label },
        )
        assertEquals(
            listOf("1980s", "1990s", "2000s", "2010s", "Latest"),
            cats.filter { it.group == SonoraLogic.BROWSE_GROUP_ERAS }.map { it.label },
        )
        assertEquals(
            listOf("Viral Hits", "Top 50", "Item Songs", "Romantic Hits"),
            cats.filter { it.group == SonoraLogic.BROWSE_GROUP_TYPES }.map { it.label },
        )
        assertEquals(cats.size, cats.map { it.key }.distinct().size)
        assertTrue(cats.all { it.query.startsWith("telugu ") })
        assertTrue(cats.all { it.group in SonoraLogic.BROWSE_GROUPS })
        assertEquals(
            listOf("By God", "By Mood", "By Era", "By Type"),
            SonoraLogic.BROWSE_GROUPS,
        )
    }

    @Test fun dedupePlaylists_byKeyThenNormalisedName() {
        fun pl(key: String, name: String) =
            com.sonora.audio.data.AlbumInfo(key = key, name = name, artist = "A")
        val out = SonoraLogic.dedupePlaylists(
            listOf(
                pl("saavn_playlist_1", "Telugu Hits"),
                pl("saavn_playlist_1", "Telugu Hits"),      // same key
                pl("saavn_playlist_2", "  telugu hits "),    // same normalised name
                pl("saavn_playlist_3", "Other"),
            ),
        )
        assertEquals(listOf("saavn_playlist_1", "saavn_playlist_3"), out.map { it.key })
    }

    // ---- v1.1.11: playlist pagination ----

    @Test fun playlistPaging_fullPageContinuesShortPageStops() {
        // A full page means there may be more.
        assertTrue(SonoraLogic.shouldFetchNextPlaylistPage(50, 50))
        assertTrue(SonoraLogic.shouldFetchNextPlaylistPage(100, 50))
        // A short or empty page is the end of the list.
        assertFalse(SonoraLogic.shouldFetchNextPlaylistPage(80, 30))
        assertFalse(SonoraLogic.shouldFetchNextPlaylistPage(50, 0))
        // The hard cap stops even a full page.
        assertFalse(
            SonoraLogic.shouldFetchNextPlaylistPage(
                SonoraLogic.PLAYLIST_MAX_SONGS, SonoraLogic.PLAYLIST_PAGE_SIZE,
            ),
        )
        assertEquals(50, SonoraLogic.PLAYLIST_PAGE_SIZE)
        assertEquals(500, SonoraLogic.PLAYLIST_MAX_SONGS)
    }

    // ---- v1.1.13: ONE unified back stack per tab ----
    // Internal pages (browse / category / mood / trending / local
    // search) and detail pages (album / artist / playlist) are
    // entries of the SAME stack — the v1.1.12 two-stack split let a
    // detail opened from an internal page unwind straight to the
    // tab root, skipping the internal page (the user's recording).

    private fun albumPage(key: String, source: String = SourceTypes.SAAVN) =
        SonoraLogic.NavPage.Album(
            com.sonora.audio.data.AlbumInfo(key = key, name = key, artist = "a", sourceType = source),
        )
    private fun artistPage(key: String, source: String = SourceTypes.SAAVN) =
        SonoraLogic.NavPage.Artist(
            com.sonora.audio.data.ArtistInfo(key = key, name = key, sourceType = source),
        )

    @Test fun navStack_pushPopStepsOneLevelAtATime() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Playlist(7L))
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_pl_1"))
        stack = SonoraLogic.stackPush(stack, artistPage("saavn_ar_1"))
        assertEquals(3, stack.size)
        assertEquals("artist:saavn_ar_1", stack.last().stackKey)
        // Each pop removes exactly the top page — never two levels.
        stack = SonoraLogic.stackPop(stack)
        assertEquals("album:saavn_pl_1", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertEquals("playlist:7", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
        // Popping the root is a safe no-op, never a stale page.
        assertTrue(SonoraLogic.stackPop(stack).isEmpty())
    }

    @Test fun navStack_consecutiveDuplicatePushIsNoOp() {
        val one = SonoraLogic.stackPush(emptyList(), albumPage("saavn_pl_1"))
        val two = SonoraLogic.stackPush(one, albumPage("saavn_pl_1"))
        assertEquals(1, two.size)
        // A DIFFERENT page on top is a real new level.
        val three = SonoraLogic.stackPush(two, albumPage("saavn_pl_2"))
        assertEquals(2, three.size)
        // Internal pages dedupe by key the same way.
        var home: List<SonoraLogic.NavPage> = emptyList()
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Browse)
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Browse)
        assertEquals(1, home.size)
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Category("era"))
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Category("era"))
        assertEquals(2, home.size)
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Category("gods"))
        assertEquals(3, home.size)
    }

    @Test fun navStack_withoutLocalDropsOnlyLocalPages() {
        val stack = listOf(
            SonoraLogic.NavPage.Browse,
            SonoraLogic.NavPage.Playlist(3L),
            albumPage("local_album", SourceTypes.LOCAL),
            albumPage("saavn_pl_9"),
            artistPage("local_artist", SourceTypes.LOCAL),
            artistPage("saavn_ar_9"),
        )
        val out = SonoraLogic.stackWithoutLocal(stack)
        // Internal pages survive the filter; only local DETAILS go.
        assertEquals(
            listOf("browse", "album:saavn_pl_9", "artist:saavn_ar_9"),
            out.map { it.stackKey },
        )
    }

    // Acceptance chain 1 (the user's video — the ship gate):
    // Home → All Playlists browse → "Telugu Folk Songs" playlist →
    // Back must land on the BROWSE page, then on the Home root.
    @Test fun navChain_browsePlaylistBackLandsOnBrowse() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Browse)
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_playlist_folk"))
        assertEquals("album:saavn_playlist_folk", stack.last().stackKey)
        assertTrue(stack.last().isDetail)
        stack = SonoraLogic.stackPop(stack)
        assertEquals(SonoraLogic.NavPage.Browse, stack.last())
        assertFalse(stack.last().isDetail)
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
    }

    // Acceptance chain 2: browse → category grid → playlist → Back
    // steps grid, browse, root — one level per pop.
    @Test fun navChain_browseCategoryPlaylistStepsLevelByLevel() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Browse)
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Category("era_1990s"))
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_playlist_90s"))
        assertEquals(
            listOf("browse", "category:era_1990s", "album:saavn_playlist_90s"),
            stack.map { it.stackKey },
        )
        stack = SonoraLogic.stackPop(stack)
        assertEquals("category:era_1990s", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertEquals("browse", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
    }

    // Acceptance chain 3: mood page → playlist → Back → mood page.
    @Test fun navChain_moodPlaylistBackLandsOnMood() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Mood("chill"))
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_playlist_chill"))
        stack = SonoraLogic.stackPop(stack)
        assertEquals(SonoraLogic.NavPage.Mood("chill"), stack.last())
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
    }

    // Acceptance chain 4: Trending → detail → Back → Trending.
    @Test fun navChain_trendingDetailBackLandsOnTrending() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Trending)
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_album_1"))
        stack = SonoraLogic.stackPop(stack)
        assertEquals(SonoraLogic.NavPage.Trending, stack.last())
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
    }

    // Acceptance chain 5: a playlist keeps its stack POSITION under
    // deeper pages opened from it (TrackOptions → album → artist):
    // Back returns INTO the playlist, never to the root.
    @Test fun navChain_playlistKeepsPositionUnderDeeperPages() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, SonoraLogic.NavPage.Playlist(7L))
        stack = SonoraLogic.stackPush(stack, albumPage("local_album"))
        stack = SonoraLogic.stackPush(stack, artistPage("local_artist"))
        stack = SonoraLogic.stackPop(stack)
        assertEquals("album:local_album", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertEquals(SonoraLogic.NavPage.Playlist(7L), stack.last())
        assertEquals(SonoraLogic.NavPage.Playlist(7L), stack.first())
    }

    // Acceptance chain 6: Search → album → deeper detail pops level
    // by level to the (empty) Search root.
    @Test fun navChain_searchAlbumArtistPopsToRoot() {
        var stack: List<SonoraLogic.NavPage> = emptyList()
        stack = SonoraLogic.stackPush(stack, albumPage("saavn_album_9"))
        stack = SonoraLogic.stackPush(stack, artistPage("saavn_artist_9"))
        stack = SonoraLogic.stackPop(stack)
        assertEquals("album:saavn_album_9", stack.last().stackKey)
        stack = SonoraLogic.stackPop(stack)
        assertTrue(stack.isEmpty())
    }

    // Acceptance chains 7+8: stacks are independent per tab — work
    // on one tab's list never touches another's (Library's playlist
    // pops to the Library root while a Home chain stays intact).
    @Test fun navStacks_areIndependentPerTab() {
        var home: List<SonoraLogic.NavPage> = emptyList()
        var library: List<SonoraLogic.NavPage> = emptyList()
        home = SonoraLogic.stackPush(home, SonoraLogic.NavPage.Browse)
        home = SonoraLogic.stackPush(home, albumPage("saavn_playlist_folk"))
        library = SonoraLogic.stackPush(library, SonoraLogic.NavPage.Playlist(11L))
        library = SonoraLogic.stackPop(library)
        assertTrue(library.isEmpty())
        assertEquals(
            listOf("browse", "album:saavn_playlist_folk"),
            home.map { it.stackKey },
        )
    }

    @Test fun navTapResets_onlyOnCurrentTabRetap() {
        assertTrue(SonoraLogic.navTapResets(SonoraLogic.TAB_HOME, SonoraLogic.TAB_HOME))
        assertTrue(SonoraLogic.navTapResets(SonoraLogic.TAB_LIBRARY, SonoraLogic.TAB_LIBRARY))
        assertFalse(SonoraLogic.navTapResets(SonoraLogic.TAB_HOME, SonoraLogic.TAB_SETTINGS))
        assertFalse(SonoraLogic.navTapResets(SonoraLogic.TAB_SETTINGS, SonoraLogic.TAB_HOME))
    }

    // ---- v1.1.12 (BUG 1): task-removed decision ----

    @Test fun taskRemovedAction_wipesOnlyWhenToggleOn() {
        assertEquals(
            SonoraLogic.TaskRemovedAction.WIPE_THEN_STOP,
            SonoraLogic.taskRemovedAction(clearCacheOnClose = true),
        )
        assertEquals(
            SonoraLogic.TaskRemovedAction.STOP_ONLY,
            SonoraLogic.taskRemovedAction(clearCacheOnClose = false),
        )
    }

    // ---------- v1.1.17: stream-URL freshness + tap-to-sound ----------

    @Test fun streamUrlFresh_windowRules() {
        val now = 100_000_000L
        // No stamp (restored queue after process death) is NEVER fresh.
        assertFalse(SonoraLogic.streamUrlFresh(0L, now))
        // A stamp from the future (clock skew) is not fresh either.
        assertFalse(SonoraLogic.streamUrlFresh(now + 1_000L, now))
        // Just fetched, and anything inside the 30-minute window, is fresh.
        assertTrue(SonoraLogic.streamUrlFresh(now, now))
        assertTrue(SonoraLogic.streamUrlFresh(now - 29L * 60_000L, now))
        // At and past the window edge the link must be re-resolved.
        assertFalse(SonoraLogic.streamUrlFresh(now - SonoraLogic.STREAM_URL_FRESH_MS, now))
        assertFalse(SonoraLogic.streamUrlFresh(now - 3L * 3_600_000L, now))
        // A custom window is honoured verbatim.
        assertTrue(SonoraLogic.streamUrlFresh(now - 500L, now, windowMs = 1_000L))
        assertFalse(SonoraLogic.streamUrlFresh(now - 1_500L, now, windowMs = 1_000L))
    }

    @Test fun tapToSoundMs_neverNegative() {
        assertEquals(1_250L, SonoraLogic.tapToSoundMs(10_000L, 11_250L))
        assertEquals(0L, SonoraLogic.tapToSoundMs(10_000L, 10_000L))
        // A sound stamp earlier than the tap (clock weirdness) clamps to 0.
        assertEquals(0L, SonoraLogic.tapToSoundMs(10_000L, 9_000L))
    }

    @Test fun bufferContract_startFastProtectionDeep() {
        // The start threshold is the latency lever: half a second.
        assertEquals(500, SonoraLogic.BUFFER_FOR_PLAYBACK_MS)
        // Rebuffer resume stays well under the stock 5_000 ms.
        assertEquals(2_000, SonoraLogic.BUFFER_AFTER_REBUFFER_MS)
        // Mid-playback protection: floor below ceiling, both deep.
        assertTrue(SonoraLogic.BUFFER_MIN_MS >= 10_000)
        assertTrue(SonoraLogic.BUFFER_MAX_MS >= SonoraLogic.BUFFER_MIN_MS)
    }

    // ---------- v1.1.17: karaoke removal regression ----------
    // PlayerController.mediaItem builds its URI through
    // SonoraLogic.playUriFor ONLY. Until v1.1.16 a prepared-
    // karaoke hook was consulted before the cache; the hook and
    // the whole feature are deleted, and these tests pin the
    // surviving selection: cache file wins, otherwise the
    // track's own URI, nothing else is ever consulted.

    @Test fun playUriFor_cachedFileWins() {
        assertEquals(
            "file:///data/cache/track1.m4a",
            SonoraLogic.playUriFor("file:///data/cache/track1.m4a", "https://mirror/stream.mp3"),
        )
    }

    @Test fun playUriFor_noCacheFallsBackToTrackUri() {
        assertEquals(
            "https://mirror/stream.mp3",
            SonoraLogic.playUriFor(null, "https://mirror/stream.mp3"),
        )
        assertEquals(
            "file:///sdcard/Music/local.flac",
            SonoraLogic.playUriFor(null, "file:///sdcard/Music/local.flac"),
        )
    }

    // ---------- v1.1.18: Adaptive Hearing math ----------

    @Test fun hearingLifts_flatThresholds_zeroLift() {
        val t = floatArrayOf(-20f, -20f, -20f, -20f, -20f, -20f, -20f)
        assertTrue(DspLogic.hearingLifts(t).all { it == 0f })
    }

    @Test fun hearingLifts_relativeToBestEarFrequency() {
        // Best threshold -30 at 1 kHz; 8 kHz is 10 dB worse -> +10 lift.
        val t = floatArrayOf(-25f, -28f, -30f, -30f, -28f, -25f, -20f)
        val lifts = DspLogic.hearingLifts(t)
        assertEquals(0f, lifts[3], 1e-6f) // reference frequency: no lift
        assertEquals(10f, lifts[6], 1e-6f)
        assertEquals(5f, lifts[0], 1e-6f)
    }

    @Test fun hearingLifts_capAndSmoothingHold() {
        // Worst case: one frequency 50 dB below the rest.
        val t = floatArrayOf(-50f, -50f, -50f, -50f, -50f, -50f, 0f)
        val lifts = DspLogic.hearingLifts(t)
        println("HEARING-MATH lifts for isolated unheard spike: ${lifts.toList()}")
        assertTrue("cap: ${lifts.toList()}", lifts.all { it <= DspLogic.HEARING_MAX_LIFT_DB })
        for (i in 1 until lifts.size) {
            assertTrue(
                "adjacent step ${lifts[i - 1]} -> ${lifts[i]} exceeds ${DspLogic.HEARING_MAX_STEP_DB}",
                kotlin.math.abs(lifts[i] - lifts[i - 1]) <= DspLogic.HEARING_MAX_STEP_DB + 1e-6f,
            )
        }
        // The spike itself is smoothed down to one max step.
        assertEquals(DspLogic.HEARING_MAX_STEP_DB, lifts[6], 1e-4f)
        // A broad loss reaches the cap.
        val broad = DspLogic.hearingLifts(floatArrayOf(-50f, -40f, -30f, -20f, -10f, -5f, 0f))
        println("HEARING-MATH lifts for broad loss: ${broad.toList()}")
        assertEquals(DspLogic.HEARING_MAX_LIFT_DB, broad[6], 1e-4f)
        assertTrue(broad.all { it in 0f..DspLogic.HEARING_MAX_LIFT_DB })
    }

    @Test fun hearingBandGains_interpolationAndEdges() {
        val lifts = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f)
        val bands = DspLogic.hearingBandGains(lifts)
        assertEquals(10, bands.size)
        // Band centres exactly on test frequencies take their lift.
        assertEquals(1f, bands[0], 1e-4f) // 31 Hz -> edge: 125 Hz lift
        assertEquals(4f, bands[5], 1e-4f) // 1000 Hz exactly
        assertEquals(7f, bands[9], 1e-4f) // 16000 Hz -> edge: 8 kHz lift
        // 500 Hz sits between 250 (3) and 1000 (4) test points.
        assertTrue("500 Hz band ${bands[4]} between 3 and 4", bands[4] in 3f..4f)
    }

    @Test fun hearingAgePresets_shapesAndCaps() {
        val under = DspLogic.agePresetLifts(DspLogic.HEARING_SOURCE_UNDER30)
        assertEquals(0f, under[0], 1e-6f) // lows flat
        assertEquals(0f, under[3], 1e-6f) // mids flat
        assertEquals(4f, under[6], 1e-6f) // highs lifted
        val mid = DspLogic.agePresetLifts(DspLogic.HEARING_SOURCE_AGE3060)
        assertTrue(mid[3] >= 3f && mid[6] >= 6f)
        val over = DspLogic.agePresetLifts(DspLogic.HEARING_SOURCE_OVER60)
        assertTrue(over[0] >= 3f && over[6] >= 8f)
        for (src in listOf(
            DspLogic.HEARING_SOURCE_UNDER30,
            DspLogic.HEARING_SOURCE_AGE3060,
            DspLogic.HEARING_SOURCE_OVER60,
        )) {
            val lifts = DspLogic.agePresetLifts(src)
            assertTrue(lifts.all { it in 0f..DspLogic.HEARING_MAX_LIFT_DB })
            for (i in 1 until lifts.size) {
                assertTrue(kotlin.math.abs(lifts[i] - lifts[i - 1]) <= DspLogic.HEARING_MAX_STEP_DB)
            }
        }
        // Unknown source falls back to FLAT (no lift — the safe
        // default for a key the app itself never writes).
        assertTrue(DspLogic.agePresetLifts("bogus").all { it == 0f })
    }

    @Test fun hearingClearSoft_tiltAbove4kOnly() {
        assertEquals(0f, DspLogic.clearSoftAdjustDb(1000, DspLogic.CLEAR_SOFT_CLEAR), 1e-6f)
        assertEquals(0f, DspLogic.clearSoftAdjustDb(4000, DspLogic.CLEAR_SOFT_CLEAR), 1e-6f)
        assertEquals(2f, DspLogic.clearSoftAdjustDb(16000, DspLogic.CLEAR_SOFT_CLEAR), 1e-6f)
        assertEquals(-2f, DspLogic.clearSoftAdjustDb(16000, DspLogic.CLEAR_SOFT_SOFT), 1e-6f)
        assertEquals(0f, DspLogic.clearSoftAdjustDb(16000, DspLogic.CLEAR_SOFT_NONE), 1e-6f)
        // Applied over a maxed profile the total still clamps at 12.
        val bands = DspLogic.hearingProfileBandGains(
            FloatArray(7) { DspLogic.HEARING_MAX_LIFT_DB }, DspLogic.CLEAR_SOFT_CLEAR,
        )
        assertTrue(bands.all { it <= DspLogic.HEARING_MAX_LIFT_DB })
    }

    @Test fun hearingToneWav_stereoOneChannelOnly_peakCapped() {
        val bytes = DspLogic.hearingToneWavBytes(1000, ear = 0, levelDb = 0f)
        val expected = 44 + (0.6 * 44100).toInt() * 4
        assertEquals(expected, bytes.size)
        fun sample(frame: Int, ch: Int): Int {
            val off = 44 + frame * 4 + ch * 2
            return (bytes[off].toInt() and 0xFF) or (bytes[off + 1].toInt() shl 8)
                .let { if (it >= 32768) it - 65536 else it }
        }
        var peakL = 0
        var peakR = 0
        for (f in 0 until 26460) {
            peakL = maxOf(peakL, kotlin.math.abs(sample(f, 0)))
            peakR = maxOf(peakR, kotlin.math.abs(sample(f, 1)))
        }
        assertEquals("right channel must be silent", 0, peakR)
        assertTrue("0 dB step peak $peakL at the hard cap", peakL <= (0.5 * 32767).toInt() + 2)
        assertTrue("0 dB step peak $peakL near the cap", peakL > (0.45 * 32767).toInt())
        // Quieter steps are strictly quieter.
        val quiet = DspLogic.hearingToneWavBytes(1000, ear = 1, levelDb = -25f)
        var peakQuiet = 0
        for (f in 0 until 26460) {
            val off = 44 + f * 4 + 2
            val s = (quiet[off].toInt() and 0xFF) or (quiet[off + 1].toInt() shl 8)
                .let { if (it >= 32768) it - 65536 else it }
            peakQuiet = maxOf(peakQuiet, kotlin.math.abs(s))
        }
        assertTrue("−25 dB step must be far quieter: $peakQuiet vs $peakL", peakQuiet < peakL / 10)
        // Fades: the first and last samples are (near-)silent.
        assertTrue(kotlin.math.abs(sample(0, 0)) < 100)
        assertTrue(kotlin.math.abs(sample(26459, 0)) < 100)
    }

    // ---------- v1.1.18: Tone (SoundAlive dials) ----------

    @Test fun toneMappings_endpointsAndLabels() {
        assertEquals(-8f, DspLogic.toneTiltDb(-50), 1e-6f)
        assertEquals(0f, DspLogic.toneTiltDb(0), 1e-6f)
        assertEquals(8f, DspLogic.toneTiltDb(50), 1e-6f)
        assertEquals(-6f, DspLogic.vocalBellDb(-50), 1e-6f)
        assertEquals(6f, DspLogic.vocalBellDb(50), 1e-6f)
        // Out-of-range sliders clamp.
        assertEquals(8f, DspLogic.toneTiltDb(99), 1e-6f)
        assertEquals(-6f, DspLogic.vocalBellDb(-99), 1e-6f)
        assertEquals("Balanced", DspLogic.toneValueLabel(0, "Bass", "Treble"))
        assertEquals("Bass +3", DspLogic.toneValueLabel(-15, "Bass", "Treble"))
        assertEquals("Treble +2", DspLogic.toneValueLabel(10, "Bass", "Treble"))
        assertEquals("Vocal +10", DspLogic.toneValueLabel(50, "Instrument", "Vocal"))
    }

    @Test fun toneStage_centreIsExactIdentity() {
        val stage = DspLogic.ToneStage()
        stage.configure(44100, 0f, 0f)
        assertTrue(stage.inactive)
        assertEquals(0.37, stage.process(0.37), 0.0)
        assertEquals(-0.91, stage.process(-0.91), 0.0)
    }

    /** Combined tone response (dB) at a frequency: shelf pair + bell, summed. */
    private fun toneMagDb(tiltDb: Float, bellDb: Float, freqHz: Double): Double {
        val sr = 44100
        var db = 0.0
        db += DspLogic.magnitudeDb(
            DspLogic.lowShelfCoeffs(
                DspLogic.TONE_PIVOT_HZ, -tiltDb.toDouble(), DspLogic.TONE_SHELF_SLOPE, sr,
            ), freqHz, sr,
        )
        db += DspLogic.magnitudeDb(
            DspLogic.highShelfCoeffs(
                DspLogic.TONE_PIVOT_HZ, tiltDb.toDouble(), DspLogic.TONE_SHELF_SLOPE, sr,
            ), freqHz, sr,
        )
        db += DspLogic.magnitudeDb(
            DspLogic.peakingCoeffs(
                DspLogic.VOCAL_BELL_HZ, bellDb.toDouble(), DspLogic.VOCAL_BELL_Q, sr,
            ), freqHz, sr,
        )
        return db
    }

    @Test fun toneStage_tiltShapeAndMonotonic() {
        fun magAt(slider: Int, freqHz: Double): Double =
            toneMagDb(DspLogic.toneTiltDb(slider), 0f, freqHz)
        // Full Treble: lows cut ~8, highs lifted ~8, pivot near flat.
        assertTrue("20 Hz ${magAt(50, 20.0)}", magAt(50, 20.0) in -9.5..-6.5)
        assertTrue("16 kHz ${magAt(50, 16000.0)}", magAt(50, 16000.0) in 6.5..9.5)
        assertTrue("pivot ${magAt(50, 900.0)}", kotlin.math.abs(magAt(50, 900.0)) < 1.5)
        // Full Bass mirrors it.
        assertTrue(magAt(-50, 20.0) in 6.5..9.5)
        assertTrue(magAt(-50, 16000.0) in -9.5..-6.5)
        // Monotonic in the slider at the top end.
        assertTrue(magAt(10, 16000.0) < magAt(30, 16000.0))
        assertTrue(magAt(30, 16000.0) < magAt(50, 16000.0))
    }

    @Test fun toneStage_vocalBellShape() {
        assertTrue(
            "bell peak ${toneMagDb(0f, DspLogic.vocalBellDb(50), 1000.0)}",
            toneMagDb(0f, DspLogic.vocalBellDb(50), 1000.0) in 5.0..6.5,
        )
        assertTrue(
            kotlin.math.abs(toneMagDb(0f, DspLogic.vocalBellDb(50), 100.0)) < 2.0,
        )
        assertTrue(toneMagDb(0f, DspLogic.vocalBellDb(-50), 1000.0) in -6.5..-5.0)
    }

    @Test fun eqChain_processNoClip_filtersWithoutSoftClip() {
        // A hot signal through a flat chain passes unclipped via
        // processNoClip (the hearing layer's path), while process()
        // soft-clips it — the two entry points really differ.
        val chain = DspLogic.EqChain()
        chain.configure(44100, FloatArray(10), 0.0)
        var noClipPeak = 0.0
        var clipPeak = 0.0
        for (i in 0 until 4410) {
            val x = 1.4 * kotlin.math.sin(2 * Math.PI * 440.0 * i / 44100)
            noClipPeak = maxOf(noClipPeak, kotlin.math.abs(chain.processNoClip(x)))
            clipPeak = maxOf(clipPeak, kotlin.math.abs(chain.process(x)))
        }
        assertTrue("no-clip peak $noClipPeak", noClipPeak > 1.3)
        assertTrue("soft-clip peak $clipPeak", clipPeak < 1.05)
    }

    // ---------- v1.1.18: Workstream B — burst coalescing ----------

    @Test fun burstGate_leadingThenCoalesceThenTrailingOnce() {
        val gate = SonoraLogic.BurstGate()
        assertEquals(SonoraLogic.BurstGate.Decision.DISPATCH_NOW, gate.onIntent(0))
        gate.onDispatched(0)
        // Intents inside the window coalesce into one pending burst.
        assertEquals(SonoraLogic.BurstGate.Decision.COALESCE, gate.onIntent(50))
        assertEquals(SonoraLogic.BurstGate.Decision.COALESCE, gate.onIntent(120))
        assertTrue(gate.pending)
        assertEquals(2, gate.burstIntents)
        // The trailing edge dispatches exactly once.
        assertTrue(gate.onTrailingDispatch(200))
        assertFalse(gate.onTrailingDispatch(210))
        assertFalse(gate.pending)
        // Long after the last dispatch, an intent leads again.
        assertEquals(SonoraLogic.BurstGate.Decision.DISPATCH_NOW, gate.onIntent(1000))
    }

    @Test fun burstGate_resetClearsPending() {
        val gate = SonoraLogic.BurstGate()
        gate.onIntent(0)
        gate.onDispatched(0)
        gate.onIntent(50)
        assertTrue(gate.pending)
        gate.reset()
        assertFalse(gate.pending)
        assertEquals(0, gate.burstIntents)
        // The window is still measured from the last dispatch, so
        // an immediate intent coalesces (and lands on the trailing
        // edge); after the window, intents lead again.
        assertEquals(SonoraLogic.BurstGate.Decision.COALESCE, gate.onIntent(60))
        gate.onTrailingDispatch(200)
        assertEquals(SonoraLogic.BurstGate.Decision.DISPATCH_NOW, gate.onIntent(1000))
    }

    @Test fun burstLandingIndex_clampWrapAndNoOps() {
        // Plain clamp without repeat-all.
        assertEquals(7, SonoraLogic.burstLandingIndex(5, 10, 8, wrap = false))
        assertEquals(0, SonoraLogic.burstLandingIndex(2, -5, 8, wrap = false))
        // Wrap with repeat-all.
        assertEquals(1, SonoraLogic.burstLandingIndex(6, 3, 8, wrap = true))
        assertEquals(7, SonoraLogic.burstLandingIndex(1, -2, 8, wrap = true))
        // No-ops: zero steps, empty queue, landing == base.
        assertEquals(-1, SonoraLogic.burstLandingIndex(3, 0, 8, wrap = false))
        assertEquals(-1, SonoraLogic.burstLandingIndex(0, 3, 0, wrap = false))
        assertEquals(-1, SonoraLogic.burstLandingIndex(0, 8, 8, wrap = true))
        assertEquals(-1, SonoraLogic.burstLandingIndex(7, 1, 8, wrap = false))
    }

    @Test fun watchdogVerdict_commandsFlowing_standsDown() {
        // The verdict inputs that RECOVER on the plain rules:
        // buffering at the WRONG index with play intent.
        val base = SonoraLogic.watchdogVerdict(
            connected = true, playbackState = 2, mediaItemCount = 16,
            currentIndex = 3, expectedIndex = 5, playWhenReady = true,
        )
        assertEquals(SonoraLogic.WatchdogVerdict.RECOVER, base)
        // …but a transition since the tap means playback is alive.
        assertEquals(
            SonoraLogic.WatchdogVerdict.OK,
            SonoraLogic.watchdogVerdict(
                connected = true, playbackState = 2, mediaItemCount = 16,
                currentIndex = 3, expectedIndex = 5, playWhenReady = true,
                transitionsSinceArm = 1,
            ),
        )
        // …and a fresh user command inside the quiet window too.
        assertEquals(
            SonoraLogic.WatchdogVerdict.OK,
            SonoraLogic.watchdogVerdict(
                connected = true, playbackState = 2, mediaItemCount = 16,
                currentIndex = 3, expectedIndex = 5, playWhenReady = true,
                msSinceLastCommand = 400L,
            ),
        )
        // A command long past the quiet window does NOT stand down.
        assertEquals(
            SonoraLogic.WatchdogVerdict.RECOVER,
            SonoraLogic.watchdogVerdict(
                connected = true, playbackState = 2, mediaItemCount = 16,
                currentIndex = 3, expectedIndex = 5, playWhenReady = true,
                msSinceLastCommand = 10_000L,
            ),
        )
    }

    // ---------- v1.1.18: Name Badge (Workstream C) ----------

    @Test fun badgeDisplayText_caseModes() {
        assertEquals("Sai Teja", SonoraLogic.badgeDisplayText("Sai Teja", SonoraLogic.BADGE_CASE_ASIS))
        assertEquals("SAI TEJA", SonoraLogic.badgeDisplayText("Sai Teja", SonoraLogic.BADGE_CASE_UPPER))
        assertEquals("sai teja", SonoraLogic.badgeDisplayText("Sai Teja", SonoraLogic.BADGE_CASE_LOWER))
        assertEquals("Sai Teja", SonoraLogic.badgeDisplayText("sAI tEJA", SonoraLogic.BADGE_CASE_CAPITALIZE))
        assertEquals("Sai Teja", SonoraLogic.badgeDisplayText("Sai Teja", "bogus"))
    }

    @Test fun badgeHasGapAfter_onlyBetweenLettersOfAWord() {
        val text = "Sai Teja"
        // S a i _ T e j a -> indices 0..7
        assertTrue(SonoraLogic.badgeHasGapAfter(text, 0))
        assertTrue(SonoraLogic.badgeHasGapAfter(text, 1))
        assertFalse(SonoraLogic.badgeHasGapAfter(text, 2)) // before the space
        assertFalse(SonoraLogic.badgeHasGapAfter(text, 3)) // the space itself
        assertTrue(SonoraLogic.badgeHasGapAfter(text, 4))
        assertTrue(SonoraLogic.badgeHasGapAfter(text, 5))
        assertTrue(SonoraLogic.badgeHasGapAfter(text, 6))
        assertFalse(SonoraLogic.badgeHasGapAfter(text, 7)) // last letter: never
        assertFalse(SonoraLogic.badgeHasGapAfter(text, 8)) // out of range
    }

    @Test fun badgePalettes_sevenEntriesAndReverse() {
        for (key in listOf(
            SonoraLogic.BADGE_PALETTE_CLASSIC, SonoraLogic.BADGE_PALETTE_NEON,
            SonoraLogic.BADGE_PALETTE_PASTEL, SonoraLogic.BADGE_PALETTE_FIRE,
            SonoraLogic.BADGE_PALETTE_OCEAN,
        )) {
            for (dark in listOf(true, false)) {
                assertEquals("$key dark=$dark", 7, SonoraLogic.badgeRainbowPalette(key, dark).size)
            }
        }
        // Reverse: with 7 letters, letter 0 takes palette slot 6.
        val cfg = SonoraLogic.BadgeConfig.DEFAULT.copy(
            rainbowPalette = SonoraLogic.BADGE_PALETTE_NEON, rainbowReverse = true,
        )
        val neon = SonoraLogic.badgeRainbowPalette(SonoraLogic.BADGE_PALETTE_NEON, true)
        assertEquals(neon[6], SonoraLogic.badgeLetterArgb(cfg, 0, 7, 0L, dark = true))
        assertEquals(neon[0], SonoraLogic.badgeLetterArgb(cfg, 6, 7, 0L, dark = true))
        // Classic without reverse is the shipped M2 path (unchanged).
        val classic = SonoraLogic.BadgeConfig.DEFAULT
        assertEquals(
            SonoraLogic.BADGE_RAINBOW_DARK[3],
            SonoraLogic.badgeLetterArgb(classic, 3, 7, 0L, dark = true),
        )
    }

    @Test fun badgeGradientT_endpointsAndMidpoint() {
        assertEquals(0f, SonoraLogic.badgeGradientT(0, 5), 1e-6f)
        assertEquals(1f, SonoraLogic.badgeGradientT(4, 5), 1e-6f)
        assertEquals(0.5f, SonoraLogic.badgeGradientT(2, 5), 1e-6f)
        assertEquals(0f, SonoraLogic.badgeGradientT(0, 1), 1e-6f)
    }

    @Test fun badgeBounce_onlyInBounceMode_andHops() {
        // Non-bounce modes never hop.
        assertEquals(
            0f,
            SonoraLogic.badgeLetterBounce(SonoraLogic.BADGE_ANIM_BREATHE, 1.2f, 0),
            1e-6f,
        )
        // Letter 0's hop peaks when the phase is 0 (sin² peak at π/2
        // of the staggered cycle): find a phase with a real hop.
        var maxHop = 0f
        var p = 0f
        while (p < 6.3f) {
            maxHop = maxOf(maxHop, SonoraLogic.badgeLetterBounce(SonoraLogic.BADGE_ANIM_BOUNCE, p, 0))
            p += 0.05f
        }
        assertTrue("bounce must reach a hop peak: $maxHop", maxHop > 0.9f)
        // And it returns to rest within the cycle.
        assertEquals(
            0f,
            SonoraLogic.badgeLetterBounce(SonoraLogic.BADGE_ANIM_BOUNCE, 0f, 0),
            1e-6f,
        )
    }

    @Test fun badgeShimmer_sweepPeaksAndFades() {
        // Phase is radians: at phase = π the sweep centre sits at
        // the middle letter; a letter under the centre gets a
        // strong boost, the edges much less.
        val count = 7
        val boosts = (0 until count).map {
            SonoraLogic.badgeShimmerBoost(Math.PI.toFloat(), it, count)
        }
        assertTrue("some letter is lit: $boosts", boosts.max() > 0.5f)
        assertTrue("edges are dimmer than the centre", boosts[0] < boosts.max())
        assertTrue("the middle letter is the lit one", boosts[3] == boosts.max())
        // Before the sweep starts nothing is boosted.
        assertTrue(
            (0 until count).all { SonoraLogic.badgeShimmerBoost(0f, it, count) < 0.35f },
        )
        // Shimmer brightens toward white.
        val boosted = SonoraLogic.badgeShimmerArgb(0xFF000000L, 1f)
        assertTrue(boosted != 0xFF000000L)
    }

    @Test fun badgeNewDefaults_matchShippedM2Look() {
        val d = SonoraLogic.BadgeConfig.DEFAULT
        assertEquals(SonoraLogic.BADGE_CASE_ASIS, d.caseMode)
        assertEquals(SonoraLogic.BADGE_PALETTE_CLASSIC, d.rainbowPalette)
        assertFalse(d.rainbowReverse)
        assertEquals(SonoraLogic.BADGE_GRAD_HORIZONTAL, d.gradDirection)
        assertFalse(d.outlineEnabled)
        assertFalse(d.shadowEnabled)
        assertEquals(SonoraLogic.BADGE_ALIGN_CENTRE, d.homeAlign)
        assertFalse(d.underline)
        assertEquals(1.0f, d.opacity)
    }

    // ---------- v1.1.18: suggestion languages (Workstream D) ----------

    @Test fun suggestionLanguages_lockedOrderAndDefault() {
        assertEquals(
            listOf("Telugu", "Hindi", "Tamil", "English", "Malayalam", "Kannada", "Punjabi"),
            SonoraLogic.SUGGESTION_LANGUAGES.map { it.label },
        )
        assertEquals("telugu", SonoraLogic.DEFAULT_SUGGESTION_LANGUAGE.key)
        assertEquals("Hindi", SonoraLogic.suggestionLanguage("hindi").label)
        // Unknown / missing keys fall back to Telugu.
        assertEquals("telugu", SonoraLogic.suggestionLanguage("bogus").key)
        assertEquals("telugu", SonoraLogic.suggestionLanguage(null).key)
        assertEquals("telugu", SonoraLogic.suggestionLanguage("").key)
    }

    @Test fun languageQuery_teluguOutputByteIdentical() {
        val telugu = SonoraLogic.DEFAULT_SUGGESTION_LANGUAGE
        val templates = SonoraLogic.MOODS.map { it.query } +
            SonoraLogic.PLAYLIST_CATEGORIES.map { it.query } +
            SonoraLogic.TRENDING_QUERIES + SonoraLogic.PLAYLIST_QUERIES
        for (q in templates) {
            assertEquals("Telugu must not change: $q", q, SonoraLogic.languageQuery(q, telugu))
        }
        assertEquals(
            SonoraLogic.TELUGU_PLAYLIST_QUERY,
            SonoraLogic.archivePlaylistQuery(telugu),
        )
        assertEquals(SonoraLogic.PLAYLIST_QUERIES, SonoraLogic.playlistQueriesFor(telugu))
        assertEquals(SonoraLogic.TRENDING_QUERIES, SonoraLogic.trendingQueriesFor(telugu))
    }

    @Test fun languageQuery_swapsOnlyTheLeadingTerm() {
        val hindi = SonoraLogic.suggestionLanguage("hindi")
        val tamil = SonoraLogic.suggestionLanguage("tamil")
        assertEquals(
            "hindi party songs",
            SonoraLogic.languageQuery("telugu party songs", hindi),
        )
        assertEquals("tamil", SonoraLogic.languageQuery("telugu", tamil))
        assertEquals(
            "hindi shiva devotional songs",
            SonoraLogic.languageQuery("telugu shiva devotional songs", hindi),
        )
        // Slot-less templates pass through unchanged.
        assertEquals(
            "tollywood hits",
            SonoraLogic.languageQuery("tollywood hits", hindi),
        )
    }

    @Test fun languageTemplating_everyLanguageProducesItsOwnSet() {
        for (lang in SonoraLogic.SUGGESTION_LANGUAGES) {
            // Trending: same count, every query carries the term.
            val trending = SonoraLogic.trendingQueriesFor(lang)
            assertEquals(SonoraLogic.TRENDING_QUERIES.size, trending.size)
            assertTrue(
                "${lang.label} trending: $trending",
                trending.all { it == lang.queryTerm || it.startsWith("${lang.queryTerm} ") },
            )
            // Moods + categories re-templated.
            for (mood in SonoraLogic.MOODS) {
                assertTrue(
                    SonoraLogic.languageQuery(mood.query, lang)
                        .startsWith("${lang.queryTerm} "),
                )
            }
            for (cat in SonoraLogic.PLAYLIST_CATEGORIES) {
                assertTrue(
                    SonoraLogic.languageQuery(cat.query, lang)
                        .startsWith("${lang.queryTerm} "),
                )
            }
            // Archive query carries the term.
            assertTrue(
                SonoraLogic.archivePlaylistQuery(lang)
                    .contains("title:(${lang.queryTerm})"),
            )
        }
        // Non-Telugu broad sets drop the Tollywood phrasing and
        // shrink by exactly one; nothing Telugu leaks through.
        val hindi = SonoraLogic.suggestionLanguage("hindi")
        val hindiPlaylists = SonoraLogic.playlistQueriesFor(hindi)
        assertEquals(SonoraLogic.PLAYLIST_QUERIES.size - 1, hindiPlaylists.size)
        assertFalse(hindiPlaylists.any { it.contains("tollywood") })
        assertFalse(hindiPlaylists.any { it.contains("telugu") })
        assertFalse(
            SonoraLogic.trendingQueriesFor(hindi).any { it.contains("telugu") },
        )
    }

    @Test fun homeFeedStamp_includesLanguageAndToken() {
        val sig = "true|false|true|false|true"
        val a = SonoraLogic.homeFeedStamp(sig, "telugu", 0)
        assertEquals(a, SonoraLogic.homeFeedStamp(sig, "telugu", 0))
        // A language switch changes the stamp (forces a refetch)…
        assertTrue(a != SonoraLogic.homeFeedStamp(sig, "hindi", 0))
        // …and so does a pull-to-refresh token bump.
        assertTrue(a != SonoraLogic.homeFeedStamp(sig, "telugu", 1))
        // A source-signature change too.
        assertTrue(a != SonoraLogic.homeFeedStamp("false|false", "telugu", 0))
        // v1.1.32: a new day changes the stamp (rotation refetch).
        assertTrue(
            SonoraLogic.homeFeedStamp(sig, "telugu", 0, epochDay = 100) !=
                SonoraLogic.homeFeedStamp(sig, "telugu", 0, epochDay = 101),
        )
    }

    // ---------- v1.1.32: trending rotation ----------

    @Test fun rotateTrending_sameSeedSameOrder_newDayNewOrder() {
        val songs = (1..50).map { "s$it" }
        val day1 = SonoraLogic.trendingRotationSeed(epochDay = 20_000, refreshCount = 0)
        val day2 = SonoraLogic.trendingRotationSeed(epochDay = 20_001, refreshCount = 0)
        val a = SonoraLogic.rotateTrending(songs, day1, emptySet()) { it }
        val b = SonoraLogic.rotateTrending(songs, day1, emptySet()) { it }
        val c = SonoraLogic.rotateTrending(songs, day2, emptySet()) { it }
        assertEquals(a, b)
        assertTrue(a != c)
        // Pull-refresh also changes the order.
        val refreshed = SonoraLogic.rotateTrending(
            songs,
            SonoraLogic.trendingRotationSeed(epochDay = 20_000, refreshCount = 1),
            emptySet(),
        ) { it }
        assertTrue(a != refreshed)
        // Nothing lost or duplicated.
        assertEquals(songs.toSet(), a.toSet())
        assertEquals(songs.size, a.size)
    }

    @Test fun rotateTrending_recentSongsDemotedNotRemoved() {
        val songs = (1..30).map { "s$it" }
        val recent = setOf("s1", "s2", "s3")
        val out = SonoraLogic.rotateTrending(songs, 42L, recent) { it }
        assertEquals(songs.toSet(), out.toSet())
        assertTrue(out.takeLast(3).toSet() == recent)
    }

    @Test fun trendingQueriesFor_rotationAndLiveYears() {
        val telugu = SonoraLogic.suggestionLanguage("telugu")
        val base = SonoraLogic.trendingQueriesFor(telugu, rotation = 0, currentYear = 2027)
        assertTrue(base.any { it.contains("2027") })
        assertTrue(base.none { it.contains("2026") && !it.contains("2027") } ||
            base.any { it.contains("2026") })
        val rotated = SonoraLogic.trendingQueriesFor(telugu, rotation = 3, currentYear = 2027)
        assertEquals(base.toSet(), rotated.toSet())
        assertTrue(base != rotated)
        assertEquals(base[3], rotated[0])
    }

    // ---------- v1.1.33: strong trending dedupe + new-song bias ----------

    @Test fun dedupeTrending_sameTitleDifferentArtist_keepsFirstOnly() {
        val a = track(id = "k1", title = "Kevvu Keka", artist = "Mamta Sharma")
        val b = track(id = "k2", title = "Kevvu Keka (From \"Gabbar Singh\")", artist = "Devi Sri Prasad")
        val c = track(id = "k3", title = "Kissik (From \"Pushpa 2\")", artist = "Sublahshini")
        val out = SonoraLogic.dedupeTrending(listOf(a, b, c))
        assertEquals(listOf("k1", "k3"), out.map { it.id })
    }

    @Test fun dedupeTrending_featAndCaseVariants_merge() {
        val a = track(id = "f1", title = "Song One feat. Someone", artist = "A")
        val b = track(id = "f2", title = "SONG ONE", artist = "B")
        assertEquals(1, SonoraLogic.dedupeTrending(listOf(a, b)).size)
    }

    @Test fun preferNewSongs_oldDemotedBelowNewAndUnknown() {
        val old = track(id = "old", title = "Old").copy(releaseYear = 2012)
        val unknown = track(id = "unk", title = "Unknown")
        val fresh = track(id = "new", title = "New").copy(releaseYear = 2026)
        val out = SonoraLogic.preferNewSongs(listOf(old, unknown, fresh), currentYear = 2026)
        assertEquals(listOf("new", "unk", "old"), out.map { it.id })
    }

    @Test fun cleanTrending_noDuplicates_newFirst_recentLast() {
        val dupA = track(id = "d1", title = "Kevvu Keka", artist = "Mamta Sharma")
            .copy(releaseYear = 2012)
        val dupB = track(id = "d2", title = "Kevvu Keka", artist = "Devi Sri Prasad")
            .copy(releaseYear = 2012)
        val fresh = (1..10).map {
            track(id = "n$it", title = "Fresh $it").copy(releaseYear = 2026)
        }
        val out = SonoraLogic.cleanTrending(
            listOf(dupA, dupB) + fresh, seed = 7L,
            recentIds = setOf("n1"), currentYear = 2026,
        )
        assertEquals(out.size, out.map { SonoraLogic.trendingTitleKey(it.title) }.toSet().size)
        assertTrue(out.first().releaseYear >= 2024)
        assertEquals("n1", out.last().id)
    }

    @Test fun trendingQueriesFor_oldQueriesNeverLeadCarousel() {
        val telugu = SonoraLogic.suggestionLanguage("telugu")
        for (rotation in 0..15) {
            val q = SonoraLogic.trendingQueriesFor(telugu, rotation, currentYear = 2026)
            val carousel = q.take(4).joinToString(" ")
            assertTrue(!carousel.contains("folk"))
            assertTrue(!carousel.contains("classical"))
            assertTrue(!carousel.contains("item songs"))
        }
    }

    // ---------- v1.1.18: Search-play queue (Workstream F) ----------

    @Test fun searchPlayQueue_emptyTrending_isNullFallbackSignal() {
        val tapped = track(id = "t1", title = "Song One", artist = "Artist A")
        assertNull(SonoraLogic.searchPlayQueue(tapped, emptyList()))
    }

    @Test fun searchPlayQueue_tappedLeadsTrendingFollowsInOrder() {
        val tapped = track(id = "t1", title = "Song One", artist = "Artist A")
        val a = track(id = "x1", title = "Hit One", artist = "Artist B")
        val b = track(id = "x2", title = "Hit Two", artist = "Artist C")
        val queue = SonoraLogic.searchPlayQueue(tapped, listOf(a, b))!!
        assertEquals(listOf("t1", "x1", "x2"), queue.map { it.id })
    }

    @Test fun searchPlayQueue_tappedRemovedFromTrendingByIdAndContent() {
        val tapped = track(id = "t1", title = "Song One", artist = "Artist A")
        val sameId = track(id = "t1", title = "Song One", artist = "Artist A")
        // A twin: different id, same song (title + artist).
        val twin = track(id = "x9", title = "Song One", artist = "Artist A")
        val other = track(id = "x1", title = "Hit One", artist = "Artist B")
        val queue = SonoraLogic.searchPlayQueue(tapped, listOf(sameId, twin, other))!!
        assertEquals(listOf("t1", "x1"), queue.map { it.id })
        // The tapped instance itself leads (not the trending copy).
        assertTrue(queue.first() === tapped)
    }

    @Test fun searchPlayQueue_trendingInternalDupesCollapsed() {
        val tapped = track(id = "t1", title = "Song One", artist = "Artist A")
        val a = track(id = "x1", title = "Hit One", artist = "Artist B")
        val aTwin = track(id = "x2", title = "Hit One", artist = "Artist B")
        val queue = SonoraLogic.searchPlayQueue(tapped, listOf(a, aTwin))!!
        assertEquals(2, queue.size)
        assertEquals("t1", queue.first().id)
    }

    // ---------- v1.1.34: Search -> Trending loop ----------

    @Test fun searchLoop_nextAfterTapped_isTrendingFirst() {
        val tapped = track(id = "t1", title = "Searched Song", artist = "A")
        val trending = listOf(
            track(id = "h1", title = "Hit One", artist = "B"),
            track(id = "h2", title = "Hit Two", artist = "C"),
            track(id = "h3", title = "Hit Three", artist = "D"),
        )
        val queue = SonoraLogic.searchPlayQueue(tapped, trending)!!
        assertEquals(listOf("t1", "h1", "h2", "h3"), queue.map { it.id })
        // Next from tapped (index 0) jumps to trending[0] (index 1).
        assertEquals(1, SonoraLogic.loopNextIndex(0, queue.size, loopStart = 1))
        // Wrap at trending end -> first trending, never tapped again.
        assertEquals(1, SonoraLogic.loopNextIndex(3, queue.size, loopStart = 1))
        // Previous from first trending returns to tapped song.
        assertEquals(0, SonoraLogic.loopPreviousIndex(1, queue.size))
        // Previous from tapped wraps to last trending.
        assertEquals(3, SonoraLogic.loopPreviousIndex(0, queue.size))
    }

    @Test fun trendingLoop_displayedOrderAndWrap() {
        // Queue = trending list exactly as displayed, tapped index kept.
        assertEquals(3, SonoraLogic.loopNextIndex(2, 5, loopStart = 0))
        assertEquals(0, SonoraLogic.loopNextIndex(4, 5, loopStart = 0))
        assertEquals(4, SonoraLogic.loopPreviousIndex(0, 5))
        assertEquals(0, SonoraLogic.loopPreviousIndex(1, 5))
        assertEquals(-1, SonoraLogic.loopNextIndex(0, 0))
        assertEquals(-1, SonoraLogic.loopPreviousIndex(0, 1))
    }

    @Test fun loop_upcomingOrderIncludesWrap() {
        assertEquals(
            listOf(4, 0, 1),
            SonoraLogic.upcomingLoopIndices(3, 5, loopStart = 0, count = 3),
        )
        // Search loop: upcoming from last trending wraps to first trending.
        assertEquals(
            listOf(1, 2, 3),
            SonoraLogic.upcomingLoopIndices(4, 5, loopStart = 1, count = 3),
        )
    }

    @Test fun loop_manualQueuePriorityThenLoopResumes() {
        // Queue [cur, ctx1, ctx2]; Play next inserts into manual block.
        val insertAt = SonoraLogic.manualInsertIndex(
            currentIndex = 0, manualBlockEnd = -1, queueSize = 3,
        )
        assertEquals(1, insertAt)
        // After manual song (now index 1 of 4), next is context resume.
        assertEquals(2, SonoraLogic.loopNextIndex(1, 4, loopStart = 0))
        // Second Play next keeps tap order after first manual song.
        assertEquals(
            2,
            SonoraLogic.manualInsertIndex(
                currentIndex = 0, manualBlockEnd = 2, queueSize = 4,
            ),
        )
    }

    @Test fun loop_effectiveWrapAndRepeat() {
        assertTrue(SonoraLogic.effectiveWrap(0, loopContext = true))
        assertTrue(SonoraLogic.effectiveWrap(2, loopContext = false))
        assertFalse(SonoraLogic.effectiveWrap(0, loopContext = false))
        assertFalse(SonoraLogic.effectiveWrap(1, loopContext = true))
        assertEquals(2, SonoraLogic.effectiveRepeatMode(0, loopContext = true))
        assertEquals(1, SonoraLogic.effectiveRepeatMode(1, loopContext = true))
        assertEquals(0, SonoraLogic.effectiveRepeatMode(0, loopContext = false))
    }

    // ---------- v1.1.34: Movies ----------

    private fun movie(
        key: String, name: String, year: Int, songs: Int = 5,
    ) = com.sonora.audio.data.AlbumInfo(
        key = key, name = name, artist = "Composer",
        trackCount = songs, sourceType = SourceTypes.SAAVN, year = year,
    )

    @Test fun movies_dedupeAndYearTimeline_unknownLast() {
        val out = SonoraLogic.cleanMovies(
            listOf(
                movie("m1", "Old Film", 2023),
                movie("m2", "New Film", 2026),
                movie("m3", "New Film (Telugu)", 2026),
                movie("m4", "Mystery Film", 0),
                movie("m5", "Last Year Film", 2025),
            ),
        )
        assertEquals(listOf("m2", "m5", "m1", "m4"), out.map { it.key })
    }

    @Test fun movies_groupByYear_newestFirst() {
        val groups = SonoraLogic.groupMoviesByYear(
            listOf(
                movie("a", "Film A", 2025),
                movie("b", "Film B", 2026),
                movie("c", "Film C", 2026),
                movie("d", "Film D", 0),
            ),
        )
        assertEquals(listOf(2026, 2025, 0), groups.map { it.first })
        assertEquals(2, groups[0].second.size)
    }

    @Test fun movies_queriesAndFilter() {
        val telugu = SonoraLogic.suggestionLanguage("telugu")
        val q = SonoraLogic.movieQueriesFor(telugu, currentYear = 2026)
        assertTrue(q.first().contains("latest"))
        assertTrue(q.any { it.contains("2026") })
        assertTrue(q.any { it.contains("private") })
        val list = listOf(movie("a", "Alpha", 2026), movie("b", "Beta", 2026))
        assertEquals(listOf("a"), SonoraLogic.filterMovies(list, "alp").map { it.key })
        assertEquals(2, SonoraLogic.filterMovies(list, "").size)
    }

    @Test fun movieQueue_songOrderPreserved() {
        val songs = listOf(
            track(id = "s1", title = "One"), track(id = "s2", title = "Two"),
            track(id = "s3", title = "Three"),
        )
        // Movie tap queues songs in album order, loops last -> first.
        assertEquals(1, SonoraLogic.loopNextIndex(0, songs.size, loopStart = 0))
        assertEquals(0, SonoraLogic.loopNextIndex(2, songs.size, loopStart = 0))
    }

    // ---------- v1.1.34: trending freshness / chart ----------

    @Test fun freshTrending_oldYearDropped_notDemoted() {
        val old = track(id = "old", title = "Old Hit").copy(releaseYear = 2019)
        val edge = track(id = "edge", title = "Edge Hit").copy(releaseYear = 2024)
        val fresh = track(id = "new", title = "New Hit").copy(releaseYear = 2026)
        val out = SonoraLogic.freshTrending(
            listOf(old, edge, fresh), currentYear = 2026, fromChart = false,
        )
        assertEquals(listOf("edge", "new"), out.map { it.id })
    }

    @Test fun freshTrending_chartOrderPreserved_unknownCapped() {
        val dated = (1..6).map {
            track(id = "d$it", title = "Dated $it").copy(releaseYear = 2026)
        }
        val unknown = (1..6).map { track(id = "u$it", title = "Unknown $it") }
        val mixed = listOf(unknown[0], dated[0], unknown[1], dated[1]) +
            dated.drop(2) + unknown.drop(2)
        val out = SonoraLogic.freshTrending(mixed, currentYear = 2026, fromChart = true)
        // Cap: 6 dated -> at most 2 unknown kept, order preserved.
        assertEquals(8, out.size)
        assertEquals(listOf("u1", "d1", "u2", "d2"), out.take(4).map { it.id })
        // Fallback (non-chart): unknown dropped entirely.
        val fallback = SonoraLogic.freshTrending(
            mixed, currentYear = 2026, fromChart = false,
        )
        assertEquals(6, fallback.size)
        assertTrue(fallback.all { it.releaseYear > 0 })
    }

    @Test fun chartPlaylistName_recognised_oldRejected() {
        assertTrue(SonoraLogic.isChartPlaylistName("Telugu Top 50"))
        assertTrue(SonoraLogic.isChartPlaylistName("Weekly Top Songs Telugu"))
        assertTrue(SonoraLogic.isChartPlaylistName("Telugu Chartbusters"))
        assertFalse(SonoraLogic.isChartPlaylistName("Old Telugu Evergreen Hits"))
        assertFalse(SonoraLogic.isChartPlaylistName("Telugu 90s Classics"))
        assertFalse(SonoraLogic.isChartPlaylistName("Love Songs"))
    }

    @Test fun trendingQueries_noOldQueriesAtAll() {
        val telugu = SonoraLogic.suggestionLanguage("telugu")
        for (rotation in 0..15) {
            val all = SonoraLogic.trendingQueriesFor(
                telugu, rotation, currentYear = 2026,
            ).joinToString(" ")
            assertFalse(all.contains("folk"))
            assertFalse(all.contains("classical"))
            assertFalse(all.contains("item songs"))
            assertFalse(all.contains("remix"))
            assertFalse(all.contains("2024"))
        }
    }

    // ---------- v1.1.34: crossfade ----------

    @Test fun crossfade_fadeOutAndInCurve() {
        // Halfway through fade-out window.
        assertEquals(
            0.5f,
            SonoraLogic.crossfadeVolume(
                remainingMs = 2_000, positionMs = 100_000, fadeMs = 4_000,
                repeatOne = false, hasNext = true, manualSkip = false,
            ),
            0.001f,
        )
        // Halfway through fade-in window.
        assertEquals(
            0.5f,
            SonoraLogic.crossfadeVolume(
                remainingMs = 100_000, positionMs = 2_000, fadeMs = 4_000,
                repeatOne = false, hasNext = true, manualSkip = false,
            ),
            0.001f,
        )
        // Middle of song: full volume.
        assertEquals(
            1f,
            SonoraLogic.crossfadeVolume(
                remainingMs = 100_000, positionMs = 100_000, fadeMs = 4_000,
                repeatOne = false, hasNext = true, manualSkip = false,
            ),
            0.001f,
        )
    }

    @Test fun crossfade_skipConditions() {
        // Manual skip: immediate full volume.
        assertEquals(
            1f,
            SonoraLogic.crossfadeVolume(100_000, 100, 4_000, false, true, true),
            0.001f,
        )
        // Repeat-one: no fade.
        assertEquals(
            1f,
            SonoraLogic.crossfadeVolume(1_000, 100_000, 4_000, true, true, false),
            0.001f,
        )
        // Off: no fade.
        assertEquals(
            1f,
            SonoraLogic.crossfadeVolume(1_000, 100, 0, false, true, false),
            0.001f,
        )
        // Active only with a next song / loop / shuffle.
        assertTrue(SonoraLogic.crossfadeActive(4, 0, 5, 4, loopContext = true, shuffle = false))
        assertFalse(SonoraLogic.crossfadeActive(4, 0, 5, 4, loopContext = false, shuffle = false))
        assertFalse(SonoraLogic.crossfadeActive(4, 1, 5, 0, loopContext = true, shuffle = false))
        assertFalse(SonoraLogic.crossfadeActive(0, 0, 5, 0, loopContext = true, shuffle = false))
    }

    // ---------- v1.1.35: Movies & Private Songs + crossfade proper ----------

    @Test fun movies_oneSongKept_zeroDropped_privateKept() {
        val out = SonoraLogic.cleanMovies(
            listOf(
                movie("a", "Euphoria", 2026, songs = 4),
                movie("b", "Veera Veera (From \"O.M: Operation Mole - Telugu\")", 2026, songs = 1),
                movie("c", "Empty Folder", 2026, songs = 0),
                movie("d", "My Private Single", 2026, songs = 1),
                movie("e", "Prema Kavithalu - 2026 Valentines Day Special", 2026, songs = 20),
                movie("f", "2026 - Tollywood - The Valentine Special", 2026, songs = 10),
            ),
        )
        assertEquals(listOf("a", "b", "d"), out.map { it.key })
        assertEquals(1, out[1].trackCount)
    }

    @Test fun movies_queriesCoverPrivate() {
        val q = SonoraLogic.movieQueriesFor(
            SonoraLogic.suggestionLanguage("telugu"), currentYear = 2026,
        ).joinToString(" ")
        assertTrue(q.contains("private"))
        assertTrue(q.contains("independent"))
        assertTrue(q.contains("movie"))
    }

    @Test fun mapper_saavnSongCountFields() {
        val searchObj = org.json.JSONObject(
            """{"id":"1","name":"Euphoria","year":2026}""",
        )
        assertEquals(0, DtoMappers.saavnSongCount(searchObj))
        assertEquals(4, DtoMappers.saavnSongCount(
            org.json.JSONObject("""{"songs":[{},{},{},{}]}""")))
        assertEquals(7, DtoMappers.saavnSongCount(
            org.json.JSONObject("""{"songCount":7}""")))
        assertEquals(3, DtoMappers.saavnSongCount(
            org.json.JSONObject("""{"song_count":"3"}""")))
    }

    @Test fun crossfadeProper_easeShortSongArmed() {
        // Ease endpoints + midpoint.
        assertEquals(0f, SonoraLogic.crossfadeEase(0f), 0.001f)
        assertEquals(0.5f, SonoraLogic.crossfadeEase(0.5f), 0.001f)
        assertEquals(1f, SonoraLogic.crossfadeEase(1f), 0.001f)
        // Short song scales fade to half duration.
        assertEquals(3_000L, SonoraLogic.crossfadeEffectiveMs(6_000, 6_000))
        assertEquals(6_000L, SonoraLogic.crossfadeEffectiveMs(6_000, 240_000))
        // Fade-out near end -> near zero; fade-in armed only.
        val outVol = SonoraLogic.crossfadeVolume(
            remainingMs = 100, positionMs = 239_900, fadeMs = 6_000,
            repeatOne = false, hasNext = true, manualSkip = false,
            durationMs = 240_000, fadeInArmed = false,
        )
        assertTrue(outVol < 0.05f)
        val inVol = SonoraLogic.crossfadeVolume(
            remainingMs = 239_900, positionMs = 100, fadeMs = 6_000,
            repeatOne = false, hasNext = true, manualSkip = false,
            durationMs = 240_000, fadeInArmed = true,
        )
        assertTrue(inVol < 0.05f)
        // Not armed (manual start / seek): full volume at start.
        assertEquals(1f, SonoraLogic.crossfadeVolume(
            remainingMs = 239_900, positionMs = 100, fadeMs = 6_000,
            repeatOne = false, hasNext = true, manualSkip = false,
            durationMs = 240_000, fadeInArmed = false,
        ), 0.001f)
        // Halfway fade-in = half volume (ease midpoint).
        assertEquals(0.5f, SonoraLogic.crossfadeVolume(
            remainingMs = 237_000, positionMs = 3_000, fadeMs = 6_000,
            repeatOne = false, hasNext = true, manualSkip = false,
            durationMs = 240_000, fadeInArmed = true,
        ), 0.001f)
    }

    // ---------- v1.1.34: fingerprint dedupe ----------

    @Test fun fingerprint_sameSongDiffPicTitleSuffixArtistOrder_one() {
        val a = track(
            id = "a", title = "Neeli Neeli Aakasam (From \"30 Rojullo\")",
            artist = "Sid Sriram, Sunitha", durationMs = 240_000,
        ).copy(artworkUri = "https://img/1.jpg", releaseYear = 2026)
        val b = track(
            id = "b", title = "Neeli Neeli Aakasam",
            artist = "Sunitha, Sid Sriram", durationMs = 241_500,
        ).copy(artworkUri = "https://img/2.jpg", releaseYear = 2026)
        assertTrue(SonoraLogic.isSameSongFingerprint(a, b))
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    @Test fun fingerprint_featVariant_one() {
        val a = track(
            id = "a", title = "Song One feat. Someone",
            artist = "Artist A", durationMs = 200_000,
        )
        val b = track(
            id = "b", title = "Song One",
            artist = "Artist A", durationMs = 201_000,
        )
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    @Test fun fingerprint_sameTitleDiffDurationAndArtist_bothKept() {
        val a = track(
            id = "a", title = "Prema Katha",
            artist = "Artist A", durationMs = 200_000,
        )
        val b = track(
            id = "b", title = "Prema Katha",
            artist = "Artist Z", durationMs = 260_000,
        )
        assertFalse(SonoraLogic.isSameSongFingerprint(a, b))
        assertEquals(2, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    @Test fun fingerprint_remixDiffDuration_keptSeparate() {
        val a = track(
            id = "a", title = "Song One",
            artist = "Artist A", durationMs = 200_000,
        )
        val remix = track(
            id = "r", title = "Song One (Remix)",
            artist = "Artist A", durationMs = 230_000,
        )
        assertEquals(2, SonoraLogic.dedupeSongs(listOf(a, remix)).size)
    }

    @Test fun fingerprint_bestCopySelection() {
        val poor = track(
            id = "poor", title = "Hit Song", artist = "A",
            durationMs = 200_000, bitrate = 96,
        ).copy(releaseYear = 2025)
        val best = track(
            id = "best", title = "Hit Song (From \"Movie\")", artist = "A",
            durationMs = 200_500, bitrate = 320,
        ).copy(artworkUri = "https://img/x.jpg", releaseYear = 2026)
        val out = SonoraLogic.dedupeSongs(listOf(poor, best))
        assertEquals(1, out.size)
        assertEquals("best", out[0].id)
    }

    @Test fun fingerprint_slightTitleDifference_artistOverlap_one() {
        val a = track(
            id = "a", title = "Ra Ra Reddy Nenu Ready",
            artist = "Artist A", durationMs = 210_000,
        )
        val b = track(
            id = "b", title = "Ra Ra Reddy Nenu Ready Song",
            artist = "Artist A, Artist B", durationMs = 211_000,
        )
        assertEquals(1, SonoraLogic.dedupeSongs(listOf(a, b)).size)
    }

    // ---------- v1.1.36: song-first Movies grouping ----------

    private fun movieSong(
        id: String, title: String, album: String, year: Int = 2026,
        durationMs: Long = 200_000, artist: String = "Artist A",
    ) = track(id = id, title = title, album = album, artist = artist,
        durationMs = durationMs).copy(releaseYear = year)

    @Test fun movieClassify_fromTitle_albumName_private() {
        assertEquals("Peddi", SonoraLogic.classifySongMovie(
            movieSong("1", "Chikiri Chikiri (From \"Peddi\")", "Chikiri Chikiri")))
        assertEquals("Ranabaali", SonoraLogic.classifySongMovie(
            movieSong("2", "Endhayya Saami", "Ranabaali - Telugu")))
        assertEquals(null, SonoraLogic.classifySongMovie(
            movieSong("3", "Basinga Balaalu", "Basinga Balaalu")))
        assertEquals(SonoraLogic.COMPILATION, SonoraLogic.classifySongMovie(
            movieSong("4", "Some Hit", "Trending Telugu Vibes")))
    }

    @Test fun movieGroup_variantMerging_fingerprintDedupe() {
        val groups = SonoraLogic.groupMovieSongs(
            listOf(
                movieSong("1", "Song One (From \"Ranabaali\")", "Song One"),
                movieSong("2", "Song Two", "Ranabaali - Telugu"),
                movieSong("3", "Song Three", "Ranabaali (Telugu)"),
                movieSong("4", "Chikiri Chikiri (From \"Peddi\")", "x", durationMs = 210_000),
                movieSong("5", "Chikiri Chikiri (From \"Peddi - Telugu\")", "y", durationMs = 211_000),
                movieSong("6", "Chikiri Chikiri", "Peddi (Original Motion Picture Soundtrack)", durationMs = 210_500),
            ), "Telugu",
        )
        val movies = groups.filter { !it.card.isPrivate }
        assertEquals(listOf("Ranabaali", "Peddi"), movies.map { it.card.name })
        assertEquals(3, movies[0].card.trackCount)
        // 3 variants of same song inside Peddi = 1.
        assertEquals(1, movies[1].card.trackCount)
        assertTrue(movies.all { it.card.trackCount >= 1 })
    }

    @Test fun movieGroup_privateSeparated_junkFiltered() {
        val groups = SonoraLogic.groupMovieSongs(
            listOf(
                movieSong("1", "Basinga Balaalu", "Basinga Balaalu"),
                movieSong("2", "Nannaku (Trending Version)", "Nannaku (Trending Version)"),
                movieSong("3", "Hit (From \"Dacoit\")", "Hit"),
                movieSong("4", "Kottu (Version 1 Trending Dj Song 2024)", "Kottu", year = 2024),
            ), "Telugu",
        )
        assertEquals(listOf("Dacoit"), groups.filter { !it.card.isPrivate }.map { it.card.name })
        val priv = groups.filter { it.card.isPrivate }
        assertEquals(listOf("Basinga Balaalu"), priv.map { it.card.name })
        assertEquals(1, priv[0].card.trackCount)
    }

    @Test fun movieGroup_oldMovieYearSection_notNewReleases() {
        val groups = SonoraLogic.groupMovieSongs(
            listOf(
                movieSong("1", "New Hit (From \"Peddi\")", "x", year = 2026),
                movieSong("2", "Old Hit (From \"Chirutha\")", "y", year = 2007),
                movieSong("3", "Mid Hit (From \"RX 100\")", "z", year = 2018),
            ), "Telugu",
        )
        val byYear = SonoraLogic.groupMoviesByYear(groups.map { it.card })
        assertEquals(listOf(2026, 2018, 2007), byYear.map { it.first })
        assertEquals("Peddi", byYear[0].second[0].name)
    }

    @Test fun movieGroup_compilationPosterYearSeed_notInherited() {
        // v1.1.41 screenshot bug: compilation album songs carry
        // (From "Peddi") titles; poster/year/seed must come from
        // the real Peddi album track, not the compilation.
        val comp = movieSong(
            "1", "Chikiri Chikiri (From \"Peddi\")",
            "Prema Kavithalu 2026 Valentines Day Special", year = 2026,
        ).copy(artworkUri = "https://img/prema.jpg",
            albumKey = "saavn_album_comp")
        val real = movieSong(
            "2", "Mass Song (From \"Peddi\")", "Peddi", year = 2026,
            durationMs = 220_000,
        ).copy(artworkUri = "https://img/peddi.jpg",
            albumKey = "saavn_album_peddi")
        val old = movieSong(
            "3", "Fear Song (From \"Devara Part 1\")",
            "Prema Kavithalu 2026 Valentines Day Special", year = 2026,
            durationMs = 230_000,
        ).copy(artworkUri = "https://img/prema.jpg",
            albumKey = "saavn_album_comp")
        val groups = SonoraLogic.groupMovieSongs(
            listOf(comp, real, old), "Telugu",
        ).filter { !it.card.isPrivate }
        val peddi = groups.first { it.card.name == "Peddi" }
        assertEquals("https://img/peddi.jpg", peddi.card.artworkUri)
        assertEquals("saavn_album_peddi", peddi.card.seedAlbumKey)
        // Compilation-only movie: no poster, no seed, year unknown
        // (never the compilation's 2026).
        val devara = groups.first { it.card.name == "Devara Part 1" }
        assertEquals(null, devara.card.artworkUri)
        assertEquals("", devara.card.seedAlbumKey)
        assertEquals(0, devara.card.year)
    }

    @Test fun movieGroup_sharedPosterAcrossMovies_stripped() {
        fun s(id: String, movie: String) = movieSong(
            id, "Hit $id (From \"$movie\")", "Some Album $id",
            durationMs = 200_000L + id.toLong() * 10_000,
        ).copy(artworkUri = "https://img/shared.jpg")
        val groups = SonoraLogic.groupMovieSongs(
            listOf(s("1", "Alpha"), s("2", "Beta"), s("3", "Gamma")),
            "Telugu",
        ).filter { !it.card.isPrivate }
        assertEquals(3, groups.size)
        assertTrue(groups.all { it.card.artworkUri == null })
    }

    @Test fun movieCount_cardEqualsDetailMergedList() {
        // Card grouped 1 song; album detail holds 3 (one variant
        // duplicate, one other-movie song). Merged detail = 3 and
        // the card count is set to that same size.
        val grouped = listOf(
            movieSong("1", "Song A (From \"Peddi\")", "Peddi"),
        )
        val detail = listOf(
            movieSong("1b", "Song A (From \"Peddi\")", "Peddi",
                durationMs = 200_500),
            movieSong("2", "Song B (From \"Peddi\")", "Peddi",
                durationMs = 220_000),
            movieSong("3", "Song C", "Peddi", durationMs = 240_000),
            movieSong("4", "Other (From \"Dacoit\")", "Dacoit",
                durationMs = 260_000),
        )
        val merged = SonoraLogic.mergeMovieDetail(grouped, detail, "Peddi")
        assertEquals(3, merged.size)
        assertTrue(merged.none { it.title.contains("Dacoit") })
    }

    @Test fun movieNormalize_entitiesAndSuffixes() {
        assertEquals("The Paradise", SonoraLogic.normalizeMovieName("The Paradise (Telugu)"))
        assertEquals("Peddi", SonoraLogic.normalizeMovieName("Peddi - Telugu"))
        assertEquals("Tom & Jerry", SonoraLogic.normalizeMovieName("Tom &amp; Jerry"))
        assertEquals(
            SonoraLogic.movieNameKey("Ranabaali"),
            SonoraLogic.movieNameKey("Ranabaali - Telugu"),
        )
    }

    @Test fun effectivePlayerRepeatMode_singleModeNeverPushesRepeatAll() {
        // In single-item mode (crossfade ON / gapless OFF), pushing REPEAT_MODE_ALL (2)
        // makes ExoPlayer loop the single item forever instead of emitting STATE_ENDED.
        assertEquals(0, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 0, loopContext = true, singleMode = true))
        assertEquals(0, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 2, loopContext = true, singleMode = true))
        assertEquals(0, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 2, loopContext = false, singleMode = true))
        // REPEAT_MODE_ONE (1) still repeats the single track.
        assertEquals(1, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 1, loopContext = true, singleMode = true))
        // In multi-item (gapless) mode, loopContext pushes REPEAT_MODE_ALL (2) as before.
        assertEquals(2, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 0, loopContext = true, singleMode = false))
        assertEquals(0, SonoraLogic.effectivePlayerRepeatMode(repeatMode = 0, loopContext = false, singleMode = false))
    }

    @Test fun hearingIsoOffsets_exactInterpolatedAndClamped() {
        assertEquals(10.5f, DspLogic.hearingIsoOffsetDb(125), 1e-4f)
        assertEquals(0.0f, DspLogic.hearingIsoOffsetDb(1000), 1e-4f)
        assertEquals(-2.5f, DspLogic.hearingIsoOffsetDb(4000), 1e-4f)
        assertEquals(4.5f, DspLogic.hearingIsoOffsetDb(8000), 1e-4f)
        // Clamped outside test band range.
        assertEquals(10.5f, DspLogic.hearingIsoOffsetDb(60), 1e-4f)
        assertEquals(4.5f, DspLogic.hearingIsoOffsetDb(16000), 1e-4f)
        // Log-midpoint between 125 Hz (10.5) and 250 Hz (5.5) sits near geometric mean (~177 Hz -> ~8.0 dB).
        assertEquals(8.0f, DspLogic.hearingIsoOffsetDb(177), 0.1f)
        // Calibrated digital level respects [-55, 0] dB safety floor/ceiling.
        assertEquals(0.0f, DspLogic.hearingIsoCalibratedLevelDb(125, -10f), 1e-4f)
        assertEquals(-49.5f, DspLogic.hearingIsoCalibratedLevelDb(125, -60f), 1e-4f)
        assertEquals(-52.5f, DspLogic.hearingIsoCalibratedLevelDb(4000, -50f), 1e-4f)
    }

    @Test fun hearingNextStep_hughsonWestlakeBracketingAndFalsePositiveRecovery() {
        val start = DspLogic.HearingStepState(hlDb = -50f)
        val (up, res1) = DspLogic.hearingNextStep(start, heard = false)
        assertNull(res1)
        assertEquals(-45f, up.hlDb, 1e-4f)
        assertFalse(up.coarseFound)

        // First heard at -20 dB enters 2.5 dB fine probe down to -22.5 dB.
        val (fine, res2) = DspLogic.hearingNextStep(
            DspLogic.HearingStepState(hlDb = -20f), heard = true,
        )
        assertNull(res2)
        assertEquals(-22.5f, fine.hlDb, 1e-4f)
        assertTrue(fine.coarseFound)
        assertFalse(fine.awaitingConfirm)

        // Hearing fine probe resolves threshold at -22.5 dB immediately.
        val (_, resolvedFine) = DspLogic.hearingNextStep(fine, heard = true)
        assertEquals(-22.5f, resolvedFine!!, 1e-4f)

        // Missing fine probe steps back up +2.5 dB for confirmation.
        val (confirm, res3) = DspLogic.hearingNextStep(fine, heard = false)
        assertNull(res3)
        assertEquals(-20f, confirm.hlDb, 1e-4f)
        assertTrue(confirm.awaitingConfirm)

        // Confirming resolves -20 dB; failing confirmation recovers back to coarse at -15 dB.
        val (_, resolvedConfirm) = DspLogic.hearingNextStep(confirm, heard = true)
        assertEquals(-20f, resolvedConfirm!!, 1e-4f)

        val (recovered, res4) = DspLogic.hearingNextStep(confirm, heard = false)
        assertNull(res4)
        assertEquals(-15f, recovered.hlDb, 1e-4f)
        assertFalse(recovered.coarseFound)
        assertFalse(recovered.awaitingConfirm)

        // Ceiling at 0 dB HL terminates cleanly.
        val (_, atMax) = DspLogic.hearingNextStep(
            DspLogic.HearingStepState(hlDb = 0f), heard = false,
        )
        assertEquals(0f, atMax!!, 1e-4f)
    }

    @Test fun hearingCalibratedPulseWav_strictChannelIsolationSilenceGapsAndPeakCap() {
        fun readShortLE(b: ByteArray, off: Int): Int {
            val v = (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
            return if (v >= 32768) v - 65536 else v
        }
        val leftWav = DspLogic.hearingCalibratedPulseWavBytes(1000, ear = 0, hlDb = 0f, pulses = 3, sampleRate = 44100)
        assertEquals("RIFF", String(leftWav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(leftWav, 8, 4, Charsets.US_ASCII))
        val pulseFrames = (44100 * 0.22).toInt()
        val gapFrames = (44100 * 0.12).toInt()
        val expectedFrames = 3 * pulseFrames + 2 * gapFrames
        assertEquals(44 + expectedFrames * 4, leftWav.size)

        var maxLeft = 0
        for (i in 0 until expectedFrames) {
            val off = 44 + i * 4
            val l = readShortLE(leftWav, off)
            val r = readShortLE(leftWav, off + 2)
            assertEquals("Right channel must stay silent for left ear", 0, r)
            val stride = pulseFrames + gapFrames
            if (i % stride >= pulseFrames) {
                assertEquals("Inter-pulse gap must be silent", 0, l)
            }
            maxLeft = maxOf(maxLeft, kotlin.math.abs(l))
        }
        assertTrue(maxLeft > 1000)
        assertTrue(maxLeft <= (DspLogic.HEARING_TONE_MAX_PEAK * 32767.0).toInt() + 1)

        val rightWav = DspLogic.hearingCalibratedPulseWavBytes(1000, ear = 1, hlDb = -10f, pulses = 2, sampleRate = 44100)
        val rightFrames = 2 * pulseFrames + gapFrames
        var maxRight = 0
        for (i in 0 until rightFrames) {
            val off = 44 + i * 4
            val l = readShortLE(rightWav, off)
            val r = readShortLE(rightWav, off + 2)
            assertEquals("Left channel must stay silent for right ear", 0, l)
            maxRight = maxOf(maxRight, kotlin.math.abs(r))
        }
        assertTrue(maxRight > 500)
    }

    @Test fun scaleHearingBands_andCombinedHeadroom_protectMultiLayerPeaks() {
        val raw = floatArrayOf(10f, 8f, 6f, 0f, 4f, 12f, 2f, 0f, 0f, 0f)
        val half = DspLogic.scaleHearingBands(raw, 50)
        assertEquals(5f, half[0], 1e-4f)
        assertEquals(6f, half[5], 1e-4f)
        assertEquals(0f, DspLogic.scaleHearingBands(raw, 0)[0], 1e-4f)
        assertEquals(12f, DspLogic.scaleHearingBands(raw, 200)[5], 1e-4f)

        val eq = FloatArray(10) { if (it == 2) 4f else 0f }
        val hearL = FloatArray(10) { if (it == 5) 9f else 0f }
        val hearR = FloatArray(10) { if (it == 5) 6f else 0f }
        val peak = DspLogic.combinedPeakGainDb(
            eqGainsDb = eq, eqActive = true,
            hearLeftDb = hearL, hearRightDb = hearR, hearingActive = true,
            toneTiltDb = -2f, toneBellDb = 3f, toneActive = true,
        )
        // 4 (eq) + 9 (max hearing) + 2 (|tilt|) + 3 (bell) = 18 dB.
        assertEquals(18.0, peak, 1e-4)

        // When EQ is disabled, manual EQ preamp is ignored, yet Hearing + Tone headroom still protects peaks.
        val total = DspLogic.combinedTotalGainDb(
            preampDb = 5f,
            autoPreamp = true,
            eqGainsDb = eq, eqActive = false,
            hearLeftDb = hearL, hearRightDb = hearR, hearingActive = true,
            toneTiltDb = 0f, toneBellDb = 2f, toneActive = true,
            mode = "off",
            info = ReplayGainInfo(trackGainDb = 6.0),
            rgPreampDb = 3f,
        )
        // -(9 + 2) = -11 dB; mode="off" ignores ReplayGain.
        assertEquals(-11.0, total, 1e-4)
    }

    @Test fun archiveStreamUrl_rejectsTraversalAndEncodesSegments() {
        assertEquals("", SonoraLogic.archiveStreamUrl("../etc", "passwd"))
        assertEquals("", SonoraLogic.archiveStreamUrl("id/slash", "song.flac"))
        assertEquals("", SonoraLogic.archiveStreamUrl("valid_id", "../secret.mp3"))
        assertEquals("", SonoraLogic.archiveStreamUrl("valid_id", "folder/./song.mp3"))
        assertEquals("", SonoraLogic.archiveStreamUrl("", "song.flac"))
        assertEquals(
            "https://archive.org/download/gd77-05-08/disc%201/Scarlet%20Begonias.flac",
            SonoraLogic.archiveStreamUrl("gd77-05-08", "/disc 1/Scarlet Begonias.flac"),
        )
    }

    @Test fun downloadFileName_sanitizesFragmentsDotsAndExtensions() {
        assertEquals(
            "Song Title.flac",
            SonoraLogic.downloadFileName("..Song: Title?..", "https://example.com/a/b.flac?token=1#frag", null),
        )
        assertEquals(
            "Track Name.mp3",
            SonoraLogic.downloadFileName("Track/Name", "https://example.com/stream#part", "audio/mpeg"),
        )
        assertEquals(
            "Sonora song.m4a",
            SonoraLogic.downloadFileName("   ...   ", "https://cdn.test/audio.exe", "audio/mp4"),
        )
    }

    @Test fun backupLogic_clampsNaNInfinityAndOutOfRangeValues() {
        val rawJson = org.json.JSONObject(
            """{"name":"Wild EQ","preampDb":999.0,"bassBoost":500,"virtualizer":-20,"bandGainsDb":["NaN","Infinity",-99.0,25.0,1.5]}""",
        )
        val preset = BackupLogic.eqPresetFromJson(rawJson)!!
        assertEquals("Wild EQ", preset.name)
        assertEquals(DspLogic.MAX_GAIN_DB, preset.preampDb, 1e-4f)
        assertEquals(100, preset.bassBoost)
        assertEquals(0, preset.virtualizer)
        assertEquals(10, preset.bandGainsDb.size)
        assertEquals(0f, preset.bandGainsDb[0], 1e-4f)
        assertEquals(0f, preset.bandGainsDb[1], 1e-4f)
        assertEquals(DspLogic.MIN_GAIN_DB, preset.bandGainsDb[2], 1e-4f)
        assertEquals(DspLogic.MAX_GAIN_DB, preset.bandGainsDb[3], 1e-4f)
        assertEquals(1.5f, preset.bandGainsDb[4], 1e-4f)
    }

    @Test fun dtoMappers_avoidsNullLiteralsAndHonorsDataSaver() {
        val jamendoNulls = org.json.JSONObject()
            .put("id", "99")
            .put("name", org.json.JSONObject.NULL)
            .put("artist_name", org.json.JSONObject.NULL)
            .put("album_name", org.json.JSONObject.NULL)
            .put("duration", 120)
            .put("audio", "https://cdn.jamendo.com/track.mp3")
            .put("image", org.json.JSONObject.NULL)
        val jTrack = DtoMappers.jamendoTrack(jamendoNulls)!!
        assertEquals("Untitled", jTrack.title)
        assertEquals("Jamendo Artist", jTrack.artist)
        assertEquals("Jamendo", jTrack.album)
        assertNull(jTrack.artworkUri)
        assertFalse(jTrack.attribution.orEmpty().contains("null"))

        val saavnJson = org.json.JSONObject()
            .put("id", "abc")
            .put("name", "Melody &amp; Rhythm")
            .put("duration", 200)
            .put(
                "downloadUrl",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("quality", "96kbps").put("url", "https://cdn.test/96.mp4"))
                    .put(org.json.JSONObject().put("quality", "320kbps").put("url", "https://cdn.test/320.mp4")),
            )
        val hq = DtoMappers.saavnTrack(saavnJson, useDataSaver = false)!!
        assertEquals("https://cdn.test/320.mp4", hq.mediaUri)
        assertEquals(320, hq.bitrateKbps)
        assertEquals("Melody & Rhythm", hq.title)

        val saver = DtoMappers.saavnTrack(saavnJson, useDataSaver = true)!!
        assertEquals("https://cdn.test/96.mp4", saver.mediaUri)
        assertEquals(96, saver.bitrateKbps)
    }
}
