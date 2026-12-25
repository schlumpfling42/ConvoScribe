# ConvoScribe Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the single test-harness screen with a conversation list, recording and conversation screens, background processing, better room pickup, and a Base/Small model choice.

**Architecture:** Single Activity hosting Jetpack Compose (Material 3) with Navigation Compose. A Room database holds one row per conversation; `RecordingService` writes rows while recording and `ProcessingService` drains a queue of rows (transcribe → summarize). Existing engines (`OnDeviceEngine`, `OpenAiCompatEngine`, `ExtractiveEngine`, `SummaryRouter`, `SecretBox`, `SettingsRepository`) are kept and extended.

**Tech Stack:** Kotlin 2.2.20, AGP 8.13.2, Compose BOM 2025.10.00, Material 3, Navigation Compose 2.9.5, Room 2.8.2 (KSP 2.2.20-2.0.4), sherpa-onnx 2.0.4, OkHttp 4.12, kotlinx-serialization-json 1.9.0, JUnit 4.

**Spec:** `docs/superpowers/specs/2026-12-24-convoscribe-redesign-design.md`

## Global Constraints

- Package `net.rka.android` (applicationId); Kotlin code stays in `com.example.convoscribe`.
- minSdk 26, compileSdk/targetSdk 36, Java 17, arm64-v8a only; sherpa-onnx AAR download + hash check in `app/build.gradle.kts` unchanged.
- No control may cover list items or content; edge-to-edge insets handled on every screen.
- No transcript leaves the phone unless an AI server is configured (`SettingsRepository.isRemoteConfigured`).
- VAD: threshold 0.35, min speech 0.2 s, min silence 0.5 s, max segment 20 s, window 512.
- AGC: target −20 dBFS RMS, window ~1.5 s, gain clamp 1×–16×, limiter ±1.0; stored audio stays raw.
- Mic source `MediaRecorder.AudioSource.VOICE_RECOGNITION` (single constant, easy to change).
- Models: `base.en` default, `small.en` optional, from `https://huggingface.co/csukuangfj/sherpa-onnx-whisper-<name>/resolve/main/<name>-{encoder,decoder}.int8.onnx` + `<name>-tokens.txt`; VAD from the existing GitHub URL.
- Storage warning below 500 MB free.
- No git commit or push unless the owner asks; "checkpoint" steps mean: build + tests green.
- CI must keep passing: `./gradlew testDebugUnitTest assembleDebug` (+ signed bundle).

## Review Focus

1. App killed or phone rebooted mid-recording → on next launch the conversation appears as Queued with a duration computed from the file size, and gets processed (test in Task 3).
2. Speech model missing and no network when processing starts → the conversation becomes Failed with a readable message, and Try again re-queues it (test in Task 7).
3. Near-silent or very quiet recording → AGC never exceeds 16× (no pumped-up hiss), and a recording with no speech ends as Done with "No speech detected" rather than Failed (tests in Tasks 4 and 7).
4. User renamed a conversation, then re-summarizes → the user's title is kept (test in Task 2).
5. Deleting a conversation while it is queued or processing → processing of it stops and its files are removed (test in Task 7).

---

### Task 1: Compose, Room and Navigation scaffolding

**Files:**
- Modify: `build.gradle.kts`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/values/themes.xml`
- Create: `app/src/main/java/com/example/convoscribe/ui/theme/Theme.kt`, `ui/AppNav.kt`
- Replace: `MainActivity.kt` (Compose host)

**Interfaces:**
- Produces: `@Composable fun ConvoScribeTheme(content: @Composable () -> Unit)` (dynamic color on 31+, fallback seed `#1E5AA8`, dark mode); `object Routes { const val LIST="list"; const val RECORD="record"; const val DETAIL="detail/{id}"; fun detail(id: Long)="detail/$id"; const val SETTINGS="settings" }`; `@Composable fun AppNav()` with placeholder screens for each route.

