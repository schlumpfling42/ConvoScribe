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
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.convoscribe.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the recorder is doing. The app UI observes [RecordingService.state]. */
sealed interface RecorderState {
    data object Idle : RecorderState
    data class Recording(val file: File, val startedAtMs: Long) : RecorderState
    /** The file is fully written and closed: safe to transcribe. */
    data class Finished(val file: File) : RecorderState
    data class Failed(val message: String) : RecorderState
}

/**
 * Foreground service that records 16 kHz mono 16-bit PCM (little-endian, the
 * format Whisper expects) straight to disk, so long conversations never sit in RAM.
 */
class RecordingService : Service() {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val ACTION_START = "com.example.convoscribe.action.START"
        const val ACTION_STOP = "com.example.convoscribe.action.STOP"

        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1

        private val _state = MutableStateFlow<RecorderState>(RecorderState.Idle)
        val state: StateFlow<RecorderState> = _state.asStateFlow()

        /** Called by the UI once it has taken over a Finished/Failed result. */
        fun acknowledge() {
            if (_state.value !is RecorderState.Recording) _state.value = RecorderState.Idle
        }

        fun recordingsDir(context: Context): File =
            File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings").apply { mkdirs() }
    }

    @Volatile private var keepRecording = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> keepRecording = false // the worker thread finishes the file, then stops the service
            else -> if (worker?.isAlive != true) stopSelf()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission") // checked explicitly below
    private fun startRecording() {
        if (worker?.isAlive == true) return

        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            )
        } catch (e: Exception) {
            fail("Could not start the recorder: ${e.message}")
            return
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("Microphone permission is missing.")
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            fail("This device can't record 16 kHz mono audio.")
            return
        }

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 4, SAMPLE_RATE * 2)
            )
        } catch (e: Exception) {
            fail("Could not open the microphone: ${e.message}")
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            fail("Could not open the microphone (is another app using it?).")
            return
        }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val file = File(recordingsDir(this), "rec_$stamp.pcm")

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ConvoScribe:recording")
            .apply { acquire(6 * 60 * 60 * 1000L) } // safety cap: 6 hours

        keepRecording = true
        _state.value = RecorderState.Recording(file, System.currentTimeMillis())

        worker = Thread({
            var error: String? = null
            try {
                recorder.startRecording()
                val buf = ByteArray(SAMPLE_RATE) // 0.5 s of 16-bit mono audio
                BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
                    while (keepRecording) {
                        val n = recorder.read(buf, 0, buf.size)
                        when {
                            n > 0 -> out.write(buf, 0, n)
                            n < 0 -> { error = "Microphone read error ($n)"; break }
                        }
                    }
                }
            } catch (e: Exception) {
                error = "Recording failed: ${e.message}"
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = null
            }
            // Only now is the file closed, so the UI may start transcribing it.
            _state.value = error?.let { RecorderState.Failed(it) } ?: RecorderState.Finished(file)
            mainHandler.post {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "recorder").also { it.start() }
    }

    private fun fail(message: String) {
        _state.value = RecorderState.Failed(message)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Recording conversation")
            .setContentText("Tap to open ConvoScribe")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        keepRecording = false
        super.onDestroy()
    }
}
