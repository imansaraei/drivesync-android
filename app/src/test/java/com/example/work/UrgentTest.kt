package com.example.work

import com.example.data.model.Recording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class UrgentTest {
    private val rec = Recording(
        mediaId = 1, displayName = "Voice 001.m4a", relativePath = "R/", mimeType = "audio/mp4",
        sizeBytes = 1, durationMs = 5_430_000, dateAddedSec = 1_763_649_120, // 2025-11-20 14:32 UTC
    )

    @Test
    fun `names carry the recording time and each part's span`() {
        assertEquals("2025-11-20 14-32 Voice 001", Urgent.folderName(rec.dateAddedSec * 1000, rec.displayName, TimeZone.getTimeZone("UTC")))
        assertEquals("Voice 001 - Part 2 of 3 (45:10-1:30:20).m4a", Urgent.partName(rec.displayName, 2, 3, 2_710_000, 5_420_000, "m4a"))
        assertEquals("0:05", Urgent.clock(5_999))
        assertEquals("audio/mp4", Urgent.mimeFor("M4A"))
    }

    @Test
    fun `the Doc has the Gemini link and prompt, and the next-part prompt only when split`() {
        val one = Urgent.docMarkdown(rec, "f", listOf(Urgent.PartLink("Voice 001.m4a", "https://drive/a", 0)))
        assertTrue(one.contains(Urgent.GEMINI_URL))
        assertTrue(one.contains("Transcribe this recording verbatim."))
        assertTrue(one.contains("[Voice 001.m4a](https://drive/a)"))
        assertFalse(one.contains("Prompt for the next part"))

        val two = Urgent.docMarkdown(rec, "f", listOf(Urgent.PartLink("p1", null, 0), Urgent.PartLink("p2", null, 1)))
        assertTrue(two.contains("Prompt for the next part"))
        assertTrue(two.contains("attach Part 1"))
    }
}
