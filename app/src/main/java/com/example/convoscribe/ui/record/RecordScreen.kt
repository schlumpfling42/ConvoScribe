package com.example.convoscribe.ui.record

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.convoscribe.record.LEVEL_BARS
import com.example.convoscribe.record.RecorderState
import com.example.convoscribe.record.RecordingService
import com.example.convoscribe.settings.SettingsRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val LAST_STOPPED_GRACE_MS = 1_000L
private const val START_GRACE_MS = 5_000L

private val BarRed = Color(0xFFC62828)
private val VoiceGreenBg = Color(0xFFC8E6C9)
private val VoiceGreenFg = Color(0xFF1B5E20)

private fun serviceIntent(context: Context, action: String): Intent =
    Intent(context, RecordingService::class.java).setAction(action)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordScreen(onClose: () -> Unit, onStopped: (Long) -> Unit) {
    val context = LocalContext.current
    val settings = remember { SettingsRepository(context) }
    val state by RecordingService.state.collectAsStateWithLifecycle()
    val levels by RecordingService.levels.collectAsStateWithLifecycle()
    val lastStopped by RecordingService.lastStopped.collectAsStateWithLifecycle()

    // Saveable so rotation (activity recreation) keeps the toggle, the Stop flow and the START guard.
    var wantSummary by rememberSaveable { mutableStateOf(settings.lastWantSummary) }
    // Id of the conversation we asked to stop; non-null while "Saving…".
    var stoppingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var startRequested by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Start only from Idle. If a recording is already running just show it; never send a second START.
    LaunchedEffect(Unit) {
        if (!startRequested && RecordingService.state.value is RecorderState.Idle) {
            startRequested = true
            ContextCompat.startForegroundService(
                context,
                serviceIntent(context, RecordingService.ACTION_START)
                    .putExtra(RecordingService.EXTRA_WANT_SUMMARY, wantSummary),
            )
        }
    }

    // The recording this screen has seen (survives rotation and process death). Whoever stopped it
    // (this screen, the notification, an error), the screen leaves once the matching row is QUEUED.
    var seenId by rememberSaveable { mutableStateOf<Long?>(null) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state, lastStopped) {
        if (leaving) return@LaunchedEffect
        val s = state
        if (s is RecorderState.Recording) {
            seenId = s.conversationId
            return@LaunchedEffect
        }
        if (s !is RecorderState.Idle) return@LaunchedEffect // Failed: the dialog below closes the screen
        val seen = seenId
        if (seen != null) {
            if (lastStopped != seen) {
                delay(LAST_STOPPED_GRACE_MS) // lastStopped and state are separate flows: let it arrive
                if (RecordingService.lastStopped.value != seen) {
                    // The recording ended without a saved result for it (e.g. the app was killed): don't sit here.
                    leaving = true
                    onClose()
                    return@LaunchedEffect
                }
            }
            leaving = true
            onStopped(seen)
            RecordingService.acknowledge()
        } else if (startRequested) {
            // Start was requested but no recording ever showed up: leave instead of "Starting…" forever.
            delay(START_GRACE_MS)
            if (RecordingService.state.value is RecorderState.Idle) {
                leaving = true
                onClose()
            }
        }
    }

    BackHandler { onClose() }

    val recording = state as? RecorderState.Recording
    val saving = stoppingId != null
    val controlsEnabled = recording != null && !saving

    (state as? RecorderState.Failed)?.let { failed ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Recording failed") },
            text = { Text(failed.message) },
            confirmButton = {
                TextButton(onClick = {
                    RecordingService.acknowledge()
                    onClose()
                }) { Text("OK") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Recording") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close (recording keeps going)")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                formatElapsed(recording?.elapsedMs ?: 0L),
                fontSize = 64.sp,
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                when {
                    saving -> "Saving…"
                    recording == null -> "Starting…"
                    recording.paused -> "Paused"
                    else -> "Recording · keeps going with the screen off"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            LevelBars(levels.bars)
            Spacer(Modifier.height(16.dp))
            PickupChip(levels.hearingVoices)
            Spacer(Modifier.height(24.dp))

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val options = listOf("Transcript only" to false, "Transcript + summary" to true)
                options.forEachIndexed { index, (label, value) ->
                    SegmentedButton(
                        // While recording the service holds the choice (it also applies to a Stop from the notification).
                        selected = (recording?.wantSummary ?: wantSummary) == value,
                        onClick = {
                            wantSummary = value
                            if (recording != null) {
                                context.startService(
                                    serviceIntent(context, RecordingService.ACTION_SET_WANT_SUMMARY)
                                        .putExtra(RecordingService.EXTRA_WANT_SUMMARY, value)
                                )
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        enabled = !saving && recording != null,
                    ) { Text(label, maxLines = 1) }
                }
            }

            Spacer(Modifier.weight(1f))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    enabled = controlsEnabled,
                    onClick = {
                        val action = if (recording?.paused == true) {
                            RecordingService.ACTION_RESUME
                        } else RecordingService.ACTION_PAUSE
                        context.startService(serviceIntent(context, action))
                    },
                ) {
                    val paused = recording?.paused == true
                    Icon(
                        if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (paused) "Resume" else "Pause")
                }
                OutlinedButton(
                    enabled = controlsEnabled,
                    onClick = {
                        val at = recording?.elapsedMs ?: 0L
                        context.startService(serviceIntent(context, RecordingService.ACTION_BOOKMARK))
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar("Bookmarked at ${formatElapsed(at)}")
                        }
                    },
                ) {
                    Icon(Icons.Filled.Bookmark, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    val count = recording?.bookmarks ?: 0
                    Text(if (count > 0) "Bookmark ($count)" else "Bookmark")
                }
            }

            Spacer(Modifier.height(24.dp))
            StopButton(enabled = controlsEnabled) {
                val rec = recording ?: return@StopButton
                stoppingId = rec.conversationId
                // The service already has the choice (see the toggle); Stop just carries the same value.
                context.startService(
                    serviceIntent(context, RecordingService.ACTION_STOP)
                        .putExtra(RecordingService.EXTRA_WANT_SUMMARY, rec.wantSummary)
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (saving) "Saving…" else "Stop",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StopButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(84.dp)
            .background(if (enabled) BarRed else BarRed.copy(alpha = 0.4f), CircleShape)
            .clickable(enabled = enabled, onClickLabel = "Stop recording", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(28.dp).background(Color.White, RoundedCornerShape(4.dp)))
    }
}

@Composable
private fun LevelBars(bars: List<Float>) {
    // Newest on the right; pad on the left until 32 bars have arrived.
    val padded = List((LEVEL_BARS - bars.size).coerceAtLeast(0)) { 0f } + bars.takeLast(LEVEL_BARS)
    Row(
        Modifier
            .fillMaxWidth()
            .height(96.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        padded.forEach { v ->
            val h by animateFloatAsState(v.coerceIn(0f, 1f).coerceAtLeast(0.05f), label = "bar")
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(h)
                    .background(BarRed, RoundedCornerShape(50)),
            )
        }
    }
}

@Composable
private fun PickupChip(hearingVoices: Boolean) {
    val bg = if (hearingVoices) VoiceGreenBg else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (hearingVoices) VoiceGreenFg else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(
            if (hearingVoices) "● Hearing voices" else "Quiet",
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}