- [ ] **Step 1:** Add plugins `org.jetbrains.kotlin.plugin.compose` 2.2.20 and `com.google.devtools.ksp` 2.2.20-2.0.4 (root `apply false`, app applies); enable `buildFeatures { compose = true }`; add Compose BOM 2025.10.00 (`ui`, `material3`, `material-icons-extended`, `ui-tooling-preview`, debug `ui-tooling`), `activity-compose:1.10.1`, `navigation-compose:2.9.5`, `lifecycle-viewmodel-compose:2.9.4`, `lifecycle-runtime-compose:2.9.4`, `room-runtime`/`room-ktx:2.8.2` + `ksp(room-compiler:2.8.2)`.
- [ ] **Step 2:** `MainActivity` = `ComponentActivity` calling `enableEdgeToEdge()` then `setContent { ConvoScribeTheme { AppNav() } }`. Theme parent becomes `android:Theme.Material.Light.NoActionBar`.
- [ ] **Step 3:** Run `gradlew testDebugUnitTest assembleDebug` → BUILD SUCCESSFUL, existing 14 tests pass.

### Task 2: Conversation data layer

**Files:**
- Create: `data/Conversation.kt` (entity + `Status` enum), `data/ConversationDao.kt`, `data/AppDatabase.kt`, `data/Converters.kt`, `data/ConversationRepository.kt`, `data/SummaryData.kt`, `data/Titles.kt`, `data/DayGroups.kt`
- Test: `app/src/test/java/com/example/convoscribe/DataTest.kt`

**Interfaces:**
- Produces:
  - `enum class Status { RECORDING, QUEUED, TRANSCRIBING, SUMMARIZING, DONE, FAILED }`
  - `@Entity("conversations") data class Conversation(@PrimaryKey(autoGenerate=true) val id: Long = 0, val title: String, val titleEdited: Boolean = false, val createdAt: Long, val durationMs: Long = 0, val audioPath: String, val status: Status, val progress: Int = 0, val wantSummary: Boolean, val transcript: String? = null, val summaryJson: String? = null, val summarySource: String? = null, val modelUsed: String? = null, val bookmarksMs: List<Long> = emptyList(), val error: String? = null)`
  - DAO: `observeAll(query: String): Flow<List<Conversation>>` (LIKE on title/summaryJson/transcript, newest first), `observe(id): Flow<Conversation?>`, `get(id): Conversation?`, `insert(c): Long`, `update(c)`, `delete(id)`, `nextQueued(): Conversation?` (oldest QUEUED), `byStatus(s: Status): List<Conversation>`, `setProgress(id, status, progress)`.
  - `class ConversationRepository(dao, filesDir: File)` wrapping the DAO plus `delete(id)` that also removes the audio file; singleton via `AppGraph.repo(context)` in `data/AppGraph.kt`.
  - `@Serializable data class SummaryData(val summary: String, val actionItems: List<ActionItem>, val keyPoints: List<String>)`, `@Serializable data class ActionItem(val text: String, val done: Boolean = false)`; `fun SummaryData.toJson(): String`, `fun summaryDataFromJson(s: String): SummaryData?`, `fun Summary.toData(): SummaryData`. (Adds the kotlinx serialization plugin 2.2.20.)
  - `fun fallbackTitle(createdAt: Long, zone: ZoneId = systemDefault()): String` → `"Conversation, 24 Dec 10:30"`; `fun chooseTitle(current: String, edited: Boolean, suggested: String?): String`.
  - `sealed interface ListRow { data class Header(val label: String): ListRow; data class Item(val c: Conversation): ListRow }`; `fun groupByDay(items: List<Conversation>, now: Long, zone: ZoneId): List<ListRow>` with labels "Today", "Yesterday", else `"EEE, d MMM"` (add year if not current year).

- [ ] **Step 1: Failing tests** in `DataTest.kt`:
  - `summary json round trip keeps done flags`: `SummaryData("s", listOf(ActionItem("a", true)), listOf("k"))` → toJson → fromJson equals original.
  - `fallback title format`: createdAt = 2026-12-24T10:30 UTC, zone UTC → `"Conversation, 24 Dec 10:30"`.
  - `user title survives suggestions`: `chooseTitle("My call", edited=true, suggested="Budget review") == "My call"`; `chooseTitle("Conversation, 24 Dec 10:30", false, "Budget review") == "Budget review"`; `chooseTitle("X", false, null) == "X"`; blank suggestion keeps current.
  - `groups by day`: items at now, now−1 day, now−3 days → `[Header("Today"), Item, Header("Yesterday"), Item, Header(<date>), Item]`.
