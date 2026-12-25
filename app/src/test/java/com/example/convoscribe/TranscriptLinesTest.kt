package com.example.convoscribe

import com.example.convoscribe.data.Conversation
import com.example.convoscribe.data.Status
import com.example.convoscribe.pipeline.ProcessingJob
import com.example.convoscribe.pipeline.afterCancel
import com.example.convoscribe.pipeline.afterError
import com.example.convoscribe.pipeline.afterTranscript
import com.example.convoscribe.pipeline.forEnqueue
import com.example.convoscribe.pipeline.modelFor
import com.example.convoscribe.pipeline.noAudio
import com.example.convoscribe.transcribe.WhisperModel
import com.example.convoscribe.ui.detail.TranscriptLine
import com.example.convoscribe.ui.detail.MAX_SHARE_CHARS
import com.example.convoscribe.ui.detail.limitShareText
import com.example.convoscribe.ui.detail.parseTranscript
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranscriptLinesTest {
    @Test fun `parses minute and hour stamps`() {
        assertEquals(
            listOf(TranscriptLine(5000, "Hi"), TranscriptLine(3723000, "Later")),
            parseTranscript("[0:05] Hi\n[1:02:03] Later"),
        )
    }

    @Test fun `text without a stamp starts at zero`() {
        assertEquals(listOf(TranscriptLine(0, "no stamp")), parseTranscript("no stamp"))
    }

    @Test fun `unstamped lines attach to the previous time and blanks are skipped`() {
        assertEquals(
            listOf(TranscriptLine(65000, "a"), TranscriptLine(65000, "b")),
            parseTranscript("[1:05] a\n\nb\n"),
        )
        assertEquals(emptyList<TranscriptLine>(), parseTranscript(""))
    }
}

class RequestedModelTest {
    private fun conv(requested: String? = null) = Conversation(
        id = 1, title = "t", createdAt = 0, audioPath = "/a.pcm", status = Status.DONE,
        wantSummary = false, transcript = "[0:00] old", requestedModel = requested,
    )

    @Test fun `requested model wins over settings and bad ids fall back to settings`() {
        assertEquals(WhisperModel.SMALL, modelFor(conv("small.en"), WhisperModel.BASE))
        assertEquals(WhisperModel.BASE, modelFor(conv(null), WhisperModel.BASE))
        assertEquals(WhisperModel.SMALL, modelFor(conv("nonsense"), WhisperModel.SMALL))
    }

    @Test fun `retranscribe stores the requested model, try again keeps it`() {
        val q = forEnqueue(conv(), ProcessingJob.RETRANSCRIBE, WhisperModel.SMALL)!!
        assertEquals("small.en", q.requestedModel)
        assertEquals("small.en", forEnqueue(conv("small.en"), ProcessingJob.TRANSCRIBE)!!.requestedModel)
        assertNull(forEnqueue(conv(), ProcessingJob.RETRANSCRIBE)!!.requestedModel)
    }

    @Test fun `requested model is cleared on success or cancel but kept on error`() {
        val running = conv("small.en").copy(status = Status.TRANSCRIBING, pendingRetranscribe = true)
        assertNull(afterTranscript(running, "[0:00] new", "small.en").requestedModel)
        assertEquals("small.en", afterError(running, IOException("x")).requestedModel)
        assertNull(afterCancel(running).requestedModel)
        assertNull(noAudio(running).requestedModel)
    }
}

class ShareLimitTest {
    @Test fun `short text is shared unchanged`() {
        assertEquals("hello", limitShareText("hello"))
        assertEquals("a".repeat(MAX_SHARE_CHARS), limitShareText("a".repeat(MAX_SHARE_CHARS)))
    }

    @Test fun `long text is cut and says so`() {
        val r = limitShareText("a".repeat(MAX_SHARE_CHARS + 500))
        assertEquals("a".repeat(MAX_SHARE_CHARS) + "\n… (transcript shortened)", r)
    }
}
