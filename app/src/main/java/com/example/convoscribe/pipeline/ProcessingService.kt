package com.example.convoscribe.pipeline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.convoscribe.MainActivity
import com.example.convoscribe.data.AppGraph
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.ConversationRepository
import com.example.convoscribe.data.Status
import com.example.convoscribe.settings.SettingsRepository
import com.example.convoscribe.summary.SummaryRouter
import com.example.convoscribe.transcribe.OnDeviceEngine
import com.example.convoscribe.transcribe.SpeechModel
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Foreground service that drains the queue, one conversation at a time:
 * QUEUED → TRANSCRIBING → (SUMMARIZING) → DONE, or FAILED with the reason.
 *
 * Only QUEUED rows are picked ([ConversationRepository.nextQueued]), so a row that is
 * still RECORDING is never touched. The row is re-read before each phase and on every
 * progress callback; if it was deleted, its work is abandoned and nothing is written back.
 * Every start command (enqueue, cancel, start) ends with a drain request, and the service
 * stops itself when no command is pending and the queue is empty.
 */
class ProcessingService : Service() {

    companion object {
        private const val ACTION_START = "com.example.convoscribe.action.PROCESS"
        private const val ACTION_ENQUEUE = "com.example.convoscribe.action.ENQUEUE"
        private const val ACTION_CANCEL = "com.example.convoscribe.action.CANCEL_PROCESSING"
        private const val EXTRA_ID = "id"
        private const val EXTRA_JOB = "job"
        private const val EXTRA_MODEL = "model"

        private const val TAG = "ConvoScribe"
        private const val CHANNEL_ID = "processing"
        private const val NOTIFICATION_ID = 2 // RecordingService uses 1
        private const val WAKE_LOCK_CAP_MS = 6 * 60 * 60 * 1000L

        /** True while the service exists in this process (used by startup to spot stale rows). */
        @Volatile var isRunning = false
            private set

        private val _activeModel = MutableStateFlow<SpeechModel?>(null)

        /** The speech model the queue is transcribing with right now (null when idle); Settings won't delete it. */
        val activeModel: StateFlow<SpeechModel?> = _activeModel.asStateFlow()

        private const val TIMEOUT_MESSAGE = "Processing was stopped by Android. Tap Try again."

        /** Wake up and drain the queue (rows already QUEUED). */
        fun start(context: Context) = send(context, Intent(context, ProcessingService::class.java).setAction(ACTION_START))

        /** Puts conversation [id] in the queue for [job] (see [forEnqueue]), then drains. */
        fun enqueue(context: Context, id: Long, job: ProcessingJob, model: SpeechModel? = null) = send(
            context,
            Intent(context, ProcessingService::class.java)
                .setAction(ACTION_ENQUEUE).putExtra(EXTRA_ID, id).putExtra(EXTRA_JOB, job.name)
                .putExtra(EXTRA_MODEL, model?.id),
        )

        /** Stops conversation [id] if it is being processed, or takes it out of the queue. */
        fun cancel(context: Context, id: Long) = send(
            context,
            Intent(context, ProcessingService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
        )

        private fun send(context: Context, intent: Intent) {
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (e: Exception) {
                // E.g. not allowed from the background; the queue is drained on the next app start.
                Log.w(TAG, "Could not start processing", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val repo: ConversationRepository by lazy { AppGraph.repo(applicationContext) }

    /** Guards [draining] and the "pick next / stop" decision against enqueue/cancel writes. */
    private val lock = Mutex()
    @Volatile private var draining = false

    /** Start commands whose handler hasn't finished yet; changed only on the main thread (++) and in handlers (--). */
    private val pending = AtomicInteger(0)

    /** Latest startId seen by onStartCommand (main thread). */
    private var lastStartId = 0

    @Volatile private var currentId = 0L
    @Volatile private var currentJob: Job? = null
    @Volatile private var userCancelled = false

    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Processing", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Every startForegroundService() must be answered with startForeground().
        try {
            // Called directly, not via ServiceCompat: androidx.core 1.16's ServiceCompat drops the
            // mediaProcessing type (API 35+), and Android then refuses a "type none" service.
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, buildNotification(0L, "Preparing…"), foregroundType())
            else startForeground(NOTIFICATION_ID, buildNotification(0L, "Preparing…"))
        } catch (e: Exception) {
            Log.e(TAG, "Could not start processing in the foreground", e)
            if (pending.get() == 0 && !draining) stopSelfResult(startId)
            return START_NOT_STICKY
        }

        pending.incrementAndGet()
        val action = intent?.action
        val id = intent?.getLongExtra(EXTRA_ID, 0L) ?: 0L
        val job = intent?.getStringExtra(EXTRA_JOB)?.let { name -> ProcessingJob.entries.firstOrNull { it.name == name } }
        val model = intent?.getStringExtra(EXTRA_MODEL)?.let { mid -> SpeechModel.entries.firstOrNull { it.id == mid } }
        scope.launch {
            try {
                when (action) {
                    ACTION_ENQUEUE -> if (job != null) handleEnqueue(id, job, model)
                    ACTION_CANCEL -> handleCancel(id)
                }
                requestDrain()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Processing command $action failed", e)
            } finally {
                pending.decrementAndGet()
                mainHandler.post(::maybeStop)
            }
        }
        return START_NOT_STICKY
    }

    private fun foregroundType(): Int = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        else -> 0
    }

    private suspend fun handleEnqueue(id: Long, job: ProcessingJob, model: SpeechModel?) = lock.withLock {
        if (id == currentId) return@withLock // already being processed
        val row = repo.get(id) ?: return@withLock
        forEnqueue(row, job, model)?.let { repo.update(it) }
    }

    private suspend fun handleCancel(id: Long) {
        lock.withLock {
            if (id == currentId) {
                userCancelled = true
                currentJob?.cancel() // settle() writes afterCancel once the job has stopped
                return
            }
            val row = repo.get(id) ?: return
            if (row.status == Status.QUEUED) repo.update(afterCancel(row)) // just take it out of the queue
        }
    }

    private suspend fun requestDrain() = lock.withLock {
        if (draining) return@withLock
        draining = true
        acquireWakeLock() // held exactly while draining is true; both change under [lock]
        scope.launch { drain() }
    }

    private suspend fun drain() {
        try {
            while (true) {
                // Pick the next row and register its job in one step, so a cancel can't slip in between.
                val job = lock.withLock {
                    val n = runCatching { repo.nextQueued() }
                        .onFailure { Log.e(TAG, "Could not read the queue", it) }
                        .getOrNull()
                    if (n == null) {
                        draining = false
                        releaseWakeLock()
                        null
                    } else {
                        currentId = n.id
                        userCancelled = false
                        scope.launch(start = CoroutineStart.LAZY) { processOne(n.id) }.also { currentJob = it }
                    }
                } ?: break
                val id = currentId
                job.start()
                job.join()
                val stuck = lock.withLock {
                    currentJob = null
                    currentId = 0L
                    withContext(NonCancellable) { settle(id) }
                }
                if (stuck) {
                    Log.e(TAG, "Conversation $id is still queued after processing; stopping the queue")
                    lock.withLock { draining = false; releaseWakeLock() }
                    break
                }
            }
        } finally {
            mainHandler.post(::maybeStop) // onDestroy releases the wake lock if the service is torn down mid-drain
        }
    }

    /**
     * After a job: a user cancel is applied here (it also covers a job cancelled before it
     * started). Returns true when the row is somehow still QUEUED, so the loop can't spin on it.
     */
    private suspend fun settle(id: Long): Boolean = try {
        var row = repo.get(id)
        if (userCancelled && row != null &&
            row.status in setOf(Status.QUEUED, Status.TRANSCRIBING, Status.SUMMARIZING)
        ) {
            row = afterCancel(row)
            repo.update(row)
        }
        row?.status == Status.QUEUED
    } catch (e: Exception) {
        Log.e(TAG, "Could not settle conversation $id", e)
        true
    }

    /** Main thread only, so it can't interleave with onStartCommand. */
    private fun maybeStop() {
        // stopSelfResult(lastStartId) refuses to stop while a newer start command is still on its
        // way to onStartCommand, so that command is never lost; it will drain and stop again later.
        if (pending.get() == 0 && !draining && stopSelfResult(lastStartId)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    /** Runs one conversation to DONE/FAILED. Never throws except for cancellation. */
    private suspend fun processOne(id: Long) {
        try {
            var c = repo.get(id) ?: return // deleted meanwhile
            if (c.status != Status.QUEUED) return // changed meanwhile (e.g. cancelled)
            when (nextPhase(c)) {
                Phase.FINISH -> {
                    repo.update(c.copy(status = Status.DONE, progress = 0, error = null))
                    return
                }
                Phase.TRANSCRIBE -> {
                    c = transcribe(c) ?: return
                    if (c.status != Status.SUMMARIZING) return
                }
                Phase.SUMMARIZE -> {
                    c = c.copy(status = Status.SUMMARIZING, progress = 0, error = null)
                    repo.update(c)
                }
            }
            summarize(c)
        } catch (e: CancellationException) {
            throw e // a user cancel is written by settle(); a deletion writes nothing
        } catch (e: Throwable) { // also native-load errors and OOM: the row fails, the queue goes on
            Log.e(TAG, "Processing conversation $id failed", e)
            runCatching { repo.get(id)?.let { repo.update(afterError(it, e)) } }
                .onFailure { Log.e(TAG, "Could not mark conversation $id failed", it) }
        }
    }

    /** Returns the row as written after transcription, or null if it was deleted or had no audio. */
    private suspend fun transcribe(queued: Conversation): Conversation? {
        val audio = File(queued.audioPath).let { if (it.isAbsolute) it else File(filesDir, queued.audioPath) }
        if (audio.length() == 0L) { // missing or empty
            repo.update(noAudio(queued))
            return null
        }
        // The model asked for on this conversation (re-transcribe with another model), else the one in Settings.
        val settings = SettingsRepository(applicationContext)
        val model = modelFor(queued, settings.speechModel)
        // modelUsed is written with the new transcript, so a failed re-transcription keeps the old one.
        repo.update(queued.copy(status = Status.TRANSCRIBING, progress = 0, phaseLabel = null, error = null))
        notify(queued.id, "Preparing…")

        val engine = OnDeviceEngine(
            applicationContext, model, settings.detectorSensitivity, settings.noiseFilterKind, settings.soundOptions,
        ) // downloads the model first if needed
        _activeModel.value = model
        val text = try {
            withProgress(queued.id) { report ->
                engine.transcribe(audio) { msg -> report(msg, transcribePercent(msg)) }
            }
        } finally {
            _activeModel.value = null
        }
        val fresh = repo.get(queued.id) ?: return null
        return afterTranscript(fresh, text, engine.modelUsed).also { repo.update(it) }
    }

    private suspend fun summarize(c: Conversation) {
        notify(c.id, "Summarizing…")
        val transcript = c.transcript.orEmpty()
        // Remote only when a server is configured in Settings; otherwise offline, nothing leaves the phone.
        val router = SummaryRouter(SettingsRepository(applicationContext).remoteEngine())
        val summary = withProgress(c.id) { report ->
            router.summarize(transcript) { msg -> report(msg, null) }
        }
        val fresh = repo.get(c.id) ?: return
        repo.update(afterSummary(fresh, summary))
    }

    /**
     * Runs [block] with a progress reporter. Each report updates the notification and, when it
     * carries a percent, the row's progress (whole-percent changes only). A model-download report
     * ("Downloading speech model N%") is written to the row as its [Conversation.phaseLabel] (again only
     * on whole-percent changes) and cleared by the first report that isn't one. Every report also
     * re-reads the row: if it was deleted, the work is cancelled and nothing more is written.
     */
    private suspend fun <T> withProgress(
        id: Long,
        block: suspend (report: (String, Int?) -> Unit) -> T,
    ): T = coroutineScope {
        val updates = MutableStateFlow<Pair<String, Int?>?>(null)
        val work = this
        val watcher = launch {
            var lastPct = -1
            var lastDownload = -1
            updates.collect { u ->
                val (msg, pct) = u ?: return@collect
                if (repo.get(id) == null) {
                    work.cancel(CancellationException("Conversation $id was deleted"))
                    return@collect
                }
                notify(id, msg)
                val download = downloadPercent(msg)
                if (download != null) {
                    if (download != lastDownload) {
                        lastDownload = download
                        repo.setPhase(id, msg, download)
                    }
                } else if (lastDownload >= 0) {
                    lastDownload = -1
                    repo.setPhase(id, null, 0)
                }
                if (pct != null && pct != lastPct) {
                    lastPct = pct
                    repo.setProgress(id, Status.TRANSCRIBING, pct)
                }
            }
        }
        val result = try {
            block { msg, pct -> updates.value = msg to pct }
        } finally {
            watcher.cancel()
        }
        ensureActive() // deleted during the last step: don't hand back a result
        result
    }

    private fun notify(id: Long, text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(id, text))
        }
    }

    private fun buildNotification(id: Long, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Processing conversation")
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (id != 0L) {
            val cancel = PendingIntent.getService(
                this, 10,
                Intent(this, ProcessingService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "Cancel", cancel)
        }
        return builder.build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ConvoScribe:processing")
            .apply { acquire(WAKE_LOCK_CAP_MS) }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /**
     * Android 15+ limits media-processing/data-sync services to 6 hours a day. Stop at once. The row
     * being worked on is marked FAILED with a clear message (so it doesn't sit in "Transcribing"
     * while the app stays open); "Try again" queues it again. Rows still waiting stay QUEUED and
     * are picked up the next time processing starts.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Processing hit the system time limit; stopping")
        val id = currentId
        scope.cancel()
        if (id != 0L) {
            runCatching {
                // One small row write; the work above is already cancelled.
                runBlocking(Dispatchers.IO) {
                    withContext(NonCancellable) {
                        repo.get(id)
                            ?.takeIf { it.status == Status.TRANSCRIBING || it.status == Status.SUMMARIZING }
                            ?.let { repo.update(failedWith(it, TIMEOUT_MESSAGE)) }
                    }
                }
            }.onFailure { Log.e(TAG, "Could not mark conversation $id as stopped", it) }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }
}
