package com.example.convoscribe.ui.list

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.ListRow
import com.example.convoscribe.data.Status
import com.example.convoscribe.data.summaryDataFromJson
import com.example.convoscribe.record.RecorderState
import com.example.convoscribe.record.RecordingService
import com.example.convoscribe.record.freeSpaceOk
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private val RecordRed = Color(0xFFC62828)
private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen(onOpen: (Long) -> Unit, onRecord: () -> Unit, onSettings: () -> Unit) {
    val vm: ListViewModel = viewModel()
    val context = LocalContext.current
    val rows by vm.rows.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val recorder by RecordingService.state.collectAsStateWithLifecycle()
    val recording = recorder as? RecorderState.Recording

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var searchingFlag by rememberSaveable { mutableStateOf(false) }
    val searching = searchingFlag || query.isNotEmpty()
    BackHandler(enabled = searching) { searchingFlag = false; vm.setQuery("") }
    var deleteId by remember { mutableStateOf<Long?>(null) }
    var showLowStorage by remember { mutableStateOf(false) }

    fun afterPermissions() {
        if (freeSpaceOk(RecordingService.recordingsDir(context))) onRecord() else showLowStorage = true
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) afterPermissions()
        else scope.launch { snackbar.showSnackbar("Microphone permission is needed to record") }
    }

    fun onRecordTap() {
        if (recording != null) { onRecord(); return }
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(perms.toTypedArray())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        TextField(
                            value = query,
                            onValueChange = vm::setQuery,
                            singleLine = true,
                            placeholder = { Text("Search conversations") },
                            keyboardOptions = KeyboardOptions.Default,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    } else Text("Conversations")
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = { searchingFlag = false; vm.setQuery("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Close search")
                        }
                    } else {
                        IconButton(onClick = { searchingFlag = true }) {
                            Icon(Icons.Filled.Search, contentDescription = "Search")
                        }
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 8.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(72.dp).background(RecordRed, CircleShape).clickable(onClickLabel = "Record") { onRecordTap() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(24.dp).background(Color.White, CircleShape))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (recording != null) "Recording… ${formatClock(recording.elapsedMs)}" else "New conversation",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        val hasItems = rows.isNotEmpty()
        if (!hasItems) {
            Box(Modifier.fillMaxSize().padding(inner).padding(24.dp), contentAlignment = Alignment.Center) {
                if (query.isBlank()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("No conversations yet", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(4.dp))
                        Text("Tap the red button to record one.", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        Icon(Icons.Filled.ArrowDownward, contentDescription = null, modifier = Modifier.size(32.dp))
                    }
                } else {
                    Text("No matches", style = MaterialTheme.typography.titleMedium)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = inner.calculateTopPadding() + 8.dp,
                    bottom = inner.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { r ->
                    when (r) { is ListRow.Header -> "h:${r.label}"; is ListRow.Item -> "c:${r.c.id}" }
                }) { r ->
                    when (r) {
                        is ListRow.Header -> Text(
                            r.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
                        )
                        is ListRow.Item -> ConversationCard(
                            c = r.c,
                            onClick = {
                                // A card that is being recorded right now opens the recording screen.
                                if (r.c.status == Status.RECORDING && recording?.conversationId == r.c.id) onRecord()
                                else onOpen(r.c.id)
                            },
                            onLongClick = {
                                if (r.c.status == Status.RECORDING) {
                                    scope.launch { snackbar.showSnackbar("Stop the recording first") }
                                } else deleteId = r.c.id
                            },
                        )
                    }
                }
            }
        }
    }

    deleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text("Delete conversation?") },
            text = { Text("This deletes the recording, transcript and summary.") },
            confirmButton = { TextButton(onClick = { vm.delete(id); deleteId = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("Cancel") } },
        )
    }

    if (showLowStorage) {
        AlertDialog(
            onDismissRequest = { showLowStorage = false },
            title = { Text("Low storage") },
            text = { Text("Less than 500 MB free — about 4 hours of audio. Record anyway?") },
            confirmButton = { TextButton(onClick = { showLowStorage = false; onRecord() }) { Text("Record anyway") } },
            dismissButton = { TextButton(onClick = { showLowStorage = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationCard(c: Conversation, onClick: () -> Unit, onLongClick: () -> Unit) {
    val preview = remember(c.id, c.summaryJson, c.transcript) { previewOf(c) }
    val hasSummary = remember(c.summaryJson) { c.summaryJson != null }
    Card(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.size(8.dp))
                StatusChip(statusLabel(c, hasSummary), c.status)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                timeLine(c),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (preview.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(preview, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (c.status == Status.TRANSCRIBING) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { c.progress.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
            } else if (c.status == Status.SUMMARIZING) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun StatusChip(label: String, status: Status) {
    val (bg, fg) = when (status) {
        Status.FAILED -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        Status.RECORDING -> RecordRed to Color.White
        Status.DONE -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = fg,
        maxLines = 1,
        modifier = Modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

private fun statusLabel(c: Conversation, hasSummary: Boolean): String = when (c.status) {
    Status.DONE -> if (hasSummary) "Summary" else "Transcript"
    Status.QUEUED -> "Queued"
    Status.TRANSCRIBING -> c.phaseLabel ?: "Transcribing ${c.progress.coerceIn(0, 100)}%"
    Status.SUMMARIZING -> "Summarizing"
    Status.FAILED -> "Failed"
    Status.RECORDING -> "Recording"
}

private fun timeLine(c: Conversation): String {
    val time = timeFmt.format(Instant.ofEpochMilli(c.createdAt).atZone(ZoneId.systemDefault()))
    val dur = if (c.durationMs < 60_000) "< 1 min" else "${(c.durationMs + 59_999) / 60_000} min"
    return "$time · $dur"
}

private val stampRegex = Regex("""^\s*[\[(]?\d{1,2}:\d{2}(:\d{2})?[\])]?\s*[-–:]?\s*""")

private fun previewOf(c: Conversation): String {
    c.summaryJson?.let { j -> summaryDataFromJson(j)?.summary?.takeIf { it.isNotBlank() }?.let { return it.trim() } }
    val t = c.transcript ?: return ""
    return t.lineSequence().map { it.replace(stampRegex, "").trim() }.filter { it.isNotEmpty() }.take(3).joinToString(" ")
}

private fun formatClock(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
