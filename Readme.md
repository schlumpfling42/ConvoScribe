# ConvoScribe

Android app that records a conversation, transcribes it **on the phone** (no
internet needed), and can summarize it, either through any OpenAI-compatible
AI server you choose or with a simple built-in offline summarizer.

## What it does

- **Record:** foreground service, 16 kHz mono, written straight to disk, so
  hours-long recordings are fine. A notification with a Stop button stays up
  while recording.
- **Transcribe (offline):** [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
  v2.0.4 with Whisper tiny.en. Silero voice detection cuts the audio into
  speech segments (Whisper only handles 30 s at a time), skips silence, and
  timestamps each line: `[1:23] text`.
- **Summarize:** summary, action items and key points.
  - With an AI server set up in **Settings** (base URL + API key + model), the
    transcript text is sent there. Long transcripts are split into parts and
    merged.
  - Without one, or when the server fails, an offline summarizer is used. The
    app always says which was used and why.
- **Two modes:** *Transcribe only* never uses the network (apart from the
  one-time model download), or *Transcribe + summarize*.
- **Summarize last:** re-runs the summary on the saved transcript, e.g. after
  fixing the server settings, without transcribing again.
- **Share** sends the result to any app.

The first transcription downloads the speech model once (~104 MB, from Hugging
Face and GitHub). After that, transcription works in airplane mode.

## Limits to know

- English only (Whisper tiny.en). Other languages need a different model in
  `ModelManager.kt` / `OnDeviceEngine.kt`.
- No speaker labels ("Speaker 1/2") yet. sherpa-onnx can do this, but it isn't
  wired in.
- Transcription runs while the app is open. The screen is kept on during
  processing, so don't switch away for a long recording.
- Roughly 1–3 minutes of processing per 10 minutes of speech on a mid-range
  phone. This is an estimate and hasn't been measured.
- Recordings are raw `.pcm` files (~115 MB per hour) in the app's own storage,
  `Android/data/com.example.convoscribe/files/recordings/`. Uninstalling deletes
  them.
- 64-bit ARM phones only (practically every phone since ~2017).

## Build it with GitHub Actions (no Android Studio needed)

1. Upload this whole folder to your GitHub repo, keeping the folder structure,
   including `.github/` and `gradle/`. Without git: on the repo page choose
   **Add file → Upload files** and drag the *contents* of this folder in.
   No file here is over GitHub's 25 MB web-upload limit. The 58 MB
   sherpa-onnx library is downloaded by the build itself and checked against a
   SHA-256 hash.
2. Open the repo's **Actions** tab. The **Build APK** workflow runs on every
   push to `main`/`master`, or start it with **Run workflow**. It runs the unit
   tests, then builds the app.
3. When it's green, open the run and download **ConvoScribe-debug-apk** from
   *Artifacts*. Unzip it to get `app-debug.apk`.
4. Copy it to your phone and open it. Android will ask you to allow installing
   apps from that source.

## Install through Google Play (internal testing)

Use this when your phone blocks APK installs, for example with Advanced
Protection turned on. Only testers you invite can see the app.

**One-time setup**

1. **Create your signing key** on your PC: `.\tools\create-upload-key.ps1`.
   It asks you to choose a password, and creates `convoscribe-upload.jks` in
   your user folder. Back up that file and its password, and never commit them.
2. **Add two GitHub secrets:** repo → Settings → Secrets and variables →
   Actions → New repository secret:
   - `CONVOSCRIBE_KEYSTORE_BASE64`: the content of `convoscribe-upload.jks.base64.txt`
   - `CONVOSCRIBE_STORE_PASSWORD`: your key password

   Then delete the `.base64.txt` file.
3. **Run the build** (Actions → Build APK → Run workflow). The run now also
   produces **ConvoScribe-play-bundle**, which contains `app-release.aab`.
4. **Create a Google Play developer account** at
   https://play.google.com/console. This costs $25 once and includes identity
   verification.
5. In Play Console, choose **Create app**: name it ConvoScribe, select App and
   Free, then accept the declarations.
6. **Testing → Internal testing**: create an email list of testers with your own
   Google account, then **Create new release** and upload `app-release.aab`.
   Accept *Play App Signing* when asked: Google keeps the final signing key and
   your key only proves uploads come from you.
7. Fill in what the console marks as required under **App content**. Answers
   for this app:
   - Privacy policy URL: `https://github.com/schlumpfling42/ConvoScribe/blob/main/PRIVACY.md`
   - Ads: none. Target audience: 18+. Data safety: no data collected or
     shared by the app itself, but mention that transcript text goes to a
     server *you* configure if you enable AI summaries.
   - Foreground service (microphone): "Records a conversation the user started,
     with a visible notification and a Stop button."
8. Roll out the release, open the tester **opt-in link** on your phone, accept,
   and install ConvoScribe from the Play Store.

**Updates:** push a change. The build numbers each run higher automatically, so
download the new `app-release.aab` and upload it as a new internal-testing
release. The 512×512 store icon is in `store/icon-512.png`.

The app ID on Play is `io.github.schlumpfling42.convoscribe`. It can't be
changed after the first upload.

## Or build it locally

Open the folder in Android Studio and press Run, or from a terminal:

```
./gradlew assembleDebug        (Windows: gradlew.bat assembleDebug)
```

This needs JDK 17+ and the Android SDK (API 36).

## Using an AI server

Settings → base URL, API key, model → **Test connection** → **Save**.

| Server | Base URL | API key | Model example |
|---|---|---|---|
| OpenAI | `https://api.openai.com/v1` | required | `gpt-4o-mini` |
| Ollama on your PC | `http://<PC's IP address>:11434/v1` | blank | `llama3.1` |
| LM Studio on your PC | `http://<PC's IP address>:1234/v1` | blank | the loaded model's id |
| OpenRouter | `https://openrouter.ai/api/v1` | required | `openai/gpt-4o-mini` |

For a server on your PC, the phone must be on the same Wi-Fi, and the server
must listen on the network, not just localhost. For Ollama, set
`OLLAMA_HOST=0.0.0.0` before starting it. The API key is encrypted with a key
stored in the Android Keystore.

## Project layout

```
app/src/main/java/com/example/convoscribe/
├── MainActivity.kt              screen: mode, record/stop, status, result
├── pipeline/MainViewModel.kt    transcribe → cache .txt → summarize
├── record/RecordingService.kt   foreground recording service + state
├── transcribe/
│   ├── OnDeviceEngine.kt        sherpa-onnx Whisper + Silero VAD
│   ├── ModelManager.kt          one-time model download
│   └── Pcm.kt                   PCM reading helpers
├── summary/
│   ├── OpenAiCompatEngine.kt    any OpenAI-compatible server
│   ├── OpenAiProtocol.kt        request/response JSON (unit-tested)
│   ├── ExtractiveEngine.kt      offline fallback summarizer
│   ├── SummaryRouter.kt         picks remote or offline, explains fallbacks
│   └── TextChunker.kt           splits long transcripts
└── settings/                    settings screen, storage, Keystore encryption
```
