# ConvoScribe privacy policy

_Last updated: 24 December 2026_

ConvoScribe records conversations, turns them into text, and can summarize
them. This page explains what happens to that data.

## What stays on your phone

- **Audio recordings, transcripts and summaries** are saved only in the app's
  private storage on your phone. They stay there until you delete the
  conversation. Recordings are never uploaded anywhere.
- **Transcription** (speech to text) runs entirely on your phone.
- **Playback** of a recording is local too. Nothing is streamed or sent.
- **Settings**, including the API key you may enter, are stored only on your
  phone. The API key is encrypted with a key held in the Android Keystore.

Uninstalling the app deletes all of this. The app has no account, no
analytics, no ads, and no crash reporting.

## What can leave your phone

- **AI summaries (optional, off by default).** Only if you enter an AI server
  in Settings and have a conversation summarized (or re-summarized), the
  transcript text is sent to that server to make the summary. You choose the
  server: for example OpenAI, or a server on your own computer. What happens to
  the text there is governed by that server operator's own privacy policy.
  Audio is never sent, only the text.
- **Speech model download.** On first use, the app downloads its speech
  recognition model (Base or Small) from Hugging Face (huggingface.co), and a
  small voice-detection file from GitHub (github.com). Only model files are
  downloaded and nothing is uploaded. These are ordinary file downloads, and
  those sites see your IP address as with any download.

## Permissions

- **Microphone:** to record conversations, only while you are recording.
  A notification is shown the whole time.
- **Notifications:** to show the recording notification and the progress of
  background transcription.
- **Internet:** for the model download and the optional AI summaries.

## Children

ConvoScribe is not directed at children.

## Contact

Questions: open an issue at https://github.com/schlumpfling42/ConvoScribe/issues
