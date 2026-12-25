# ConvoScribe redesign: conversation list, new layout, room pickup

_Date: 2026-12-24 · Status: draft, awaiting approval_

## Intent

ConvoScribe records a conversation, transcribes it on the phone, and can
summarize it. Version 0.1 works but feels like a test harness: one screen with
radio buttons, a start/stop button and a text dump, and only the last result
is kept. It also only transcribes speech aimed straight at the phone.

The owner wants:

1. **A list of conversations when the app starts**, with a button to start a
   new one (they chose mockup **A**: big red record button, bottom center).
2. **A better layout** overall.
3. **Pickup of surrounding conversations**: people talking around a phone
   lying on a table, not just someone speaking into it.
4. **Speech model:** Whisper **base.en** by default, with a setting to use
   **small.en** instead.

The owner uses a Pixel 8a with Advanced Protection on, and installs through
Google Play internal testing (package `net.rka.android`).

## Goals

- Home screen = conversation list, record button docked at the bottom center.
- A recording screen that shows the audio is being heard.
- A conversation screen with Summary / Transcript tabs.
- Processing keeps going when the user leaves the app or locks the phone.
- Noticeably better transcription of distant and quiet voices.
- Base model by default, Small as an option.
- Existing recordings from v0.1 show up in the new list.

## Non-goals (for this version)

- Speaker labels ("Speaker 1 / 2").
- Languages other than English.
- Live transcription while recording.
- Editing the transcript text.
- Cloud sync, accounts, or export to audio formats.

## Anti-goals (a failure even if it technically works)

- Floating or docked controls that hide list items or content. The list
  must always be able to scroll its last item clear of the record button.
- Any transcript leaving the phone without an AI server explicitly set up.
- Losing a recording because the app was killed or the phone restarted
  mid-recording.
- The UI freezing or the screen being forced on during processing.

## Constraints

- Kotlin, minSdk 26, targetSdk/compileSdk 36, Java 17 bytecode, AGP 8.13 /
  Gradle 8.14.3 / Kotlin 2.2.20, build must keep passing in GitHub Actions.
- sherpa-onnx 2.0.4 AAR (downloaded and hash-checked by the build), arm64-v8a
  only.
- Package name `net.rka.android` (fixed by Play Console). The signed `.aab`
  for Play comes from CI.
- Keep the existing, working engines: `RecordingService` recording core,
  `OnDeviceEngine` (VAD + Whisper), `OpenAiCompatEngine`, `ExtractiveEngine`,
  `SummaryRouter`, `SecretBox`, `SettingsRepository`.
- No screen may be covered by system bars (edge-to-edge on Android 15+).

## Approaches considered

1. **Jetpack Compose UI + Room database + a background processing service.
   _Chosen._** Compose (Material 3) produces the mockup's polish with much
   less code. Room holds one row per conversation, so the list opens
   instantly, search is a query, and processing progress shows up live.
   A foreground service runs transcription independently of the screen.
2. **Keep XML Views, store each conversation as a JSON file next to its
   audio.** Less new technology, but the mockup's look would take a lot of
   hand-built View code. Listing, searching and live progress over files get
   slow and fiddly as conversations pile up.
3. **Compose UI with JSON files instead of a database.** Saves a little work
   now, but brings back the file problems from (2) for search and live
   status.

The owner left the technical choice to Claude, which picked (1).

## Design

### Screens (single Activity, Navigation Compose, Material 3)

Dynamic color on Android 12+ (fallback: the blue `#1E5AA8` brand color),
light and dark themes, edge-to-edge with proper insets.

**1. Conversations (home, start destination)**: mockup A.
- Top bar: title "Conversations", search icon (expands to a search field
  filtering by title, summary and transcript text), settings icon.
- List, newest first, grouped by day ("Today", "Yesterday", then dates).
  Each card shows: title, status chip (Summary / Transcript / Transcribing
  42% / Summarizing / Queued / Failed / Recording), start time, duration, and
  two lines of preview (summary, or the first transcript lines).
