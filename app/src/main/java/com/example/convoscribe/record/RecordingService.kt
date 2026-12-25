package com.example.convoscribe.record

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.convoscribe.MainActivity
import com.example.convoscribe.data.AppGraph
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.fallbackTitle
import com.example.convoscribe.pipeline.ProcessingService
import com.example.convoscribe.settings.SettingsRepository
import com.example.convoscribe.transcribe.Agc
import com.example.convoscribe.transcribe.HighPass
import com.example.convoscribe.transcribe.SpeechChain
import com.example.convoscribe.transcribe.NoiseFilter
import com.example.convoscribe.transcribe.NoiseFilterKind
import com.example.convoscribe.transcribe.pcm16
import com.example.convoscribe.transcribe.Pcm
import com.example.convoscribe.transcribe.rmsDbfs
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** What the recorder is doing. The app UI observes [RecordingService.state]. */
sealed interface RecorderState {
    data object Idle : RecorderState

    /** [elapsedMs] is file time: pauses are not counted. */
    data class Recording(
        val conversationId: Long,
        val startedAtMs: Long,
        val elapsedMs: Long,
        val paused: Boolean,
        val bookmarks: Int,
        /** The "transcript + summary" choice; can change until Stop. */
        val wantSummary: Boolean,
    ) : RecorderState

    data class Failed(val message: String) : RecorderState
}

/**
 * Foreground service that records 16 kHz mono 16-bit PCM (little-endian, the
 * format Whisper expects) straight to disk, so long conversations never sit in RAM.
 * Each recording is a row in the conversation database: RECORDING while it runs,
 * QUEUED once stopped.
 */
class RecordingService : Service() {

    companion object {
        const val SAMPLE_RATE = 16_000

        const val ACTION_START = "com.example.convoscribe.action.START"
        const val ACTION_STOP = "com.example.convoscribe.action.STOP"
        const val ACTION_PAUSE = "com.example.convoscribe.action.PAUSE"
        const val ACTION_RESUME = "com.example.convoscribe.action.RESUME"
        const val ACTION_BOOKMARK = "com.example.convoscribe.action.BOOKMARK"
        const val ACTION_SET_WANT_SUMMARY = "com.example.convoscribe.action.SET_WANT_SUMMARY"
        const val EXTRA_WANT_SUMMARY = "want_summary"

        private const val TAG = "ConvoScribe"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val CHUNK_BYTES = 4_000 // 125 ms of 16-bit mono audio
        private const val CHUNK_SAMPLES = CHUNK_BYTES / 2
        private const val STATE_EVERY_CHUNKS = 4 // elapsed time is published every 0.5 s
        private const val VOICE_HOLD_MS = 2_000L
        private const val BYTES_PER_MS = 32L // 16 kHz x 2 bytes

        /**
         * True from an accepted START until the recording is fully finalized. Unlike [state] it is already
         * true while the conversation row is being created, so startup recovery can tell a recording
         * that is just starting from a stale RECORDING row.
         */
        @Volatile var isActive = false
            private set

        private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle)
        val state: StateFlow<RecorderState> = _state.asStateFlow()

        private val _levels = MutableStateFlow(LevelSnapshot())
        val levels: StateFlow<LevelSnapshot> = _levels.asStateFlow()

        private val _lastStopped = MutableStateFlow<Long?>(null)

        /** Id of the conversation just stopped (set after its row is QUEUED); the UI navigates to it. */
        val lastStopped: StateFlow<Long?> = _lastStopped.asStateFlow()

        /** Called by the UI once it has taken over a Failed result or the lastStopped id. */
        fun acknowledge() {
            if (_state.value is RecorderState.Failed) _state.value = RecorderState.Idle
            _lastStopped.value = null
        }

        fun recordingsDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings").apply { mkdirs() }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var worker: Thread? = null

