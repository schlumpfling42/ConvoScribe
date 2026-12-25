package com.example.convoscribe

import com.example.convoscribe.transcribe.WhisperModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecTest {
    @Test
    fun smallFilesAndUrls() {
        val files = WhisperModel.SMALL.files()
        assertEquals(
            listOf("small.en-encoder.int8.onnx", "small.en-decoder.int8.onnx", "small.en-tokens.txt"),
            files.map { it.first },
        )
        files.forEach {
            assertTrue(it.second.startsWith("https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small.en/resolve/main/"))
        }
    }

    @Test
    fun baseSpec() {
        assertEquals("base.en", WhisperModel.BASE.id)
        assertEquals(3, WhisperModel.BASE.files().size)
        assertEquals(WhisperModel.BASE, WhisperModel.fromId("nonsense"))
    }
}
