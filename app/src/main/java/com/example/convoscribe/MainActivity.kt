package com.example.convoscribe

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.convoscribe.pipeline.MainViewModel
import com.example.convoscribe.pipeline.PipelineMode
import com.example.convoscribe.record.RecorderState
import com.example.convoscribe.record.RecordingService
import com.example.convoscribe.settings.SettingsActivity
import com.example.convoscribe.transcribe.Pcm
import com.example.convoscribe.ui.padForSystemBars
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val vm: MainViewModel by viewModels()

    private lateinit var btnRecord: Button
    private lateinit var btnResummarize: Button
    private lateinit var btnShare: Button
    private lateinit var btnCancel: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvResult: TextView
    private lateinit var progress: ProgressBar
    private lateinit var rgMode: RadioGroup

    private var recorderState: RecorderState = RecorderState.Idle
    private var timerJob: Job? = null

    private val askPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) startRecording()
        else tvStatus.text = "ConvoScribe needs the microphone permission to record."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()

        btnRecord = findViewById(R.id.btnRecord)
        btnResummarize = findViewById(R.id.btnResummarize)
        btnShare = findViewById(R.id.btnShare)
        btnCancel = findViewById(R.id.btnCancel)
        tvStatus = findViewById(R.id.tvStatus)
        tvResult = findViewById(R.id.tvResult)
        progress = findViewById(R.id.progress)
        rgMode = findViewById(R.id.rgMode)

        btnRecord.setOnClickListener {
            if (recorderState is RecorderState.Recording) stopRecording() else requestAndStart()
        }
        btnResummarize.setOnClickListener { vm.resummarizeLatest() }
        btnCancel.setOnClickListener { vm.cancel() }
        btnShare.setOnClickListener { share() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { RecordingService.state.collect(::onRecorderState) }
                launch {
                    vm.ui.collect { ui ->
                        if (recorderState !is RecorderState.Recording) tvStatus.text = ui.status
                        tvResult.text = ui.result
                        progress.visibility = if (ui.busy) View.VISIBLE else View.GONE
                        btnCancel.visibility = if (ui.busy) View.VISIBLE else View.GONE
                        refreshButtons()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshButtons()
    }

    private fun onRecorderState(state: RecorderState) {
        recorderState = state
        timerJob?.cancel()
        when (state) {
            is RecorderState.Recording -> {
                btnRecord.text = "Stop and process"
                timerJob = lifecycleScope.launch {
                    while (true) {
                        val secs = (System.currentTimeMillis() - state.startedAtMs) / 1000
                        tvStatus.text = "Recording… ${Pcm.formatTime(secs, 1)}"
                        delay(1000)
                    }
                }
            }
            is RecorderState.Finished -> {
                // The file is closed now, so it is safe to transcribe.
                RecordingService.acknowledge()
                vm.process(state.file, selectedMode())
            }
            is RecorderState.Failed -> {
                RecordingService.acknowledge()
                tvStatus.text = state.message
            }
            RecorderState.Idle -> Unit
        }
        if (state !is RecorderState.Recording) btnRecord.text = "Start recording"
        refreshButtons()
    }

    private fun refreshButtons() {
        val busy = vm.ui.value.busy
        val recording = recorderState is RecorderState.Recording
        btnRecord.isEnabled = !busy
        btnResummarize.isEnabled = !busy && !recording && vm.hasTranscript()
        btnShare.isEnabled = vm.ui.value.result.isNotBlank()
        for (i in 0 until rgMode.childCount) rgMode.getChildAt(i).isEnabled = !busy
        if (busy || recording) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun selectedMode() =
        if (rgMode.checkedRadioButtonId == R.id.rbSummary) PipelineMode.TRANSCRIBE_AND_SUMMARY
        else PipelineMode.TRANSCRIBE_ONLY

    private fun requestAndStart() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isEmpty()) startRecording() else askPermissions.launch(needed.toTypedArray())
    }

    private fun startRecording() {
        ContextCompat.startForegroundService(
            this, Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_START)
        )
    }

    private fun stopRecording() {
        btnRecord.isEnabled = false // re-enabled when the service reports Finished
        startService(Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP))
    }

    private fun share() {
        val text = vm.ui.value.result
        if (text.isBlank()) return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, "Share transcript"))
    }
}