    /** True from an accepted START until the recording is fully finalized. */
    private val active = AtomicBoolean(false)
    @Volatile private var keepRecording = false
    private val micEffects = mutableListOf<android.media.audiofx.AudioEffect>() // kept alive while recording
    @Volatile private var paused = false
    @Volatile private var wantSummary = false
    @Volatile private var conversationId = 0L
    @Volatile private var startedAtMs = 0L
    private val bytesWritten = AtomicLong(0)
    private val bookmarksMs = ArrayList<Long>() // guarded by itself

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording(intent.getBooleanExtra(EXTRA_WANT_SUMMARY, false))
            ACTION_STOP -> {
                if (active.get()) {
                    if (intent.hasExtra(EXTRA_WANT_SUMMARY)) {
                        wantSummary = intent.getBooleanExtra(EXTRA_WANT_SUMMARY, wantSummary)
                    }
                    keepRecording = false // the worker closes the file, finalizes the row, then stops the service
                } else stopSelf()
            }
            ACTION_PAUSE -> setPaused(true)
            ACTION_RESUME -> setPaused(false)
            ACTION_BOOKMARK -> addBookmark()
            ACTION_SET_WANT_SUMMARY -> setWantSummary(intent.getBooleanExtra(EXTRA_WANT_SUMMARY, wantSummary))
            else -> if (!active.get()) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun setPaused(value: Boolean) {
        if (!active.get() || paused == value) return
        paused = value
        if (value) _levels.value = _levels.value.copy(hearingVoices = false)
        publishState()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    /** The toggle on the recording screen: the service holds the value, so a notification Stop uses it too. */
    private fun setWantSummary(value: Boolean) {
        if (!active.get()) return
        wantSummary = value
        publishState()
        // Remembered for the next recording; off the main thread (a disk write).
        scope.launch {
            try {
                SettingsRepository(applicationContext).lastWantSummary = value
            } catch (e: Exception) {
                Log.w(TAG, "Could not remember the summary choice", e)
            }
        }
    }

    private fun addBookmark() {
        if (!active.get()) return
        synchronized(bookmarksMs) { bookmarksMs.add(bytesWritten.get() / BYTES_PER_MS) }
        publishState()
    }

    private fun publishState() {
        val id = conversationId
        if (!active.get() || id == 0L) return
        _state.value = RecorderState.Recording(
            conversationId = id,
            startedAtMs = startedAtMs,
            elapsedMs = bytesWritten.get() / BYTES_PER_MS,
            paused = paused,
            bookmarks = synchronized(bookmarksMs) { bookmarksMs.size },
            wantSummary = wantSummary,
        )
    }

    @SuppressLint("MissingPermission") // checked explicitly below
    private fun startRecording(wantSummaryAtStart: Boolean) {
        if (!active.compareAndSet(false, true)) return // already recording: ignore
        isActive = true

        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
        } catch (e: Exception) {
            fail("Could not start the recorder: ${e.message}", null)
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("Microphone permission is missing.", null)
            return
        }

        keepRecording = true
        paused = false
        wantSummary = wantSummaryAtStart
        conversationId = 0L
        bytesWritten.set(0)
        synchronized(bookmarksMs) { bookmarksMs.clear() }
        _lastStopped.value = null
        _levels.value = LevelSnapshot()

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ConvoScribe:recording")
            .apply { acquire(6 * 60 * 60 * 1000L) } // safety cap: 6 hours

        val now = System.currentTimeMillis()
        // Live noise filter: the saved file is already clean, and its name tells transcription so.
        val settings = SettingsRepository(this)
        val liveFilter = if (runCatching { settings.liveNoiseFilter }.getOrDefault(true))
            NoiseFilter.create(this, SAMPLE_RATE, runCatching { settings.noiseFilterKind }.getOrDefault(NoiseFilterKind.DEFAULT)) else null
        val file = File(
            recordingsDir(this),
            "rec_${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date(now))}" +
                (if (liveFilter != null) NoiseFilter.CLEAN_SUFFIX else ".pcm")
        )

        scope.launch {
            val repo = AppGraph.repo(applicationContext)
            val row = Conversation(
                title = fallbackTitle(now),
                createdAt = now,
                audioPath = file.absolutePath,
                status = Status.RECORDING,
                wantSummary = wantSummaryAtStart,
            )
            val id = try {
                repo.insert(row)
            } catch (e: Exception) {
                Log.e(TAG, "Could not create the conversation row", e)
                fail("Could not save the recording: ${e.message}", null)
                return@launch
            }

            val recorder = openRecorder() ?: run {
                liveFilter?.release()
                fail("Could not open the microphone (is another app using it?).", id)
                return@launch
            }

            conversationId = id
            startedAtMs = now
            publishState()
            worker = Thread({
                // A stalled read would drop audio; the recorder thread gets the audio priority.
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                recordLoop(recorder, file, id, liveFilter)
            }, "recorder").also { it.start() }
        }
    }

