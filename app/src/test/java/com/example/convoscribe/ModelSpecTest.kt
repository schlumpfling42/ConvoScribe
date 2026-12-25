package com.example.convoscribe

import com.example.convoscribe.transcribe.SpeechModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecTest {
    @Test
    fun smallFilesAndUrls() {
        val files = SpeechModel.SMALL.files()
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
        assertEquals("base.en", SpeechModel.BASE.id)
        assertEquals(3, SpeechModel.BASE.files().size)
        assertEquals("whisper-base.en", SpeechModel.BASE.folder) // existing downloads stay valid
        assertEquals(SpeechModel.BASE, SpeechModel.fromId("base.en"))
    }

    @Test
    fun parakeetIsDefaultWithFourFiles() {
        assertEquals(SpeechModel.PARAKEET, SpeechModel.DEFAULT)
        assertEquals(SpeechModel.PARAKEET, SpeechModel.fromId(null))
        assertEquals(SpeechModel.PARAKEET, SpeechModel.fromId("nonsense"))
        assertEquals(SpeechModel.PARAKEET, SpeechModel.entries.first()) // listed first in Settings
        val files = SpeechModel.PARAKEET.files()
        assertEquals(
            listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
            files.map { it.first },
        )
        files.forEach {
            assertTrue(it.second, it.second.startsWith(
                "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/resolve/main/"))
        }
        assertEquals("parakeet-tdt-0.6b-v2", SpeechModel.PARAKEET.folder)
        assertEquals(SpeechModel.Kind.TRANSDUCER, SpeechModel.PARAKEET.kind)
    }
}
