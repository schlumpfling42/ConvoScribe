package com.example.convoscribe.ui.settings

import android.app.Application
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.ui.platform.LocalContext
import com.example.convoscribe.data.AppGraph
import com.example.convoscribe.pipeline.ProcessingService
import com.example.convoscribe.record.RecordingService
import com.example.convoscribe.settings.SettingsRepository
import com.example.convoscribe.summary.OpenAiCompatEngine
import com.example.convoscribe.transcribe.DownloadState
import com.example.convoscribe.transcribe.ModelDownloads
import com.example.convoscribe.transcribe.ModelManager
import com.example.convoscribe.record.MicMode
import com.example.convoscribe.transcribe.DetectorSensitivity
import com.example.convoscribe.transcribe.NoiseFilterKind
import com.example.convoscribe.transcribe.SpeechModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

data class SettingsUiState(
    val selected: SpeechModel = SpeechModel.DEFAULT,
    val mic: MicMode = MicMode.DEFAULT,
    val detector: DetectorSensitivity = DetectorSensitivity.DEFAULT,
    val liveFilter: Boolean = true,
    val noiseKind: NoiseFilterKind = NoiseFilterKind.DEFAULT,
    val clarity: Boolean = false,
    val echoRemoval: Boolean = false,
    val noiseGate: Boolean = false,
    val twoMics: Boolean = false,
    val rawSupported: Boolean = true,
    val downloaded: Set<SpeechModel> = emptySet(),
    /** Every download the app knows about, also those started by the processing queue. */
    val downloads: Map<SpeechModel, DownloadState> = emptyMap(),
    /** Models that queued/running conversations asked for, or that are being transcribed with right now: not deletable. */
    val inUse: Set<SpeechModel> = emptySet(),
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val status: String = "",
    val testing: Boolean = false,
    val storageBytes: Long = -1L,
    val saved: Boolean = false,
    val loaded: Boolean = false,
)

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepository(app)
    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        // Downloads live in ModelDownloads, not here: leaving this screen doesn't stop them, and one
        // started by the processing queue shows up here too.
        viewModelScope.launch {
            ModelDownloads.state.collect { map ->
                _state.update { it.copy(downloads = map) }
                if (map.values.none { it is DownloadState.Running }) refreshModels()
            }
        }
        viewModelScope.launch {
            val repo = AppGraph.repo(getApplication())
            combine(repo.observeRequestedModels(), ProcessingService.activeModel) { ids, active ->
                buildSet {
                    ids.forEach { id -> SpeechModel.entries.firstOrNull { it.id == id }?.let(::add) }
                    active?.let(::add)
                }
            }.collect { inUse -> _state.update { it.copy(inUse = inUse) } }
        }
        viewModelScope.launch {
            // Prefs reads (the API key goes through the Keystore) stay off the main thread.
            // Each field is read on its own so one failure doesn't blank the others.
            var failure: String? = null
            suspend fun <T> read(fallback: T, block: () -> T): T = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ConvoScribe", "Settings load failed", e)
                failure = failure ?: (e.message ?: e.javaClass.simpleName)
                fallback
            }
            val sel = read(SpeechModel.DEFAULT) { repo.speechModel }
            val mic = read(MicMode.DEFAULT) { repo.micMode }
            val det = read(DetectorSensitivity.DEFAULT) { repo.detectorSensitivity }
            val live = read(true) { repo.liveNoiseFilter }
            val nk = read(NoiseFilterKind.DEFAULT) { repo.noiseFilterKind }
            val cl = read(false) { repo.clarity }
            val ec = read(false) { repo.echoRemoval }
            val gt = read(false) { repo.noiseGate }
            val tm = read(false) { repo.twoMics }
            val rawOk = read(true) { MicMode.rawSupported(getApplication()) }
            val url = read("") { repo.baseUrl }
            val key = read("") { repo.apiKey.orEmpty() }
            val mdl = read("") { repo.model }
            _state.update {
                it.copy(
                    selected = sel, mic = mic, detector = det, liveFilter = live, noiseKind = nk, clarity = cl, echoRemoval = ec, noiseGate = gt, twoMics = tm, rawSupported = rawOk, baseUrl = url, apiKey = key, model = mdl, loaded = true,
                    status = failure?.let { m -> "Couldn't read saved settings: $m" } ?: it.status,
                )
            }
            refreshModels()
            refreshStorage()
        }
    }

    private suspend fun refreshModels() {
        val ctx = getApplication<Application>()
        val ready = withContext(Dispatchers.IO) { SpeechModel.entries.filter { ModelManager.isReady(ctx, it) }.toSet() }
        _state.update { it.copy(downloaded = ready) }
    }

    private suspend fun refreshStorage() {
        val ctx = getApplication<Application>()
        val bytes = withContext(Dispatchers.IO) {
            RecordingService.recordingsDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".pcm") }
                ?.sumOf { it.length() } ?: 0L
        }
        _state.update { it.copy(storageBytes = bytes) }
    }

    fun select(m: SpeechModel) {
        if (!_state.value.loaded) return
        _state.update { it.copy(selected = m) }
        viewModelScope.launch(Dispatchers.IO) { repo.speechModel = m }
    }

    fun selectMic(m: MicMode) {
        if (!_state.value.loaded) return
        _state.update { it.copy(mic = m) }
        viewModelScope.launch(Dispatchers.IO) { repo.micMode = m }
    }

    fun selectNoiseKind(k: NoiseFilterKind) = save({ it.copy(noiseKind = k) }) { repo.noiseFilterKind = k }
    fun setClarity(on: Boolean) = save({ it.copy(clarity = on) }) { repo.clarity = on }
    fun setEchoRemoval(on: Boolean) = save({ it.copy(echoRemoval = on) }) { repo.echoRemoval = on }
    fun setNoiseGate(on: Boolean) = save({ it.copy(noiseGate = on) }) { repo.noiseGate = on }
    fun setTwoMics(on: Boolean) = save({ it.copy(twoMics = on) }) { repo.twoMics = on }

    private fun save(change: (SettingsUiState) -> SettingsUiState, store: () -> Unit) {
        if (!_state.value.loaded) return
        _state.update(change)
        viewModelScope.launch(Dispatchers.IO) { store() }
    }

    fun setLiveFilter(on: Boolean) {
        if (!_state.value.loaded) return
        _state.update { it.copy(liveFilter = on) }
        viewModelScope.launch(Dispatchers.IO) { repo.liveNoiseFilter = on }
    }

    fun selectDetector(d: DetectorSensitivity) {
        if (!_state.value.loaded) return
        _state.update { it.copy(detector = d) }
        viewModelScope.launch(Dispatchers.IO) { repo.detectorSensitivity = d }
    }

    /** No-op when [m] is already downloading (here or in the background). */
    fun download(m: SpeechModel) {
        ModelDownloads.start(getApplication(), m)
    }

    fun delete(m: SpeechModel) {
        val s = _state.value
        if (m == s.selected || s.downloads[m] is DownloadState.Running || m in s.inUse) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { ModelManager.delete(getApplication(), m) }
            refreshModels()
        }
    }

    fun setUrl(v: String) = _state.update { it.copy(baseUrl = v) }
    fun setKey(v: String) = _state.update { it.copy(apiKey = v) }
    fun setModel(v: String) = _state.update { it.copy(model = v) }

    fun test() {
        val s = _state.value
        if (!s.loaded) return
        val url = s.baseUrl.trim().trimEnd('/')
        val model = s.model.trim()
        validate(url, model)?.let { msg -> _state.update { it.copy(status = msg) }; return }
        // Tests what is typed right now, not what was saved before.
        val engine = OpenAiCompatEngine(url, s.apiKey.trim(), model)
        _state.update { it.copy(status = "Testing…", testing = true) }
        viewModelScope.launch {
            val result = engine.testConnection()
            _state.update { it.copy(status = result, testing = false) }
        }
    }

    fun save() {
        val s = _state.value
        if (!s.loaded) return
        val url = s.baseUrl.trim()
        val model = s.model.trim()
        if (url.isNotEmpty() || model.isNotEmpty()) {
            validate(url, model)?.let { msg -> _state.update { it.copy(status = msg) }; return }
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                repo.baseUrl = url
                repo.model = model
                repo.apiKey = s.apiKey
            }
            _state.update { it.copy(saved = true) }
        }
    }

    fun clear() = _state.update {
        if (!it.loaded) it else it.copy(baseUrl = "", apiKey = "", model = "", status = "Cleared. Tap Save to keep summaries fully offline.")
    }

    /** Returns an error message, or null when the input is usable. */
    private fun validate(url: String, model: String): String? = when {
        url.isEmpty() -> "Enter the server's base URL, e.g. https://api.openai.com/v1"
        url.toHttpUrlOrNull() == null -> "That URL isn't valid. It must start with http:// or https://"
        model.isEmpty() -> "Enter a model name, e.g. gpt-4o-mini or llama3.1"
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: SettingsViewModel = viewModel(factory = viewModelFactory { initializer { SettingsViewModel(app) } })
    val s by vm.state.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<SpeechModel?>(null) }
    var showKey by rememberSaveable { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(s.saved) { if (s.saved) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Microphone", style = MaterialTheme.typography.titleMedium)
            Text(
                "Applies to the next recording. If voices or the TV are missing when you play a " +
                    "recording back, try another mode.",
                style = MaterialTheme.typography.bodyMedium,
            )
            MicMode.entries.forEach { m ->
                val unsupported = m == MicMode.RAW && !s.rawSupported
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = s.mic == m, enabled = s.loaded, role = Role.RadioButton, onClick = { vm.selectMic(m) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.mic == m, onClick = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(m.label + if (m == MicMode.DEFAULT) " (recommended)" else "", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (unsupported) m.description + " This phone doesn't list it; the app tries it anyway." else m.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            SwitchRow(
                "Use two microphones",
                "Records from two of the phone's mics and combines them, where the phone allows it. " +
                    "Cuts mic hiss a little.",
                s.twoMics, s.loaded, vm::setTwoMics,
            )

            Spacer(Modifier.height(16.dp))
            Text("Sound filters", style = MaterialTheme.typography.titleMedium)
            Text(
                "Used for transcription and when you play a recording back. Only the noise filter " +
                    "is on by default; the others haven't been tested against real rooms yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Noise filter", style = MaterialTheme.typography.bodyLarge)
            NoiseFilterKind.entries.forEach { k ->
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = s.noiseKind == k, enabled = s.loaded, role = Role.RadioButton, onClick = { vm.selectNoiseKind(k) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.noiseKind == k, onClick = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(k.label + if (k == NoiseFilterKind.DEFAULT) " (recommended)" else "", style = MaterialTheme.typography.bodyLarge)
                        Text(k.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SwitchRow(
                "Filter noise while recording",
                "Runs the noise filter live; the recording is saved filtered. Turn off if it removes " +
                    "sound you want.",
                s.liveFilter, s.loaded && s.noiseKind != NoiseFilterKind.OFF, vm::setLiveFilter,
            )
            SwitchRow(
                "Clarity boost",
                "Sharpens voices by lifting the range where consonants are (around 3 kHz).",
                s.clarity, s.loaded, vm::setClarity,
            )
            SwitchRow(
                "Echo removal",
                "Reduces room echo, which smears the words of distant voices.",
                s.echoRemoval, s.loaded, vm::setEchoRemoval,
            )
            SwitchRow(
                "Noise gate",
                "Turns the gaps between words down. Can also turn down very faint voices.",
                s.noiseGate, s.loaded, vm::setNoiseGate,
            )

            Spacer(Modifier.height(16.dp))
            Text("Speech detector sensitivity", style = MaterialTheme.typography.titleMedium)
            Text(
                "How faint sound can be and still get transcribed. Applies to the next " +
                    "transcription; use \"Transcribe again\" to redo an older recording.",
                style = MaterialTheme.typography.bodyMedium,
            )
            DetectorSensitivity.entries.forEach { d ->
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = s.detector == d, enabled = s.loaded, role = Role.RadioButton, onClick = { vm.selectDetector(d) },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.detector == d, onClick = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(d.label + if (d == DetectorSensitivity.DEFAULT) " (recommended)" else "", style = MaterialTheme.typography.bodyLarge)
                        Text(d.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("Speech model", style = MaterialTheme.typography.titleMedium)
            SpeechModel.entries.forEach { m ->
                val download = s.downloads[m]
                ModelRow(
                    m = m,
                    selected = s.selected == m,
                    downloaded = m in s.downloaded,
                    busyWithThis = download is DownloadState.Running,
                    inUse = m in s.inUse,
                    enabled = s.loaded,
                    onSelect = { vm.select(m) },
                    onDownload = { vm.download(m) },
                    onDelete = { confirmDelete = m },
                )
                if (download is DownloadState.Running) {
                    Text(download.label, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
                if (download is DownloadState.Failed && m !in s.downloaded) {
                    Text(download.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("AI summary server", style = MaterialTheme.typography.titleMedium)
            Text(
                "Optional. Any OpenAI-compatible server works: OpenAI, Ollama, LM Studio, llama.cpp, vLLM, " +
                    "OpenRouter. When set, the transcript text is sent to this server to make the summary. " +
                    "Leave it blank and summaries are made on the phone instead (simpler, but lower quality). " +
                    "Recordings and transcription never leave the phone.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = s.baseUrl, onValueChange = vm::setUrl,
                label = { Text("Base URL") }, placeholder = { Text("https://api.openai.com/v1") },
                supportingText = { Text("Ollama on your PC: http://<PC's IP address>:11434/v1") },
                singleLine = true, enabled = s.loaded, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            OutlinedTextField(
                value = s.apiKey, onValueChange = vm::setKey,
                label = { Text("API key (leave blank for local servers)") },
                singleLine = true, enabled = s.loaded, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showKey) "Hide API key" else "Show API key",
                        )
                    }
                },
            )
            OutlinedTextField(
                value = s.model, onValueChange = vm::setModel,
                label = { Text("Model") }, placeholder = { Text("gpt-4o-mini, llama3.1, …") },
                singleLine = true, enabled = s.loaded, modifier = Modifier.fillMaxWidth(),
            )
            if (s.status.isNotEmpty()) Text(s.status, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = vm::test, enabled = s.loaded && !s.testing) { Text("Test connection") }
                Button(onClick = vm::save, enabled = s.loaded) { Text("Save") }
            }
            TextButton(onClick = vm::clear, enabled = s.loaded, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text("Clear (offline summaries only)")
            }

            Spacer(Modifier.height(8.dp))
            Text("Storage", style = MaterialTheme.typography.titleMedium)
            Text(
                if (s.storageBytes < 0) "Recordings use …"
                else "Recordings use ${String.format(Locale.US, "%.1f", s.storageBytes / 1_048_576.0)} MB",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
        }
    }

    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete the ${m.label} model?") },
            text = { Text("Frees about ${m.approxMb} MB. You can download it again later.") },
            confirmButton = { TextButton(onClick = { vm.delete(m); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ModelRow(
    m: SpeechModel,
    selected: Boolean,
    downloaded: Boolean,
    busyWithThis: Boolean,
    inUse: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val desc = when (m) {
        SpeechModel.PARAKEET -> "~660 MB, most accurate, best for voices across the room (recommended)"
        SpeechModel.BASE -> "~160 MB, smaller download, less accurate"
        SpeechModel.SMALL -> "~375 MB, about 3× slower than Parakeet and less accurate"
    }
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Text(m.label, style = MaterialTheme.typography.bodyLarge)
            Text(desc, style = MaterialTheme.typography.bodySmall)
            Text(
                if (downloaded) "Downloaded" else "Not downloaded",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        when {
            !downloaded -> OutlinedButton(onClick = onDownload, enabled = !busyWithThis) {
                Text(if (busyWithThis) "Downloading…" else "Download")
            }
            // A model that queued or running conversations need can't be deleted from under them.
            !selected -> TextButton(onClick = onDelete, enabled = !inUse) { Text(if (inUse) "In use" else "Delete") }
        }
    }
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange,
        ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
