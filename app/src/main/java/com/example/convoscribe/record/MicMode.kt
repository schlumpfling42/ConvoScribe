package com.example.convoscribe.record

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder

/**
 * Which Android microphone mode to record with. Phones run their own speech
 * processing inside some modes (in the audio hardware, out of the app's reach),
 * and that processing removes sound from across the room, such as a TV.
 */
enum class MicMode(val id: String, val label: String, val description: String, val source: Int) {
    RAW(
        "raw", "Unprocessed",
        "Raw sound from the mic, nothing removed. Best for voices across the room.",
        MediaRecorder.AudioSource.UNPROCESSED,
    ),
    VOICE(
        "voice", "Voice recognition",
        "The phone's speech mode. Can drop distant voices and TV sound on some phones.",
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
    ),
    CAMCORDER(
        "camcorder", "Video",
        "The mode the camera uses for video. Often uses several mics.",
        MediaRecorder.AudioSource.CAMCORDER,
    ),
    STANDARD(
        "mic", "Standard",
        "The phone's default mic mode.",
        MediaRecorder.AudioSource.MIC,
    );

    companion object {
        val DEFAULT = RAW
        fun fromId(id: String?): MicMode = entries.firstOrNull { it.id == id } ?: DEFAULT

        /** Android says whether a phone really supports the Unprocessed mode. */
        fun rawSupported(context: Context): Boolean =
            (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"

        /**
         * The sources to try, in order: the chosen one first, then safe fallbacks. Unprocessed
         * is tried even on phones that don't advertise it: many accept it anyway, and one
         * that refuses just falls through to Voice recognition.
         */
        fun sourcesToTry(chosen: MicMode): List<Int> = buildList {
            add(chosen.source)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            add(MediaRecorder.AudioSource.MIC)
        }.distinct()
    }
}
