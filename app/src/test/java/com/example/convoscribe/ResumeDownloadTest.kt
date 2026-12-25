package com.example.convoscribe

import com.example.convoscribe.transcribe.ModelManager
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ResumeDownloadTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val full = ByteArray(200_000) { (it * 31 % 251).toByte() }
    private lateinit var dir: File

    @Before fun setUp() { server.start(); dir = Files.createTempDirectory("dl").toFile() }
    @After fun tearDown() { server.shutdown(); dir.deleteRecursively() }

    @Test fun resumesAfterThePartAlreadyThere() = runTest {
        val part = File(dir, "encoder.onnx.part").apply { writeBytes(full.copyOfRange(0, 150_000)) }
        server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(full, 150_000, 50_000)))
        var last = 0L to 0L
        ModelManager.downloadResuming(client, server.url("/f").toString(), part, "encoder.onnx") { d, t -> last = d to t }
        assertEquals("bytes=150000-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(full, part.readBytes())
        assertEquals(200_000L to 200_000L, last) // progress counts the bytes already there
    }

    @Test fun startsOverWhenServerIgnoresRange() = runTest {
        val part = File(dir, "x.part").apply { writeBytes(ByteArray(1000) { 9 }) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(full)))
        ModelManager.downloadResuming(client, server.url("/f").toString(), part, "x") { _, _ -> }
        assertArrayEquals(full, part.readBytes())
    }

    @Test fun freshDownloadSendsNoRange() = runTest {
        val part = File(dir, "y.part")
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(full)))
        ModelManager.downloadResuming(client, server.url("/f").toString(), part, "y") { _, _ -> }
        assertNull(server.takeRequest().getHeader("Range"))
        assertArrayEquals(full, part.readBytes())
    }

    @Test fun rangeNotSatisfiableDeletesPartAndFails() = runTest {
        val part = File(dir, "z.part").apply { writeBytes(ByteArray(10)) }
        server.enqueue(MockResponse().setResponseCode(416))
        val e = runCatching { ModelManager.downloadResuming(client, server.url("/f").toString(), part, "z") { _, _ -> } }.exceptionOrNull()
        assertTrue(e is IOException)
        assertTrue(!part.exists()) // the next attempt starts clean
    }
}