- In-progress items show a progress bar on the card.
- Long-press a card → delete (confirmation dialog: deletes audio, transcript
  and summary).
- Bottom: large red round record button with "New conversation" label,
  docked (not floating over content); the list has bottom padding so the
  last card scrolls fully clear of it.
- Empty state: short explanation and an arrow towards the record button.
- If a recording is in progress, tapping its card (or the button) opens the
  recording screen instead of starting another.

**2. Recording**
- Large elapsed timer (pauses excluded), "Recording · keeps going with the
  screen off".
- Live level bars from the microphone, scaled logarithmically so quiet,
  distant speech is visible. Under them, a pickup hint: "Hearing voices"
  when the level after gain was above a speech-like threshold in the last
  ~2 s, "Quiet" otherwise. This is energy-based on purpose, so recording
  never depends on the speech models being downloaded.
- Segmented toggle **Transcript only / Transcript + summary**; defaults to
  the last choice used; can change until Stop.
- Controls: Pause/Resume, Stop (big, red), Bookmark (marks the current time;
  short confirmation; count shown).
- ✕ (top left) closes the screen without stopping; recording continues
  under its notification. Back does the same.
- Stop → the conversation is queued for processing and the app opens its
  conversation screen, which shows progress.

**3. Conversation**
- Top bar: back, share, overflow menu (Rename, Summarize again, Transcribe
  again with the other model, Delete).
- Title (tap to rename), date · duration.
- Tabs **Summary | Transcript**:
  - Summary: paragraph, action items as checkboxes (checked state is saved),
    key points, and a footer stating the source ("Summarized by gpt-4o-mini",
    or "Offline summary: AI server failed (HTTP 401)"). If the conversation
    was transcript-only: a **Summarize** button instead.
  - Transcript: timestamped lines `[m:ss] text`; bookmarks appear as
    markers between lines at their time.
- A slim audio player bar at the bottom of the Transcript tab: play/pause and
  a position slider. Tapping a transcript line seeks there. (Plays the stored
  PCM via `AudioTrack`.)
- While processing: the tabs are replaced by the progress status and a
  Cancel button. Failure shows the error with **Try again**.
- Share sends title + summary + transcript as plain text.

**4. Settings**
- **Speech model:** Base (default, ~160 MB, faster) or Small (~375 MB, more
  accurate, about 3x slower). Each shows downloaded / not downloaded, with a
  Download button and progress, and Delete to free space for the one not in
  use. Choosing an undownloaded model downloads it before its first use.
- **AI summary server:** the existing base URL / API key / model fields, test
  connection, save, clear, unchanged in behavior.
- Storage used by recordings (one line, informational).

### Data (Room)

`conversations` table, one row per conversation:

| Field | Notes |
|---|---|
| `id` | auto |
| `title` | suggested, renamable |
| `titleEdited` | true once the user renames; suggestions then never overwrite it |
| `createdAt`, `durationMs` | duration excludes pauses |
| `audioPath` | raw 16 kHz mono PCM, as today |
| `status` | RECORDING, QUEUED, TRANSCRIBING, SUMMARIZING, DONE, FAILED |
| `progress` | 0–100 for the current phase |
| `wantSummary` | the toggle's value at Stop |
| `transcript` | text, `[m:ss] line` per segment |
| `summaryJson` | summary, action items with checked flags, key points |
| `summarySource` | the human-readable source line |
| `modelUsed` | "base.en" / "small.en" |
| `bookmarksMs` | list of offsets |
| `error` | last error message |

A one-time import on first launch of the new version turns existing
`recordings/rec_*.pcm` files (plus their `.txt` transcripts, if any) into
rows with status DONE (or QUEUED if no transcript exists).

### Recording and recovery

- `RecordingService` keeps writing PCM straight to disk. New: pause/resume,
  bookmarks, and a level/VAD-hint flow for the UI.
- The row is created at start (status RECORDING).
- On app start, any RECORDING row whose service isn't running is finalized
  (duration from file size) and set to QUEUED. This covers process death and
  reboots.
