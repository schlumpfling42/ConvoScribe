# ConvoScribe

Android app that records a conversation, transcribes it **on the phone** (no
internet needed), and can summarize it, either through any OpenAI-compatible
AI server you choose or with a simple built-in offline summarizer.

## What it does

- **Conversation list:** the home screen lists your conversations, newest
  first, with a record button docked at the bottom.
- **Record:** a foreground service records 16 kHz mono audio straight to disk,
  so hours-long recordings are fine. The recording screen has pause/resume,
  bookmarks and a level meter. A notification with a Stop button stays up
  while recording.
- **Room pickup:** automatic gain and a more sensitive speech detector help
  pick up quiet voices across a room.
- **Transcribe (offline):** [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
  with Whisper. Pick the model in **Settings**:
  - **Base** (~160 MB, default): good balance of speed and accuracy.
  - **Small** (~375 MB): more accurate, slower.

  Silero voice detection cuts the audio into speech segments, skips silence,
  and timestamps each line: `[1:23] text`.
- **Background processing:** transcription and summaries run in a background
  service and keep going when you close the app or turn off the screen. A
  notification shows progress.
- **Conversation screen:** *Summary* and *Transcript* tabs, plus playback of
  the recording. You can rename, share, re-summarize, or re-transcribe with
  the other model.
- **Summarize:** summary, action items and key points.
  - With an AI server set up in **Settings** (base URL + API key + model), the
    transcript text is sent there. Long transcripts are split into parts and
    merged.
  - Without one, or when the server fails, an offline summarizer is used. The
    app always says which was used and why.
- **Transcribe only** never uses the network (apart from the model download).

The first transcription downloads the chosen speech model once (Base ~160 MB,
Small ~375 MB, from Hugging Face, plus a small voice-detection file from GitHub). After that, transcription works in
airplane mode.

## Limits to know

- English only.
- No speaker labels ("Speaker 1/2") yet. sherpa-onnx can do this, but it isn't
  wired in.
- Roughly 1-3 minutes of processing per 10 minutes of speech on a mid-range
  phone (Small is slower). This is an estimate and hasn't been measured.
- Audio is kept at about 115 MB per hour in the app's own storage until you
  delete the conversation. Uninstalling also deletes it.
- 64-bit ARM (arm64) phones only (practically every phone since ~2017).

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
   - Foreground service declaration: the app now uses two types, so declare
     both in Play Console:
     - **Microphone** (recording): "Records a conversation the user started,
       with a visible notification and a Stop button."
     - **Media processing** (background transcription): "Turns the user's own
       recording into text on the device, with a progress notification."

     The app also declares dataSync for Android 14 and below, where media
     processing doesn't exist yet.
8. Roll out the release, open the tester **opt-in link** on your phone, accept,
   and install ConvoScribe from the Play Store.

**Updates:** push a change. The build numbers each run higher automatically, so
download the new `app-release.aab` and upload it as a new internal-testing
release, or set up the automatic upload below. The 512×512 store icon is in
`store/icon-512.png`.

### Automatic upload to Play

Once this is set up, every push to `main` uploads the new bundle to internal
testing by itself, and your phone gets the update from the Play Store. The
first upload must be done by hand (already done for `net.rka.android`).

1. **Google Cloud:** open
   [console.cloud.google.com](https://console.cloud.google.com), create a
   project (any name), then search for **Google Play Android Developer API**
   and click **Enable**.
2. **Service account:** IAM & Admin → **Service accounts** → **Create service
   account**. Name it e.g. `convoscribe-upload`, skip the optional role steps,
   then **Done**. Copy its email address (ends in `iam.gserviceaccount.com`).
3. **Key:** open the service account → **Keys** → **Add key** → **Create new
   key** → **JSON**. A `.json` file downloads. Treat it like a password.
4. **Play Console:** **Users and permissions** → **Invite new users** → paste
   the service account email → **App permissions** → add ConvoScribe → tick
   **Release apps to testing tracks** (under Releases) → **Invite user** /
   **Send invite**. It can take a few minutes to become active.
5. **GitHub secret:** repo → Settings → Secrets and variables → Actions →
   **New repository secret**, name `PLAY_SERVICE_ACCOUNT_JSON`, value = the
   whole content of the `.json` file. Then delete the downloaded file (you can
   create a new key any time).

The upload step is skipped, with a note in the build log, while the secret is
missing. If it fails with a permission error, wait a few minutes after step 4
and re-run the build.

The app ID on Play is `net.rka.android`. It can't be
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

Main code is in `app/src/main/java/com/example/convoscribe/`:

```
record/       recording service and state
transcribe/   sherpa-onnx Whisper + Silero VAD, model download
summary/      OpenAI-compatible engine, offline fallback, router, chunker
settings/     settings screen, storage, Keystore encryption
```

Screens (conversation list, recording, conversation, Settings) are Compose.
Conversations are stored in a Room database, and a background service does the
transcribing and summarizing.
