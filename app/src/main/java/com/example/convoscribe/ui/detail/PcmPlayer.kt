package com.example.convoscribe.ui.detail

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.convoscribe.transcribe.LoudnessBoost
import com.example.convoscribe.transcribe.Pcm
import com.example.convoscribe.transcribe.SoundExtras
import com.example.convoscribe.transcribe.SoundOptions
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Plays the raw recording (16 kHz, mono, 16-bit little-endian PCM) through an [AudioTrack],
 * turned all the way up ([LoudnessBoost]) so faint sound the mic caught is audible.
 *
 * One daemon thread owns the file handle and the AudioTrack: it sleeps until [play] is called,
 * then streams the file in 100 ms chunks (non-blocking writes, so pause/seek/release take effect
 * within about 10 ms) and publishes [positionMs] about ten times a second. All public functions
 * are safe to call from any thread. Call [release] when done; it is idempotent.
 *
 * When the file is missing or empty, [available] is false and nothing is created.
 */
class PcmPlayer(private val file: File, private val sound: SoundOptions = SoundOptions()) {

    private val totalSamples: Long = if (file.isFile) file.length() / 2 else 0L

    /** Length of the recording in milliseconds (from the file itself). */
    val durationMs: Long = totalSamples * 1000L / SAMPLE_RATE

    val available: Boolean = totalSamples > 0

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing

    private val lock = Object()
    private var want = false            // guarded by lock
    private var released = false        // guarded by lock
    private var pendingSeek = -1L       // sample index, guarded by lock
    @Volatile private var dead = false  // the thread hit an error and exited

    init {
        if (available) Thread(::run, "PcmPlayer").apply { isDaemon = true; start() }
    }

    fun play(fromMs: Long) {
        if (!available || dead) return
        synchronized(lock) {
            if (released) return
            val s = msToSample(fromMs)
            pendingSeek = s
            want = true
            _positionMs.value = sampleToMs(s)
            _playing.value = true
            lock.notifyAll()
        }
    }

    fun pause() {
        synchronized(lock) {
            want = false
            _playing.value = false
            lock.notifyAll()
        }
    }

    /** Moves to [ms]; playback continues from there when it was playing. */
    fun seek(ms: Long) {
        if (!available || dead) return
        synchronized(lock) {
            if (released) return
            val s = msToSample(ms)
            pendingSeek = s
            _positionMs.value = sampleToMs(s)
            lock.notifyAll()
        }
    }

    /** Stops the thread and releases the AudioTrack and the file. */
    fun release() {
        synchronized(lock) {
            released = true
            want = false
            _playing.value = false
            lock.notifyAll()
        }
    }

    private fun msToSample(ms: Long): Long = (ms.coerceAtLeast(0L) * SAMPLE_RATE / 1000L).coerceAtMost(totalSamples)

    private fun sampleToMs(s: Long): Long = s * 1000L / SAMPLE_RATE

    private fun takeSeek(): Long = synchronized(lock) { pendingSeek.also { pendingSeek = -1L } }

    private fun peekSeek(): Boolean = synchronized(lock) { pendingSeek >= 0 }

    private fun isWanted(): Boolean = synchronized(lock) { want && !released }

    private fun isReleased(): Boolean = synchronized(lock) { released }

    private fun run() {
        var track: AudioTrack? = null
        var raf: RandomAccessFile? = null
        try {
            val r = RandomAccessFile(file, "r")
            raf = r
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, SAMPLE_RATE)) // at least 0.5 s
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = t

            val buf = ByteArray(CHUNK_BYTES)
            val floats = FloatArray(CHUNK_BYTES / 2)
            var boost = LoudnessBoost(SAMPLE_RATE)
            var extras = SoundExtras(SAMPLE_RATE, sound) // optional filters from Settings
            var bufOff = 0
            var bufLen = 0
            var baseSample = 0L   // file sample that played at head position [headOrigin]
            var headOrigin = 0L
            var atEnd = false