- Warn before starting if free storage is under 500 MB (≈ 4 hours of audio).

### Room pickup (the "more sensitive" part)

1. **Microphone source:** `MediaRecorder.AudioSource.VOICE_RECOGNITION`,
   which is tuned for speech recognition with minimal processing, instead of
   `MIC`. Builder may compare with `CAMCORDER` on a device and pick the better
   one. Documented as tunable.
2. **Software gain before the speech detector:** a streaming automatic gain
   control on the samples fed to the VAD and Whisper. Target about −20 dBFS
   RMS over a ~1.5 s window, gain clamped to 1×–16× (+24 dB), fast attack /
   slow release, hard limiter at ±1.0. The stored recording stays raw.
3. **More sensitive speech detector:** Silero VAD threshold 0.5 → 0.35,
   min speech 0.25 s → 0.2 s, min silence 0.5 s, max segment 20 s (unchanged).
4. **Bigger model:** base.en by default (see Settings).

The AGC is pure Kotlin and unit-tested, for example: quiet input is raised,
loud input isn't clipped, and silence isn't pumped up beyond the gain cap.

### Processing

- A foreground `ProcessingService` (type `mediaProcessing` on Android 15+,
  `dataSync` below) works through QUEUED conversations one at a time:
  transcribe → (if `wantSummary`) summarize → DONE.
- Progress goes to the database (throttled to whole percents) and to the
  notification (with Cancel). Holds a partial wake lock while working.
- Re-summarize and re-transcribe requests enqueue the same way.
  Re-transcribing replaces the transcript and, if the conversation had a
  summary, summarizes again; checked action items are reset.
- Processing may run while a new recording is in progress; the recording
  always takes priority, and processing never touches the file being
  recorded.
- The model used is the one selected in Settings when that conversation's
  processing starts.
- Deleting a conversation that is queued or processing cancels it first.
- Paused stretches are simply not written to the file, so all timestamps
  and bookmarks are file time and line up with playback.
- Cancel sets the conversation back to "Transcript" or "not processed",
  whichever applies.
- **Titles:** the AI prompt gains a `"title"` field (≤ 6 words). Without
  AI, the title is "Conversation, 24 Dec 10:30".

### Models

`ModelManager` handles two models: `sherpa-onnx-whisper-base.en` and
`sherpa-onnx-whisper-small.en` int8 files from the same Hugging Face source,
plus `silero_vad.onnx`. Each has its own folder, download progress, a
completeness check (`.part` + rename, as today) and deletion. The tiny model
folder from v0.1 is deleted on upgrade.

### Permissions and manifest

Adds `FOREGROUND_SERVICE_MEDIA_PROCESSING` and `FOREGROUND_SERVICE_DATA_SYNC`
for the processing service. Mic and notification permissions are requested
on the first tap of the record button, as today. Play Console will need the
foreground-service declarations for microphone and media processing.

### Testing

- Unit tests: AGC, title fallback, day grouping, v0.1 import parsing, summary
  JSON with title and checked items, plus the existing tests.
- Room DAO tests are not required (no device in CI). Keep logic out of the
  DAO.
- CI keeps running `testDebugUnitTest assembleDebug` plus the signed bundle.
- Not verifiable without a phone: actual pickup quality and the mic source
  choice. The owner tests those on the Pixel 8a.

## Calls made without asking the owner (check these)

- Audio is kept after processing (needed for playback and re-transcribing;
  ~115 MB per hour). Deleting a conversation frees it.
- The pickup hint while recording is level-based, not model-based.
- The recording/summary toggle remembers the last choice.
- Delete asks for confirmation (no undo).
- Room uses KSP; versions matching Kotlin 2.2.20 are the builder's pick, as
  is the Compose BOM version.

## Left to the builder

Exact spacing, icons (Material Symbols), animations and copy; AGC constants
within the stated ranges; notification wording; how day headers format
older dates; code structure inside the app module.
