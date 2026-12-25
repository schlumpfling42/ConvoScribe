package com.example.convoscribe

import com.example.convoscribe.summary.ExtractiveEngine
import com.example.convoscribe.summary.OpenAiProtocol
import com.example.convoscribe.summary.TextChunker
import com.example.convoscribe.transcribe.OnDeviceEngine
import com.example.convoscribe.transcribe.Pcm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PcmTest {
    @Test fun `little-endian 16-bit samples convert to floats`() {
        // 0x0000 = 0, 0x7FFF = max, 0x8000 = min, 0x4000 = 0.5
        val bytes = byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte(), 0x00, 0x40)
        val out = FloatArray(4)
        assertEquals(4, Pcm.toFloats(bytes, bytes.size, out))
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(32767f / 32768f, out[1], 1e-6f)
        assertEquals(-1f, out[2], 1e-6f)
        assertEquals(0.5f, out[3], 1e-6f)
    }

    @Test fun `windows are full size and the last one is zero padded`() {
        val f = File.createTempFile("pcm", ".pcm").apply { deleteOnExit() }
        f.writeBytes(ByteArray(2 * 1000) { if (it % 2 == 1) 0x40 else 0 }) // 1000 samples of 0.5
        val windows = mutableListOf<FloatArray>()
        Pcm.forEachWindow(f, 512) { windows += it }
        assertEquals(2, windows.size)
        assertTrue(windows.all { it.size == 512 })
        assertEquals(0.5f, windows[1][487], 1e-6f)  // sample 999
        assertEquals(0f, windows[1][488], 1e-6f)    // padding
    }

    @Test fun `time formatting`() {
        assertEquals("0:00", Pcm.formatTime(0, 16_000))
        assertEquals("1:05", Pcm.formatTime(65L * 16_000, 16_000))
        assertEquals("1:00:01", Pcm.formatTime(3601L * 16_000, 16_000))
    }

    @Test fun `whisper non-speech tags are dropped`() {
        assertEquals("", OnDeviceEngine.cleanup(" [BLANK_AUDIO] "))
        assertEquals("", OnDeviceEngine.cleanup("(music)"))
        assertEquals("Hello there.", OnDeviceEngine.cleanup(" Hello there. "))
        assertEquals("", OnDeviceEngine.cleanup("*unintelligible*"))
        assertEquals("and the plan", OnDeviceEngine.cleanup("and and and and and the plan"))
        assertEquals("Great. Next time I will send it.", OnDeviceEngine.cleanup("Great. Next time I will send it. Great. Next time I will send it. Great. Next time I will send it."))
        assertEquals("We had a very very good day.", OnDeviceEngine.cleanup("We had a very very good day."))
    }
}

class OpenAiProtocolTest {
    @Test fun `request escapes the transcript and sets json mode`() {
        val body = OpenAiProtocol.chatRequest("m", "sys", "He said \"hi\"\nthen left", jsonMode = true)
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals("m", obj["model"]!!.jsonPrimitive.content)
        assertEquals("He said \"hi\"\nthen left",
            obj["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("json_object", obj["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertNull(Json.parseToJsonElement(OpenAiProtocol.chatRequest("m", "s", "u", false))
            .jsonObject["response_format"])
    }

    @Test fun `content is read from the chat completion envelope`() {
        val resp = """{"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":"hello"}}]}"""
        assertEquals("hello", OpenAiProtocol.parseContent(resp))
    }

    @Test fun `summary parses from fenced json with surrounding text`() {
        val content = "Sure!\n```json\n{\"summary\":\"We met.\",\"action_items\":[\"Ann sends the deck\"]," +
            "\"key_points\":[\"Budget ok\",\"Launch in May\"]}\n```"
        val s = OpenAiProtocol.parseSummary(content)
        assertNotNull(s)
        assertEquals("We met.", s!!.summary)
        assertEquals(listOf("Ann sends the deck"), s.actionItems)
        assertEquals(2, s.keyPoints.size)
    }

    @Test fun `plain text answer is not mistaken for json`() {
        assertNull(OpenAiProtocol.parseSummary("Just a plain summary without braces."))
    }

    @Test fun `summary title is parsed`() {
        val s = OpenAiProtocol.parseSummary(
            """{"title":"Budget review","summary":"We met.","action_items":[],"key_points":[]}"""
        )
        assertEquals("Budget review", s!!.title)
        assertNull(OpenAiProtocol.parseSummary("""{"summary":"We met."}""")!!.title)
    }

    @Test fun `model ids are listed`() {
        val ids = OpenAiProtocol.parseModelIds("""{"object":"list","data":[{"id":"a"},{"id":"b"}]}""")
        assertEquals(listOf("a", "b"), ids)
    }
}

class TextChunkerTest {
    @Test fun `short text is one chunk`() {
        assertEquals(listOf("abc"), TextChunker.chunk("abc", 100))
    }

    @Test fun `long text is split at line breaks and every chunk fits`() {
        val text = (1..200).joinToString("\n") { "[0:%02d] This is line number $it of the meeting.".format(it % 60) }
        val chunks = TextChunker.chunk(text, 1000)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 1000 })
        assertEquals(text.lines().size, chunks.sumOf { it.lines().size })
    }

    @Test fun `a single huge line is still split`() {
        val chunks = TextChunker.chunk("x".repeat(2500), 1000)
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.length <= 1000 })
    }
}

class ExtractiveEngineTest {
    private val transcript = """
        [0:01] Welcome everyone, today we are planning the product launch for the new app.
        [0:09] The launch date for the new app is the fifteenth of May if testing goes well.
        [0:15] Marketing needs the launch materials ready two weeks before that date.
        [0:22] Ann will send the updated launch budget to the whole team by Friday.
        [0:30] I had a sandwich for lunch and it was quite nice actually.
        [0:36] Testing of the new app still has three open bugs that block the launch.
        [0:44] We should fix those bugs first and then confirm the launch date.
        [0:52] Okay, that is everything for today, thanks for joining the meeting.
    """.trimIndent()

    @Test fun `picks on-topic sentences and finds action items`() {
        val s = ExtractiveEngine(maxSentences = 3).summarizeText(transcript)
        assertTrue(s.summary.isNotBlank())
        assertTrue("timestamps removed", !s.summary.contains("[0:"))
        assertTrue("off-topic sentence skipped", !s.summary.contains("sandwich"))
        assertTrue(s.actionItems.any { it.startsWith("Ann will send") })
        assertTrue(s.actionItems.any { it.startsWith("We should fix") })
    }

    @Test fun `empty transcript does not crash`() {
        val s = ExtractiveEngine().summarizeText("")
        assertEquals("", s.summary)
    }
}
