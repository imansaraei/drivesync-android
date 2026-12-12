package com.example.ai

import com.example.net.HttpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FailoverNotesEngineTest {

    private val info = RecordingInfo("Voice 001.m4a", 0L, 1000L)

    private class Fake(private val name: String, private val failWith: Int? = null) : NotesEngine {
        var calls = 0
        override suspend fun transcribe(input: AudioInput, resumeState: String?, saveResumeState: suspend (String?) -> Unit) =
            error("unused")

        override suspend fun summarize(transcript: String, prompt: String, info: RecordingInfo): MeetingNotes {
            calls++
            failWith?.let { throw HttpException(it, "", name) }
            return MeetingNotes.fromMarkdown("# $name\n\nbody")
        }
    }

    private fun summarize(engine: NotesEngine) = runBlocking { engine.summarize("t", "p", info).title }

    @Test
    fun `main key is used while it works`() {
        val main = Fake("main"); val backup = Fake("backup")
        val engine = FailoverNotesEngine(main, backup)
        assertEquals("main", summarize(engine))
        assertFalse(engine.usingBackup)
        assertEquals(0, backup.calls)
    }

    @Test
    fun `429 on the main key switches to the backup for the rest of the run`() {
        val main = Fake("main", failWith = 429); val backup = Fake("backup")
        val engine = FailoverNotesEngine(main, backup)
        assertEquals("backup", summarize(engine))
        assertEquals("backup", summarize(engine))
        assertTrue(engine.usingBackup)
        assertEquals(1, main.calls)
    }

    @Test
    fun `other errors and a missing backup keep the original failure`() {
        for ((engine, code) in listOf(FailoverNotesEngine(Fake("main", 500), Fake("backup")) to 500,
                FailoverNotesEngine(Fake("main", 429), null) to 429)) {
            try {
                summarize(engine); fail("expected HttpException")
            } catch (e: HttpException) {
                assertEquals(code, e.code)
                assertFalse(engine.usingBackup)
            }
        }
    }
}
