package com.example.convoscribe.ui.detail

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.SummaryData
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.pipeline.NO_SPEECH
import com.example.convoscribe.pipeline.ProcessingJob
import com.example.convoscribe.transcribe.SpeechModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val TAG = "ConvoScribe"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(id: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: DetailViewModel = viewModel(
        key = "detail-$id",
        factory = viewModelFactory { initializer { DetailViewModel(app, id) } },
    )
    val c by vm.conversation.collectAsStateWithLifecycle()
    val gone by vm.gone.collectAsStateWithLifecycle()
    val player by vm.player.collectAsStateWithLifecycle()
    val settingsModel by vm.settingsModel.collectAsStateWithLifecycle()

    // Leave exactly once, whether the row vanished or we deleted it.
    val left = remember { booleanArrayOf(false) }
    val leave: () -> Unit = { if (!left[0]) { left[0] = true; onBack() } }
    LaunchedEffect(gone) { if (gone) leave() }

    // Playback stops when the screen goes away or the app is backgrounded; the ViewModel releases the player.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.pause() }
    DisposableEffect(vm) { onDispose { vm.player.value?.pause() } }

    var menuOpen by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    val conv = c
    val processing = conv != null && conv.status in DetailViewModel.PROCESSING
    val recording = conv?.status == Status.RECORDING
    val hasTranscript = !conv?.transcript.isNullOrBlank()
    val otherModels: List<SpeechModel> = remember(conv?.modelUsed, settingsModel) {
        val used = SpeechModel.entries.firstOrNull { it.id == conv?.modelUsed } ?: settingsModel
        if (used == null) emptyList() else SpeechModel.entries.filter { it != used }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(
                        enabled = conv != null && !recording,
                        onClick = { conv?.let { shareConversation(context, it) } },
                    ) { Icon(Icons.Filled.Share, contentDescription = "Share") }
                    Box {
                        IconButton(enabled = conv != null, onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                onClick = { menuOpen = false; showRename = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Summarize again") },
                                enabled = !processing && !recording && hasTranscript,
                                onClick = { menuOpen = false; vm.enqueue(ProcessingJob.SUMMARIZE) },
                            )
                            otherModels.forEach { other ->
                                DropdownMenuItem(
                                    text = { Text("Transcribe again with ${other.label}") },
                                    enabled = !processing && !recording,
                                    onClick = { menuOpen = false; vm.enqueue(ProcessingJob.RETRANSCRIBE, other) },
                                )
                            }
                            if (!recording) {
                                DropdownMenuItem(
                                    text = { Text("Delete") },
                                    onClick = { menuOpen = false; showDelete = true },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { inner ->
        if (conv == null) {
            Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            Column(Modifier.fillMaxSize().padding(inner)) {
                Header(conv, onRename = { showRename = true })
                Body(conv, vm, player)
            }
        }
    }

    if (showRename && conv != null) {
        RenameDialog(
            initial = conv.title,
            onDismiss = { showRename = false },
            onSave = { vm.rename(it); showRename = false },
        )
    }
    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            title = { Text("Delete conversation?") },
            text = { Text("This deletes the recording, transcript and summary.") },
            confirmButton = {
                TextButton(onClick = { showDelete = false; vm.delete(onDone = leave) }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RenameDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename") },
        text = {
            TextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private val dateFmt: DateTimeFormatter get() = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())

private fun dateLine(c: Conversation): String {
    val date = dateFmt.format(Instant.ofEpochMilli(c.createdAt).atZone(ZoneId.systemDefault()))
    val dur = if (c.durationMs < 60_000) "< 1 min" else "${(c.durationMs + 59_999) / 60_000} min"
    return "$date · $dur"
}

@Composable
private fun Header(c: Conversation, onRename: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            c.title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Rename", onClick = onRename),
        )
        Text(
            dateLine(c),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Body(c: Conversation, vm: DetailViewModel, player: PcmPlayer?) {
    when (c.status) {
        Status.QUEUED, Status.TRANSCRIBING, Status.SUMMARIZING -> ProcessingPanel(c, onCancel = vm::cancelProcessing)
        Status.RECORDING -> Centered("Recording in progress…")
        Status.FAILED -> {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        c.error ?: "Something went wrong",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = vm::tryAgain) { Text("Try again") }
                }
            }
            if (!c.transcript.isNullOrBlank()) Tabs(c, vm, player)
        }
        Status.DONE -> Tabs(c, vm, player)
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ProcessingPanel(c: Conversation, onCancel: () -> Unit) {
    val status = when (c.status) {
        Status.QUEUED -> "Waiting…"
        Status.TRANSCRIBING ->
            if (c.phaseLabel != null) c.phaseLabel
            else if (c.pendingRetranscribe) "Transcribing again… ${c.progress.coerceIn(0, 100)}%"
            else "Transcribing ${c.progress.coerceIn(0, 100)}%"
        else -> "Summarizing…"
    }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(status, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))
        if (c.status == Status.TRANSCRIBING) {
            LinearProgressIndicator(progress = { c.progress.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun Tabs(c: Conversation, vm: DetailViewModel, player: PcmPlayer?) {
    var picked by rememberSaveable { mutableIntStateOf(-1) }
    val tab = if (picked >= 0) picked else if (c.summaryJson != null || c.transcript.isNullOrBlank()) 0 else 1
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { picked = 0 }, text = { Text("Summary") })
            Tab(selected = tab == 1, onClick = { picked = 1 }, text = { Text("Transcript") })
        }
        if (tab == 0) SummaryTab(c, vm) else TranscriptTab(c, player)
    }
}

@Composable
private fun SummaryTab(c: Conversation, vm: DetailViewModel) {
    val data: SummaryData? = remember(c.summaryJson) { c.summaryJson?.let(::summaryDataFromJson) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (data == null) {
            val hasTranscript = !c.transcript.isNullOrBlank()
            if (c.summarySource == NO_SPEECH || !hasTranscript) {
                Text(c.summarySource ?: "No transcript yet", style = MaterialTheme.typography.bodyLarge)
            } else {
                Text(
                    "This conversation has a transcript only.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { vm.enqueue(ProcessingJob.SUMMARIZE) }) { Text("Summarize") }
            }
            return@Column
        }
        if (data.summary.isNotBlank()) Text(data.summary, style = MaterialTheme.typography.bodyLarge)
        if (data.actionItems.isNotEmpty()) {
            SectionLabel("ACTION ITEMS")
            data.actionItems.forEachIndexed { i, item ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.toggleActionItem(i) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = item.done, onCheckedChange = { vm.toggleActionItem(i) })
                    Text(item.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                }
            }
        }
        if (data.keyPoints.isNotEmpty()) {
            SectionLabel("KEY POINTS")
            data.keyPoints.forEach { p ->
                Row(Modifier.padding(vertical = 2.dp)) {
                    Text("•  ", style = MaterialTheme.typography.bodyLarge)
                    Text(p, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                }
            }
        }
        c.summarySource?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(20.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun TranscriptTab(c: Conversation, player: PcmPlayer?) {
    val items = remember(c.transcript, c.bookmarksMs) {
        transcriptItems(parseTranscript(c.transcript.orEmpty()), c.bookmarksMs)
    }
    if (items.isEmpty()) {
        // No words recognized: the recording can still be played back, to hear what the mic caught.
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { Centered(c.summarySource ?: "No transcript yet") }
            if (player != null) PlayerBar(player)
        }
        return
    }
    val lines = remember(items) { items.filterIsInstance<TranscriptItem.Line>().map { it.line } }
    val posState = player?.positionMs?.collectAsStateWithLifecycle()
    val playingState = player?.playing?.collectAsStateWithLifecycle()
    // Index (among lines) of the line being spoken; -1 when nothing is playing or before the first line.
    val active by remember(lines, player) {
        derivedStateOf {
            val pos = posState?.value ?: 0L
            if (player == null || (playingState?.value != true && pos == 0L)) -1
            else lines.indexOfLast { it.ms <= pos }
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            var lineNo = -1
            val numbered = items.map { if (it is TranscriptItem.Line) ++lineNo else -1 }
            itemsIndexed(items, key = { i, _ -> i }) { i, item ->
                when (item) {
                    is TranscriptItem.Bookmark -> Text(
                        "⚑ Bookmark ${formatMs(item.ms)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                            .clickable(enabled = player != null) { player?.play(item.ms) },
                    )
                    is TranscriptItem.Line -> {
                        val isActive = numbered[i] == active
                        Row(
                            Modifier.fillMaxWidth()
                                .background(
                                    if (isActive) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable(enabled = player != null) { player?.play(item.line.ms) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        ) {
                            Text(
                                formatMs(item.line.ms),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 10.dp, top = 2.dp),
                            )
                            Text(item.line.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (player != null) PlayerBar(player)
    }
}

@Composable
private fun PlayerBar(player: PcmPlayer) {
    val pos by player.positionMs.collectAsStateWithLifecycle()
    val playing by player.playing.collectAsStateWithLifecycle()
    var dragging by remember { mutableStateOf<Float?>(null) }
    val dur = player.durationMs.coerceAtLeast(1L)
    val shown = dragging ?: pos.coerceIn(0L, dur).toFloat()
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                if (playing) player.pause() else player.play(if (pos >= dur - 200) 0L else pos)
            }) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playing) "Pause" else "Play",
                )
            }
            Slider(
                value = shown,
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { player.seek(it.toLong()) }; dragging = null },
                valueRange = 0f..dur.toFloat(),
                modifier = Modifier.weight(1f),
            )
            Text(
                "${formatMs(shown.toLong())} / ${formatMs(dur)}",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            )
        }
    }
}

private fun shareConversation(context: android.content.Context, c: Conversation) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, c.title)
        putExtra(Intent.EXTRA_TEXT, limitShareText(shareText(c)))
    }
    try {
        context.startActivity(Intent.createChooser(send, "Share conversation"))
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "Nothing can handle sharing", e)
    } catch (e: RuntimeException) {
        // E.g. TransactionTooLargeException (wrapped in a RuntimeException) for a very long text.
        Log.w(TAG, "Could not share the conversation", e)
        Toast.makeText(context, "Too long to share as text", Toast.LENGTH_LONG).show()
    }
}