- [ ] **Step 2:** Run `gradlew testDebugUnitTest --tests '*DataTest*'` → FAIL (unresolved references).
- [ ] **Step 3:** Implement the files above; `Converters` maps `List<Long>` ↔ comma string and `Status` ↔ name. DB version 1, `exportSchema = false`.
- [ ] **Step 4:** Run tests → PASS; checkpoint.

### Task 3: Import v0.1 recordings and recover interrupted ones

**Files:**
- Create: `data/Startup.kt`
- Test: `app/src/test/java/com/example/convoscribe/StartupTest.kt`

**Interfaces:**
- Consumes: Task 2 repository/entity.
- Produces: `fun parseLegacyName(name: String, zone: ZoneId): Long?` (millis from `rec_yyyy-MM-dd_HH-mm-ss.pcm`, else null); `fun durationMsFromPcmBytes(bytes: Long): Long` (= bytes / 32, since 16 kHz × 2 bytes = 32 bytes per ms); `suspend fun runStartup(context: Context)` that (a) once (pref flag `imported_v1`) inserts rows for legacy `.pcm` files not yet in the DB: DONE with transcript if a same-name `.txt` exists, else QUEUED with `wantSummary=false`; (b) for every RECORDING row while `RecordingService.state` is not Recording: set duration from file size and status QUEUED; (c) deletes `models/whisper-tiny.en`; (d) starts `ProcessingService` if anything is QUEUED. Called from `MainActivity.onCreate` in `lifecycleScope`.

- [ ] **Step 1: Failing tests:** `parseLegacyName("rec_2026-12-24_10-30-05.pcm", UTC)` == epoch millis of that instant; `parseLegacyName("notes.txt", UTC) == null`; `durationMsFromPcmBytes(32_000 * 60) == 60_000`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement `Startup.kt`.
- [ ] **Step 4:** Run → PASS; checkpoint.

### Task 4: Room pickup: AGC and VAD tuning

**Files:**
- Create: `transcribe/Agc.kt`
- Modify: `transcribe/OnDeviceEngine.kt` (apply `Agc` to every window before `vad.acceptWaveform`; VAD values from Global Constraints)
- Test: `app/src/test/java/com/example/convoscribe/AgcTest.kt`

**Interfaces:**
- Produces: `class Agc(sampleRate: Int = 16_000, targetDbfs: Float = -20f, windowSec: Float = 1.5f, maxGain: Float = 16f) { fun process(samples: FloatArray): FloatArray /* new array */ ; val currentGain: Float }`; `fun rmsDbfs(samples: FloatArray): Float` (−120 for silence).
- Approach: running mean-square over the window; desired gain = target/rms clamped to [1, maxGain]; attack (gain decreasing) smoothing ~50 ms, release (gain increasing) ~1 s; output clamped to [−1, 1].

- [ ] **Step 1: Failing tests:**
  - `quiet speech is raised`: 3 s sine at −40 dBFS → last second of output has `rmsDbfs` within −20 ± 3 dB (needs 10×, under the 16× cap).
  - `gain never exceeds cap`: 3 s at −80 dBFS → `currentGain <= 16f` and output rms ≤ −80 + 24.1.
  - `loud input is not boosted or clipped`: 3 s at −6 dBFS → `currentGain == 1f`, all samples within [−1, 1].
  - `silence stays silent`: zeros → zeros.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement `Agc`; wire it into `OnDeviceEngine` (one `Agc` per transcription; feed gained window to VAD so segments come out gained); set VAD threshold 0.35 / minSpeech 0.2.
- [ ] **Step 4:** Run all tests → PASS; checkpoint.

### Task 5: Base / Small models

**Files:**
- Modify: `transcribe/ModelManager.kt`, `transcribe/OnDeviceEngine.kt`, `settings/SettingsRepository.kt`
- Test: `app/src/test/java/com/example/convoscribe/ModelSpecTest.kt`

