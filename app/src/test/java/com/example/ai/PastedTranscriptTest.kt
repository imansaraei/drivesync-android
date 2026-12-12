package com.example.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class PastedTranscriptTest {
    @Test
    fun `drops Gemini's chat before and after a timestamped transcript`() {
        val pasted = """
            Sure! Here's the verbatim transcript of your recording:

            ## Transcript

            **[00:00] Speaker 1:** سلام، let's start.

            **[00:12] Speaker 2:** Is the budget ready?
            It should be.

            ---

            Would you like me to summarize this conversation?
        """.trimIndent()
        assertEquals(
            "**[00:00] Speaker 1:** سلام، let's start.\n\n**[00:12] Speaker 2:** Is the budget ready?\nIt should be.",
            PastedTranscript.clean(pasted),
        )
    }

    @Test
    fun `without timestamps only clear chat is removed`() {
        val pasted = "```\nHere is the transcript:\n\nWe met on Monday.\n\nWhat did we decide?\n\nLet me know if you need anything else.\n```"
        assertEquals("We met on Monday.\n\nWhat did we decide?", PastedTranscript.clean(pasted))
    }

    @Test
    fun `a clean transcript is left as it is`() {
        val text = "**[00:00] Speaker 1:** Hello.\n\n**[00:05] Speaker 2:** Hi?"
        assertEquals(text, PastedTranscript.clean(text))
    }
}