            fun head(): Long = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            fun played(): Long = (head() - headOrigin).coerceAtLeast(0L)
            fun currentSample(): Long = (baseSample + played()).coerceAtMost(totalSamples)

            fun reposition(sample: Long) {
                t.pause()
                t.flush()
                r.seek(sample * 2)
                boost = LoudnessBoost(SAMPLE_RATE) // fresh level estimate at the new spot
                extras = SoundExtras(SAMPLE_RATE, sound)
                bufOff = 0; bufLen = 0
                baseSample = sample
                headOrigin = head() // flush resets the head on most devices; this makes it not matter
                atEnd = false
                _positionMs.value = sampleToMs(sample)
            }

            while (true) {
                synchronized(lock) {
                    while (!released && !want) lock.wait()
                }
                if (isReleased()) break

                val seek = takeSeek()
                when {
                    seek >= 0 -> reposition(seek)
                    atEnd -> reposition(0) // resumed after the end: start over
                }

                t.play()
                var lastPublish = 0L
                while (isWanted()) {
                    val s = takeSeek()
                    if (s >= 0) {
                        reposition(s)
                        t.play()
                        continue
                    }
                    if (bufOff >= bufLen) {
                        val n = r.read(buf, 0, CHUNK_BYTES)
                        if (n < 2) { // end of file: everything is written; stop() plays out what is buffered
                            // A MODE_STREAM track may not have started yet (start threshold = buffer size),
                            // so a short tail would stay silent; stop() starts it and drains it.
                            t.stop()
                            val remainingMs = sampleToMs((totalSamples - baseSample - played()).coerceAtLeast(0L))
                            val deadline = System.nanoTime() + (remainingMs + DRAIN_MARGIN_MS) * 1_000_000L
                            while (isWanted() && !peekSeek() &&
                                baseSample + played() < totalSamples && System.nanoTime() < deadline
                            ) {
                                _positionMs.value = sampleToMs(currentSample())
                                Thread.sleep(20)
                            }
                            if (isWanted() && !peekSeek()) {
                                // Finished: stay at the end, stopped.
                                t.flush() // stopped tracks can be flushed and play()ed again
                                baseSample = totalSamples
                                headOrigin = head()
                                bufOff = 0; bufLen = 0
                                atEnd = true
                                synchronized(lock) {
                                    if (pendingSeek < 0) want = false
                                }
                                _positionMs.value = durationMs
                                _playing.value = isWanted()
                            }
                            continue
                        }
                        bufOff = 0
                        bufLen = n and 1.inv() // whole samples only
                        val count = Pcm.toFloats(buf, bufLen, floats)
                        boost.process(extras.process(floats.copyOf(count)), buf) // same length, boosted in place
                    }
                    val w = t.write(buf, bufOff, bufLen - bufOff, AudioTrack.WRITE_NON_BLOCKING)
                    if (w < 0) throw IllegalStateException("AudioTrack.write failed: $w")
                    bufOff += w
                    if (w == 0) Thread.sleep(10)
                    val now = System.nanoTime()
                    if (now - lastPublish >= PUBLISH_NS) {
                        lastPublish = now
                        _positionMs.value = sampleToMs(currentSample())
                    }
                }

                // Paused (or released): remember exactly where we stopped.
                if (!atEnd) {
                    t.pause()
                    val p = currentSample()
                    if (!isReleased()) reposition(p)
                }
            }
        } catch (e: InterruptedException) {
            // released while sleeping
        } catch (e: Exception) {
            Log.e(TAG, "Playback failed", e)
            dead = true
            synchronized(lock) { want = false }
            _playing.value = false
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            runCatching { raf?.close() }
        }
    }

    private companion object {
        const val TAG = "ConvoScribe"
        const val SAMPLE_RATE = 16_000
        const val CHUNK_BYTES = SAMPLE_RATE / 10 * 2     // 100 ms
        const val PUBLISH_NS = 100_000_000L
        const val DRAIN_MARGIN_MS = 500L
    }
}