**Interfaces:**
- Produces: `enum class WhisperModel(val id: String, val label: String, val approxMb: Int) { BASE("base.en","Base",160), SMALL("small.en","Small",375) }` with `fun files(): List<Pair<String,String>>` (name → url) per Global Constraints; `ModelManager.isReady(ctx, m)`, `suspend fun ensure(ctx, m, onProgress: (String) -> Unit): File`, `fun delete(ctx, m)`, `fun dir(ctx, m): File` (`models/whisper-<id>`), VAD stored in `models/vad/`; `SettingsRepository.speechModel: WhisperModel` (default BASE); `OnDeviceEngine(context, model: WhisperModel)`; result exposes `modelUsed = model.id`.

- [ ] **Step 1: Failing test:** `WhisperModel.SMALL.files()` names == `["small.en-encoder.int8.onnx","small.en-decoder.int8.onnx","small.en-tokens.txt"]` and URLs start with `https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small.en/resolve/main/`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement; keep `.part` + rename and progress text.
- [ ] **Step 4:** Run → PASS; checkpoint.

### Task 6: Recording service v2

**Files:**
- Modify: `record/RecordingService.kt`
- Create: `record/Levels.kt`
- Test: `app/src/test/java/com/example/convoscribe/LevelsTest.kt`

**Interfaces:**
- Consumes: repository (Task 2), `Agc`/`rmsDbfs` (Task 4).
- Produces:
  - `RecorderState`: `Idle`, `Recording(conversationId: Long, startedAtMs: Long, elapsedMs: Long, paused: Boolean, bookmarks: Int)`, `Failed(message)`. (`Finished` is gone: Stop sets the row to QUEUED, starts `ProcessingService`, and the UI navigates to `detail/{id}`.)
  - `RecordingService.levels: StateFlow<LevelSnapshot>` where `data class LevelSnapshot(val bars: List<Float> /* last 32, 0..1 */, val hearingVoices: Boolean)`.
  - Actions `ACTION_START` (extra `EXTRA_WANT_SUMMARY: Boolean`), `ACTION_STOP` (extra `EXTRA_WANT_SUMMARY`), `ACTION_PAUSE`, `ACTION_RESUME`, `ACTION_BOOKMARK`.
  - `fun levelToBar(dbfs: Float): Float` = clamp((dbfs + 60) / 60, 0, 1) (log scale); `fun isVoiceLike(gainedDbfs: Float): Boolean` = gainedDbfs > −35.
  - `fun freeSpaceOk(dir: File): Boolean` (≥ 500 MB).
- Behavior: row inserted at start (status RECORDING, `title = fallbackTitle`); paused audio not written; elapsed excludes pauses; bookmarks stored as file-time ms on the row at stop; audio source constant `MIC_SOURCE = VOICE_RECOGNITION`; notification shows Pause/Resume and Stop.

- [ ] **Step 1: Failing tests:** `levelToBar(-60f)==0f`, `levelToBar(0f)==1f`, `levelToBar(-30f)==0.5f`; `isVoiceLike(-20f)` true, `isVoiceLike(-50f)` false.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement `Levels.kt` and the service changes.
- [ ] **Step 4:** Run → PASS; checkpoint.

### Task 7: Processing service and titles

