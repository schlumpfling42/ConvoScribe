# ConvoScribe privacy policy

_Last updated: 24 December 2026_

ConvoScribe records conversations, turns them into text, and can summarize
them. This page explains what happens to that data.

## What stays on your phone

- **Audio recordings** are saved only in the app's private storage on your
  phone. They are never uploaded anywhere.
- **Transcription** (speech to text) runs entirely on your phone.
  Transcripts are saved only in the app's private storage.
- **Settings**, including the API key you may enter, are stored only on your
  phone. The API key is encrypted with a key held in the Android Keystore.

Uninstalling the app deletes all of this. The app has no account, no
analytics, no ads, and no crash reporting.

## What can leave your phone

- **AI summaries (optional, off by default).** Only if you enter an AI server
  in Settings and choose "Transcribe + summarize" (or "Summarize last"), the
  transcript text is sent to that server to make the summary. You choose the
  server: for example OpenAI, or a server on your own computer. What happens to
  the text there is governed by that server operator's own privacy policy.
  Audio is never sent, only the text.
- **Speech model download.** On first use, the app downloads its speech
  recognition model from Hugging Face (huggingface.co) and GitHub (github.com).
  These are ordinary file downloads. No personal data is sent, but those sites
  see your IP address as with any download.

## Permissions

- **Microphone:** to record conversations, only while you are recording.
  A notification is shown the whole time.
- **Notifications:** to show that recording notification.
- **Internet:** for the model download and the optional AI summaries.

## Children

ConvoScribe is not directed at children.

## Contact

Questions: open an issue at https://github.com/schlumpfling42/ConvoScribe/issues
