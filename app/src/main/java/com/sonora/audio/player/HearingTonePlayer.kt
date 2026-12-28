package com.sonora.audio.player

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.sonora.audio.data.DiagLog
import com.sonora.audio.data.DspLogic
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * v1.1.18 / Pro: plays the Adaptive Hearing test beeps.
 *
 * Beeps are generated as stereo WAV bytes (one channel driven, the other digital
 * silence; stepped levels; peak hard-capped) and played through a DEDICATED [MediaPlayer]
 * with MUSIC usage attributes so they reach output through the system mixer without the
 * app DSP chain. WAV synthesis, disk I/O, and [MediaPlayer.prepare] run on a dedicated
 * background worker thread with generation tokens so rapid UI taps never overlap or stall Main.
 */
class HearingTonePlayer(private val cacheDir: File) {

    private val lock = Any()
    private var player: MediaPlayer? = null
    private val beepFile = File(cacheDir, "hearing_beep.wav")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicLong(0L)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sonora-hearing-tone").apply { isDaemon = true }
    }

    /** Plays an uncalibrated single beep (legacy signature); [onDone] runs on Main. */
    fun play(freqHz: Int, ear: Int, levelDb: Float, onDone: () -> Unit) {
        playBytes(freqHz, ear, levelDb, onDone) {
            DspLogic.hearingToneWavBytes(freqHz, ear, levelDb)
        }
    }

    /** Plays an ISO-226 calibrated 3-pulse stimulus burst at [hlDb]; [onDone] runs on Main. */
    fun playCalibrated(freqHz: Int, ear: Int, hlDb: Float, onDone: () -> Unit) {
        playBytes(freqHz, ear, hlDb, onDone) {
            DspLogic.hearingCalibratedPulseWavBytes(freqHz, ear, hlDb)
        }
    }

    private fun playBytes(
        freqHz: Int,
        ear: Int,
        levelDb: Float,
        onDone: () -> Unit,
        generator: () -> ByteArray,
    ) {
        stopPlayerOnly()
        val token = generation.incrementAndGet()
        executor.execute {
            if (generation.get() != token) return@execute
            var mp: MediaPlayer? = null
            try {
                val bytes = generator()
                if (generation.get() != token) return@execute
                beepFile.writeBytes(bytes)
                if (generation.get() != token) return@execute
                mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    setDataSource(beepFile.absolutePath)
                    setOnCompletionListener { finished ->
                        synchronized(lock) {
                            if (player === finished) player = null
                        }
                        runCatching { finished.release() }
                        mainHandler.post(onDone)
                    }
                    setOnErrorListener { failed, _, _ ->
                        synchronized(lock) {
                            if (player === failed) player = null
                        }
                        runCatching { failed.release() }
                        mainHandler.post(onDone)
                        true
                    }
                    prepare()
                }
                val startNow = synchronized(lock) {
                    if (generation.get() != token) {
                        false
                    } else {
                        player?.let { old ->
                            runCatching { if (old.isPlaying) old.stop() }
                            runCatching { old.release() }
                        }
                        player = mp
                        true
                    }
                }
                if (startNow) {
                    mp.start()
                } else {
                    runCatching { mp.release() }
                }
            } catch (t: Throwable) {
                runCatching { mp?.release() }
                if (generation.get() == token) {
                    stopPlayerOnly()
                    DiagLog.log(
                        "hearing",
                        "beep failed (${freqHz}Hz ear=$ear level=$levelDb): " +
                            "${t.javaClass.simpleName}: ${t.message}",
                    )
                    mainHandler.post(onDone)
                }
            }
        }
    }

    private fun stopPlayerOnly() {
        synchronized(lock) {
            player?.let {
                runCatching { if (it.isPlaying) it.stop() }
                runCatching { it.release() }
            }
            player = null
        }
    }

    fun stop() {
        generation.incrementAndGet()
        stopPlayerOnly()
    }

    fun release() {
        stop()
        runCatching { beepFile.delete() }
        runCatching { executor.shutdownNow() }
    }
}
