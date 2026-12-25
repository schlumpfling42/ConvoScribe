# Handoff: speech pipeline upgrade (Parakeet + GTCRN noise filter)

Written 2026-12-25 for the agent implementing the next ConvoScribe change.

## Goal

The app must transcribe conversations across a room: people talking at a distance,
and a TV as the owner's test case. The fixes so far:
- the mic mode (Video works best);
- the room chain;
- volume.

Next, according to the benchmark below:
- replace the speech model;
- add a noise filter.

## Current state

- **Repo:** `C:\Data\Projects\ConvoScribe`, branch `main`.
- **Last pushed:** `757e62a`, the Unprocessed mic default and the Microphone setting.
- **Play upload:** every push to `main` builds in GitHub Actions and uploads to Play internal testing.
- **Uncommitted, ready, tests pass (77):** in `record/MicMode.kt`, `DEFAULT = CAMCORDER` (Video), plus updated mode descriptions; and `MicModeTest.defaultIsVideo`. The owner reported that Video mode picks up the TV best.
- **App ID:** `net.rka.android`.
- **Stack:** Kotlin, Compose, Room.
- **Speech library:** sherpa-onnx **2.0.4** AAR in `app/libs`. It includes `OfflineSpeechDenoiser` (GTCRN, DPDFNet, VoxLock), `OnlineSpeechDenoiser`, and `OfflineTransducerModelConfig`, which runs NeMo transducers with `modelType = "nemo_transducer"`.

### Pipeline today

All paths are under `app/src/main/java/com/example/convoscribe/`.

1. **Recording** (`record/RecordingService.kt`):
   - `AudioRecord` at 16 kHz, mono, 16-bit, using the source from `MicMode`;
   - falls back from the chosen source to VOICE_RECOGNITION, then MIC;
   - switches off the phone's NoiseSuppressor, AGC and AEC;
   - writes raw PCM to `recordingsDir`;
   - the stored file is never modified.
2. **Processing:** `pipeline/ProcessingService.kt` runs a queue that calls `transcribe/OnDeviceEngine.transcribe()`.
3. **Transcription chain** (`OnDeviceEngine`):
   1. `SpeechChain` (`transcribe/SpeechChain.kt`): 150 Hz low-cut ×2, `Agc` (max 1000×), compressor (−40 dBFS, 4:1, 10 ms / 200 ms, +15 dB), limiter (−1 dBFS);
   2. Silero VAD (threshold 0.35, min silence 0.5, min speech 0.2, window 512, max speech 20 s);
   3. `normalizeSegment` (each segment to −20 dBFS, at most 1000×);
   4. Whisper (greedy decoding);
   5. `cleanup()`: drops non-speech tags, word and phrase loops, and symbol-only lines.
4. **Model choice:** `transcribe/ModelManager.kt` has the `WhisperModel` enum (BASE, SMALL), downloaded file by file from Hugging Face (`csukuangfj/sherpa-onnx-whisper-<id>`). The Settings screen has a "Speech model" section (`ui/settings/SettingsScreen.kt`); the choice is stored in `settings/SettingsRepository.speechModel`.

## Benchmark results

- **Method:** the same library version (Python sherpa-onnx 2.0.4) running the app's full chain, ported to Python. 18 synthetic clips, scored by word error rate (WER) against the script.
- **Clip sets:**
  - **normal:** room voices 1 m to across the room;
  - **hard:** faint voices at −62 to −74 dBFS under hiss;
  - **real:** room rumble, plus a near speaker with a far one;
  - **tv:** dialogue over music, at −42 to −62 dBFS;
  - noise-only clips, which count invented words ("fake").
- **Noise filter placement:** applied to the raw audio, *before* SpeechChain.

| Model + noise filter | normal | hard | real | tv | **all** | fake | speed (PC) |
|---|---|---|---|---|---|---|---|
| **Parakeet TDT 0.6B v2 int8 + GTCRN** | 6.1% | 39.1% | 32.6% | 6.9% | **18.3%** | 2 | 24× |
| Canary 180M flash int8 + GTCRN | 5.9% | 44.9% | 36.1% | 7.9% | 20.4% | 1 | 15× |
| Whisper small.en + GTCRN | 6.6% | 42.8% | 41.5% | 6.9% | 20.9% | 1 | 2× |
| Parakeet, no filter | 6.9% | 55.8% | 35.7% | 11.4% | 24.0% | 0 | 27× |
| Whisper base.en + DPDFNet | 8.2% | 54.1% | 50.3% | 11.2% | 26.8% | 0 | 18× |
| **Whisper base.en, no filter (today)** | 11.7% | 65.3% | 45.2% | 17.5% | **31.1%** | 0 | 20× |
| Moonshine base, any filter | | | | | 26–32% | 0 | 50–67× |