    @SuppressLint("MissingPermission") // permission is checked before this is called
    private fun openRecorder(): AudioRecord? {
        val chosen = runCatching { SettingsRepository(this).micMode }.getOrDefault(MicMode.DEFAULT)
        val rawOk = runCatching { MicMode.rawSupported(this) }.getOrDefault(false)
        val twoMics = runCatching { SettingsRepository(this).twoMics }.getOrDefault(false)
        val channelMasks = if (twoMics) intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)
            else intArrayOf(AudioFormat.CHANNEL_IN_MONO)
        for (source in MicMode.sourcesToTry(chosen)) for (channels in channelMasks) {
            // Full precision first, so faint sound isn't rounded away before the boost; 16-bit if refused.
            for (encoding in intArrayOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
                val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channels, encoding)
                if (minBuf <= 0) continue
                val recorder = try {
                    AudioRecord(
                        source, SAMPLE_RATE, channels, encoding,
                        maxOf(minBuf * 4, SAMPLE_RATE * 4)
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Mic source $source (format $encoding) failed", e)
                    continue
                }
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    Log.w(TAG, "Mic source $source (format $encoding) did not start")
                    continue
                }
                Log.i(TAG, "Recording with mic source $source, ${recorder.channelCount} mic(s), format $encoding (chosen ${chosen.id}, unprocessed supported: $rawOk)")
                disablePhoneProcessing(recorder.audioSessionId)
                return recorder
            }
        }
        return null
    }

    /**
     * Some phones attach their own noise suppression and volume control to the mic.
     * Those are tuned for someone talking straight into the phone and wipe out voices
     * across the room, so switch them off; our own chain runs at transcription time.
     */
    private fun disablePhoneProcessing(sessionId: Int) {
        fun off(name: String, block: () -> Unit) =
            try { block() } catch (e: Exception) { Log.w(TAG, "Could not switch off $name", e) }
        if (NoiseSuppressor.isAvailable()) off("noise suppression") { NoiseSuppressor.create(sessionId)?.let { it.enabled = false; micEffects += it } }
        if (AutomaticGainControl.isAvailable()) off("auto gain") { AutomaticGainControl.create(sessionId)?.let { it.enabled = false; micEffects += it } }
        if (AcousticEchoCanceler.isAvailable()) off("echo cancel") { AcousticEchoCanceler.create(sessionId)?.let { it.enabled = false; micEffects += it } }
    }

    /** Runs on the "recorder" thread: reads the mic, writes audio unless paused, feeds the level meter. */
    private fun recordLoop(recorder: AudioRecord, file: File, id: Long, filter: NoiseFilter?) {
        var error: String? = null
        var errorCause: Throwable? = null
        try {
            recorder.startRecording()
            val isFloat = recorder.audioFormat == AudioFormat.ENCODING_PCM_FLOAT
            val ch = recorder.channelCount.coerceAtLeast(1) // 2 with "Use two microphones", where the phone allows
            val raw16 = ByteArray(CHUNK_BYTES * ch)
            val rawF = FloatArray(CHUNK_SAMPLES * ch)
            var outBytes = ByteArray(CHUNK_BYTES * 2)
            // Indicator only: a gentler gain cap than transcription uses, so plain room
            // hiss doesn't light up "Hearing voices".
            val agc = Agc(SAMPLE_RATE, maxGain = 16f)
            val lowCut = HighPass(SAMPLE_RATE, SpeechChain.LOW_CUT_HZ) // rumble must not count as a voice
            val bars = ArrayDeque<Float>()
            var lastVoiceAt = Long.MIN_VALUE
            var chunks = 0
            BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
                while (keepRecording) {
                    val raw: FloatArray
                    if (isFloat) {
                        val n = recorder.read(rawF, 0, rawF.size, AudioRecord.READ_BLOCKING)
                        if (n < 0) { error = "Microphone read error ($n)"; break }
                        if (n == 0 || paused) continue // paused audio is read and thrown away, never written
                        raw = rawF.copyOf(n)
                    } else {
                        val n = recorder.read(raw16, 0, raw16.size)
                        if (n < 0) { error = "Microphone read error ($n)"; break }
                        if (n == 0 || paused) continue
                        val f = FloatArray(n / 2)
                        raw = f.copyOf(Pcm.toFloats(raw16, n, f))
                    }
                    // What is saved, drawn and checked for voices: the filtered sound when the live filter is on.
                    val mono = if (ch == 1) raw else monoMix(raw, ch)
                    val chunk = filter?.process(mono) ?: mono
                    if (outBytes.size < chunk.size * 2) outBytes = ByteArray(chunk.size * 2)
                    val written = pcm16(chunk, outBytes) // saved without gain
                    out.write(outBytes, 0, written)
                    bytesWritten.addAndGet(written.toLong())

                    bars.addLast(levelToBar(rmsDbfs(chunk)))
                    while (bars.size > LEVEL_BARS) bars.removeFirst()
                    val nowMs = SystemClock.elapsedRealtime()
                    if (isVoiceLike(rmsDbfs(agc.process(lowCut.process(chunk))))) lastVoiceAt = nowMs
                    _levels.value = LevelSnapshot(
                        bars.toList(),
                        lastVoiceAt != Long.MIN_VALUE && nowMs - lastVoiceAt <= VOICE_HOLD_MS,
                    )
                    if (++chunks % STATE_EVERY_CHUNKS == 0) publishState()
                }
                filter?.flush()?.let { tail -> // the last few ms held inside the filter
                    if (outBytes.size < tail.size * 2) outBytes = ByteArray(tail.size * 2)
                    val w = pcm16(tail, outBytes)
                    out.write(outBytes, 0, w)
                    bytesWritten.addAndGet(w.toLong())
                }
            } // the file is flushed and closed here
        } catch (e: Exception) {
            error = "${e.message ?: e.javaClass.simpleName}"
            errorCause = e
        } finally {
            runCatching { recorder.stop() }
            filter?.let { runCatching { it.release() } }
            micEffects.forEach { runCatching { it.release() } }
            micEffects.clear()
            recorder.release()
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
        }
        finalizeRow(id, file, error, errorCause)
    }

    /** Only after the file is closed: write the result to the row, then go Idle. */
    private fun finalizeRow(id: Long, file: File, error: String?, errorCause: Throwable?) {
        val bytes = file.length()
        val marks = synchronized(bookmarksMs) { bookmarksMs.toList() }
        var failure: String? = null
        try {
            runBlocking {
                val repo = AppGraph.repo(applicationContext)
                val row = repo.get(id)
                if (row != null) {
                    val lost = error != null && bytes == 0L
                    if (error != null) Log.w(TAG, "Recording $id ended early: $error ($bytes bytes kept)", errorCause)
                    repo.update(
                        row.copy(
                            durationMs = bytes / BYTES_PER_MS,
                            bookmarksMs = marks,
                            wantSummary = wantSummary,
                            status = if (lost) Status.FAILED else Status.QUEUED,
                            error = if (lost) "Recording failed: $error" else error?.let { "Recording stopped early: $it" },
                        )
                    )
                    if (lost) failure = "Recording failed: $error"
                    // Started while this service is still in the foreground, which Android allows.
                    else ProcessingService.start(applicationContext)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not finalize conversation $id", e)
            failure = "Could not save the recording: ${e.message}"
        }
        if (failure != null) {
            _state.value = RecorderState.Failed(failure!!)
        } else {
            _lastStopped.value = id
            _state.value = RecorderState.Idle
        }
        _levels.value = LevelSnapshot()
        active.set(false)
        isActive = false
        mainHandler.post { shutDown() }
    }

    /** Marks the row FAILED (if one exists), reports the failure and stops the service. */
    private fun fail(message: String, rowId: Long?) {
        if (rowId != null) {
            try {
                runBlocking {
                    val repo = AppGraph.repo(applicationContext)
                    repo.get(rowId)?.let { repo.update(it.copy(status = Status.FAILED, error = message)) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not mark conversation $rowId failed", e)
            }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        _state.value = RecorderState.Failed(message)
        _levels.value = LevelSnapshot()
        active.set(false)
        isActive = false
        mainHandler.post { shutDown() }
    }

    private fun shutDown() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun actionIntent(requestCode: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, RecordingService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val isPaused = paused
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (isPaused) "Paused" else "Recording")
            .setContentText("Tap to open ConvoScribe")
            .setContentIntent(open)
            .addAction(
                0, if (isPaused) "Resume" else "Pause",
                if (isPaused) actionIntent(2, ACTION_RESUME) else actionIntent(3, ACTION_PAUSE)
            )
            .addAction(0, "Stop", actionIntent(1, ACTION_STOP))
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        keepRecording = false // the worker still finalizes the row on its own
        scope.cancel()
        super.onDestroy()
    }
}

/**
 * Two microphones combined: the average of the channels. Sound reaching both mics together
 * (a voice in front of the phone) adds up, while each mic's own hiss partly cancels.
 */
internal fun monoMix(interleaved: FloatArray, channels: Int): FloatArray {
    val frames = interleaved.size / channels
    return FloatArray(frames) { f ->
        var sum = 0f
        for (c in 0 until channels) sum += interleaved[f * channels + c]
        sum / channels
    }
}
