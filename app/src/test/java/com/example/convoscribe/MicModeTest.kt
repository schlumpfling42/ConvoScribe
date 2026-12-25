package com.example.convoscribe

import android.media.MediaRecorder.AudioSource
import com.example.convoscribe.record.MicMode
import org.junit.Assert.assertEquals
import org.junit.Test

class MicModeTest {
    @Test fun defaultIsVideo() {
        assertEquals(MicMode.CAMCORDER, MicMode.fromId(null))
        assertEquals(MicMode.CAMCORDER, MicMode.fromId("nonsense"))
        assertEquals(MicMode.RAW, MicMode.fromId("raw"))
    }

    @Test fun rawFirstThenFallbacks() {
        assertEquals(
            listOf(AudioSource.UNPROCESSED, AudioSource.VOICE_RECOGNITION, AudioSource.MIC),
            MicMode.sourcesToTry(MicMode.RAW),
        )
    }

    @Test fun chosenModeFirstThenFallbacks() {
        assertEquals(
            listOf(AudioSource.CAMCORDER, AudioSource.VOICE_RECOGNITION, AudioSource.MIC),
            MicMode.sourcesToTry(MicMode.CAMCORDER),
        )
        assertEquals(
            listOf(AudioSource.MIC, AudioSource.VOICE_RECOGNITION),
            MicMode.sourcesToTry(MicMode.STANDARD),
        )
    }
}