**Conclusions:**
- **Parakeet + GTCRN** makes about 40% fewer errors than today's setup.
- GTCRN, only 0.5 MB, helps every model. DPDFNet (10 MB) helps less.
- Parakeet with GTCRN invented "Yeah. Okay." on the music-only TV clip.
- Limits: the clips and voices are synthetic, and phone speed is not measured (on the PC, Parakeet runs about as fast as Whisper Base).

**Bug found in Whisper:** the library's default `max_tokens_per_second = 6` truncates fast speech. The library logs "decode stopped at the token limit…". The app uses that default today.

## What to build

1. **Make Parakeet TDT 0.6B v2 (int8) the default speech model.** Keep Whisper Base and Small as options in Settings.
   - Generalize `WhisperModel` into a speech-model type that supports both a Whisper config and a transducer config. In `OfflineModelConfig`, use `transducer = OfflineTransducerModelConfig(encoder, decoder, joiner)`, `tokens`, and `modelType = "nemo_transducer"`.
   - Download the files one by one from `https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/resolve/main/`: `encoder.int8.onnx` (**652 MB**, checked), `decoder.int8.onnx`, `joiner.int8.onnx`, `tokens.txt`. Plan for about 660 MB in total, and update the size text in Settings.
   - Keep the existing download, progress and "in use" handling in `ModelDownloads` and `ModelManager`.
   - Existing users who already have Base: decide whether to switch their default or prompt them. The owner's choice of mode in Settings should win.
2. **Add the GTCRN noise filter** (`gtcrn_simple.onnx`, 0.5 MB, from `https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx`). Bundle it in assets or download it with the model.
   - Apply it to the raw audio before `SpeechChain`, the order the benchmark used.
   - **Long recordings:** do not hand a whole 2-hour file to `OfflineSpeechDenoiser` (that is about 460 MB of floats). Stream it with `OnlineSpeechDenoiser`, or process chunks with overlap and crossfade. Check that the result matches the benchmark's whole-clip processing on the test clips.
3. **If Whisper stays selectable,** raise its token limit so fast speech isn't cut off.
4. **Optional:** guard against short invented lines on music-only audio, such as a very short line in a low-confidence segment. Only do this if it doesn't cost real words.

## How to verify (required before any upload)

The owner insists on testing before uploading.
- **Unit tests:** `./gradlew.bat testDebugUnitTest lintDebug`, with `JAVA_HOME=C:\Data\Projects\.android-tools\jdk-17.0.21.1+2`. Add tests for the model config and the chunked denoising.
- **Emulator:**
  - AVD `convo16` (Android 16, x86_64), SDK in `C:\Data\Projects\.android-tools\sdk`.
  - Build with `assembleDebug -Pemulator`, which adds the x86_64 native libraries.
  - The emulator mic records silence, so test with clips. `bench2.sh` pushes clips into the app and reads the transcripts from its database; it needs `MSYS_NO_PATHCONV=1` in Git Bash.
  - Expect transcripts close to the Python benchmark.
- **Python benchmark** (kept in a lasting folder): `C:\Data\Projects\.asr-bench\`.
  - `venv\` has sherpa-onnx 2.0.4 and numpy;
  - `models\` holds every model tested (about 1.5 GB);
  - `bench\` holds `asrbench.py`, `summarize.py`, the clip generators (`room*.py`), the clip folders, `lines.txt` (the reference script) and `results.json`.
  - Run: `venv\Scripts\python -I bench\asrbench.py models bench\normal bench\hard bench\real bench\tv`, then `summarize.py`. The environment variables `MODELS=` and `DENOISE=` select a subset.

## Rules from the owner

- **No git commands** (commit, push, anything) unless the owner explicitly asks. A push uploads to Play automatically.
- **Use PowerShell** for shell commands; Bash is fine for POSIX scripts.
- **Status updates:** show percentage completion and a table of steps.
- **Plain English.** Diagnose properly before claiming anything works. Don't ask the owner to do USB debugging; use the emulator.
- **Never enter or commit secrets:** keystore, service-account JSON, passwords.

## Considered and not being built now

**Stereo, 48 kHz capture, combined and cleaned before converting to 16 kHz mono.** The theory:
- the two mics, about 15 cm apart, could be aligned and summed (about 2–3 dB better), or the better channel picked for each sentence;
- DPDFNet's 48 kHz model could filter the full-quality audio.

It's unproven. Synthetic clips can't test it; it needs real stereo recordings from the owner's phone. The cost is 11.5 MB a minute raw, and about 3× slower filtering. The owner declined a test-recording and export option for now.

## Separately pending, not part of this task

The Play Console store listing is still a draft, so testers see "net.rka.android (unreviewed)". It can only be sent for review after 10 declarations on the app dashboard are answered: privacy policy, sign-in, ads, content rating, target audience, data safety, government apps, financial features, health, and category and contact. Proposed answers were sent to the owner, who hasn't confirmed them yet. Don't fill them in without the owner's approval.