**Files:**
- Create: `pipeline/ProcessingService.kt`, `pipeline/Processing.kt`
- Modify: `summary/OpenAiProtocol.kt` (parse `"title"`), `summary/SummaryEngine.kt` (`Summary.title: String? = null`), `summary/OpenAiCompatEngine.kt` (prompts request `"title"` ≤ 6 words), manifest (service with `foregroundServiceType="mediaProcessing|dataSync"`, permissions `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `FOREGROUND_SERVICE_DATA_SYNC`)
- Delete: `pipeline/MainViewModel.kt` (replaced)
- Test: `app/src/test/java/com/example/convoscribe/ProcessingTest.kt`, extend `OpenAiProtocolTest`

**Interfaces:**
- Consumes: Tasks 2, 4, 5.
- Produces:
  - `ProcessingService.enqueue(ctx, id: Long, job: ProcessingJob)` where `enum class ProcessingJob { TRANSCRIBE, SUMMARIZE, RETRANSCRIBE }`, `ProcessingService.cancel(ctx, id)`.
  - Pure helpers in `Processing.kt`: `fun afterTranscript(c: Conversation, transcript: String, model: String): Conversation` (blank → DONE, transcript "", summarySource "No speech detected"; else SUMMARIZING if `wantSummary` else DONE); `fun afterSummary(c: Conversation, s: Summary): Conversation` (summaryJson, summarySource, title via `chooseTitle`); `fun afterError(c: Conversation, e: Throwable): Conversation` (FAILED, `error = e.message ?: class name`); `fun afterCancel(c: Conversation): Conversation` (DONE if transcript present else FAILED with error "Cancelled").
- Behavior: one conversation at a time; foreground type `MEDIA_PROCESSING` on API 35+, else `DATA_SYNC`; partial wake lock; progress via `dao.setProgress` at whole-percent changes and to the notification (with Cancel action); skips a conversation whose row was deleted (re-reads before each phase and after each progress callback; deletion → cancel the job and stop); RETRANSCRIBE resets `actionItems.done`.

- [ ] **Step 1: Failing tests:**
  - `blank transcript ends as done with no-speech note`.
  - `transcript-only goes straight to done`; `with summary goes to summarizing`.
  - `summary title replaces fallback but not user title` (uses `chooseTitle`).
  - `error message is kept`: `afterError(c, IOException("Download of x failed: HTTP 404")).error == "Download of x failed: HTTP 404"` and status FAILED.
  - `cancel keeps transcript`: with transcript → DONE; without → FAILED/"Cancelled".
  - OpenAiProtocol: `parseSummary` reads `"title":"Budget review"`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement helpers, protocol/prompt changes, service, manifest.
- [ ] **Step 4:** Run all tests → PASS; checkpoint.

### Task 8: Conversation list screen

**Files:**
- Create: `ui/list/ListScreen.kt`, `ui/list/ListViewModel.kt`

**Interfaces:**
- Consumes: `groupByDay`, repository, `RecordingService.state`, `Routes`.
- Produces: `@Composable fun ListScreen(onOpen: (Long) -> Unit, onRecord: () -> Unit, onSettings: () -> Unit)`.
- Layout per spec "Conversations": top app bar with search toggle + settings; `LazyColumn` of headers and cards (title, status chip, time · duration, 2-line preview, `LinearProgressIndicator` for active items); long-press → `AlertDialog` "Delete conversation?" → `repository.delete`; empty state; bottom dock (not overlaying: `Scaffold` `bottomBar`) with 72 dp red record button + "New conversation"; if recording in progress the button reads "Recording… 12:47" and opens the recording screen. Permission request (RECORD_AUDIO + POST_NOTIFICATIONS on 33+) on first tap; storage check shows a dialog if `!freeSpaceOk`.

- [ ] **Step 1:** Implement; `ListViewModel` exposes `StateFlow<List<ListRow>>` from `observeAll(query)` + `groupByDay`.
- [ ] **Step 2:** `gradlew assembleDebug` → BUILD SUCCESSFUL; checkpoint.

### Task 9: Recording screen

**Files:**
- Create: `ui/record/RecordScreen.kt`

**Interfaces:**
- Consumes: `RecordingService` actions/state/levels; `SettingsRepository.lastWantSummary: Boolean` (add, default false).
- Produces: `@Composable fun RecordScreen(onClose: () -> Unit, onStopped: (Long) -> Unit)`. On first composition with state Idle it sends `ACTION_START`.
- Layout per spec "Recording": timer (`m:ss`/`h:mm:ss`), 32 animated bars from `levels`, pickup chip ("Hearing voices" / "Quiet"), segmented toggle (`SingleChoiceSegmentedButtonRow`), Pause/Resume, Stop, Bookmark (+ count, snackbar "Bookmarked at 3:21"). ✕/Back = `onClose` without stopping. Stop sends `ACTION_STOP` with the toggle value, saves `lastWantSummary`, calls `onStopped(conversationId)`.

- [ ] **Step 1:** Implement.
- [ ] **Step 2:** `gradlew assembleDebug` → BUILD SUCCESSFUL; checkpoint.

### Task 10: Conversation screen and audio player

**Files:**
- Create: `ui/detail/DetailScreen.kt`, `ui/detail/DetailViewModel.kt`, `ui/detail/PcmPlayer.kt`
- Test: `app/src/test/java/com/example/convoscribe/TranscriptLinesTest.kt`

**Interfaces:**
- Consumes: repository, `ProcessingService.enqueue/cancel`, `summaryDataFromJson`, `WhisperModel`.
- Produces: `@Composable fun DetailScreen(id: Long, onBack: () -> Unit)`; `class PcmPlayer(file: File) { val positionMs: StateFlow<Long>; val playing: StateFlow<Boolean>; fun play(fromMs: Long); fun pause(); fun seek(ms: Long); fun release() }` (AudioTrack, 16 kHz mono 16-bit, streaming on a thread); `data class TranscriptLine(val ms: Long, val text: String)`; `fun parseTranscript(t: String): List<TranscriptLine>` (parses `[m:ss]` and `[h:mm:ss]`, lines without a stamp attach to the previous time).
- Layout per spec "Conversation": top bar (back, share, overflow: Rename dialog, Summarize again, Transcribe again with <other model>, Delete with confirm); title tap → rename; tabs Summary/Transcript; Summary shows paragraph, checkboxes (toggling writes `summaryJson`), key points, source footer, or a Summarize button when no summary; Transcript shows lines (tap = `player.play(line.ms)`) with bookmark markers and a bottom player bar (play/pause + `Slider`); processing state replaces tabs with status text + `LinearProgressIndicator` + Cancel; FAILED shows error + Try again (re-enqueue TRANSCRIBE, or SUMMARIZE if transcript exists). Share = `ACTION_SEND` text (title, summary, action items, key points, transcript).

- [ ] **Step 1: Failing tests:** `parseTranscript("[0:05] Hi\n[1:02:03] Later")` == `[TranscriptLine(5000,"Hi"), TranscriptLine(3723000,"Later")]`; `parseTranscript("no stamp")` == `[TranscriptLine(0,"no stamp")]`.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Tests PASS, `assembleDebug` succeeds; checkpoint.

### Task 11: Settings screen in Compose

**Files:**
- Create: `ui/settings/SettingsScreen.kt`
- Delete: `settings/SettingsActivity.kt`, `res/layout/activity_settings.xml`, `res/layout/activity_main.xml`, `ui/Insets.kt`; remove the SettingsActivity manifest entry.

**Interfaces:**
- Consumes: `SettingsRepository` (incl. `speechModel`), `ModelManager`, `OpenAiCompatEngine.testConnection()`.
- Produces: `@Composable fun SettingsScreen(onBack: () -> Unit)`.
- Layout per spec "Settings": Speech model section (two radio rows: label, size, Downloaded/Not downloaded, Download button with progress, Delete for the non-selected one); AI summary server section with the same fields, validation, Test, Save, Clear behavior as the old `SettingsActivity`; storage used line (sum of `recordings/*.pcm`).

- [ ] **Step 1:** Implement; wire into `AppNav`.
- [ ] **Step 2:** `gradlew testDebugUnitTest assembleDebug lintDebug` → BUILD SUCCESSFUL, no lint errors; checkpoint.

### Task 12: Final pass

**Files:**
- Modify: `Readme.md` (features, limits, Play foreground-service declarations: microphone + media processing), `PRIVACY.md` (unchanged meaning; mention playback stays local)

- [ ] **Step 1:** Update docs.
- [ ] **Step 2:** Full run `gradlew clean testDebugUnitTest assembleDebug bundleRelease lintDebug` → all green.
- [ ] **Step 3:** Clean build leftovers (`build`, `app/build`, `.gradle`, `.kotlin`, `local.properties`, `app/libs/*.aar`); report to the owner; ask before committing/pushing.
