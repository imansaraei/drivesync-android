package com.example.ai

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric for a real org.json implementation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotesParsingTest {

    private val notesJson = """
        {"title":"Q4 roadmap sync","summary":"We agreed on the Q4 scope.",
         "keyPoints":["Scope fixed","", "Hiring paused"],
         "decisions":["Ship v2 in November"],
         "actionItems":[{"task":"Draft launch plan","owner":"Sam","due":"Friday"},{"task":"Book venue"},{"task":""}],
         "transcript":"**[00:00] Speaker 1:** Hello"}
    """.trimIndent()

    private fun response(text: String, finish: String = "STOP") = JSONObject()
        .put("candidates", JSONArray().put(JSONObject()
            .put("finishReason", finish)
            .put("content", JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", "thinking...").put("thought", true))
                .put(JSONObject().put("text", text))))))
        .toString()

    @Test
    fun `response skips thought parts and uses the heading as title`() {
        val notes = MeetingNotes.fromMarkdown(GeminiNotesEngine.responseText(response("# Q4 roadmap sync\n\nWe agreed on scope.")))
        assertEquals("Q4 roadmap sync", notes.title)
        assertEquals("We agreed on scope.", notes.markdown)
        assertFalse(notes.markdown!!.contains("thinking"))
    }

    @Test(expected = FatalNotesException::class)
    fun `max tokens is fatal`() {
        GeminiNotesEngine.responseText(response("# T\n\nbody", finish = "MAX_TOKENS"))
    }

    @Test(expected = FatalNotesException::class)
    fun `blocked prompt is fatal`() {
        GeminiNotesEngine.responseText(JSONObject().put("promptFeedback", JSONObject().put("blockReason", "SAFETY")).toString())
    }

    @Test
    fun `notes from earlier app versions still load`() {
        val notes = MeetingNotes.fromJson(notesJson)
        assertEquals(notes, MeetingNotes.fromJson(notes.toJson()))
    }

    @Test
    fun `markdown contains sections and audio link`() {
        val md = MeetingNotes.fromJson(notesJson).toMarkdown(
            NoteMeta("Voice 001.m4a", 0L, 42 * 60_000L, audioUrl = "https://drive.google.com/file/d/x")
        )
        assertTrue(md.startsWith("# Q4 roadmap sync"))
        assertTrue(md.contains("**Length:** 42 min"))
        assertTrue(md.contains("**In Drive:** [Recording](https://drive.google.com/file/d/x)"))
        assertTrue(md.contains("- [ ] Draft launch plan — **Sam**, due Friday"))
        assertTrue(md.contains("- [ ] Book venue\n"))
        assertTrue(md.contains("## Decisions"))
        assertTrue(md.trimEnd().endsWith("**[00:00] Speaker 1:** Hello"))
    }

    @Test
    fun `empty sections are omitted`() {
        val md = MeetingNotes("T", "S", emptyList(), emptyList(), emptyList(), "x").toMarkdown(NoteMeta("a.m4a", 0, 5_000))
        assertFalse(md.contains("## Decisions"))
        assertFalse(md.contains("## Action items"))
        assertFalse(md.contains("**In Drive:**"))
    }

    @Test
    fun `samsung m4a maps to a Gemini-supported mime type`() {
        assertEquals("audio/mp4", GeminiNotesEngine.normalizeMimeType("audio/mp4a-latm", "Voice 001.m4a"))
        assertEquals("audio/mp4", GeminiNotesEngine.normalizeMimeType(null, "Voice 001.m4a"))
        assertEquals("audio/mp3", GeminiNotesEngine.normalizeMimeType("audio/mpeg", "Call.mp3"))
        assertEquals("audio/ogg", GeminiNotesEngine.normalizeMimeType("audio/ogg", "x.ogg"))
    }

    private val info = RecordingInfo("a.m4a", 0, 60_000)

    private fun JSONObject.parts() = getJSONArray("contents").getJSONObject(0).getJSONArray("parts")

    @Test
    fun `transcription sends the audio with the fixed verbatim rules and no response format`() {
        val req = GeminiNotesEngine.buildTranscriptionRequest("https://files/abc", "audio/mp4", info)
        val parts = req.parts()
        assertEquals("https://files/abc", parts.getJSONObject(0).getJSONObject("file_data").getString("file_uri"))
        val text = parts.getJSONObject(1).getString("text")
        assertTrue(text.startsWith(GeminiNotesEngine.TRANSCRIPTION_PROMPT))
        assertTrue(text.contains("Do NOT translate"))
        assertTrue(text.contains("Persian script"))
        assertTrue(text.contains("[unclear]"))
        assertFalse(req.getJSONObject("generationConfig").has("responseSchema"))
    }

    @Test
    fun `summary is text only and wraps the transcript`() {
        val req = GeminiNotesEngine.buildSummaryRequest("**[00:01] Speaker 1:** سلام, let's start", "Summarize", info)
        val parts = req.parts()
        assertEquals(1, parts.length())
        assertFalse(parts.getJSONObject(0).has("file_data"))
        val text = parts.getJSONObject(0).getString("text")
        assertTrue(text.startsWith("Summarize"))
        assertTrue(text.contains(GeminiNotesEngine.FORMAT_RULE))
        assertTrue(text.contains("Recording file: a.m4a"))
        assertTrue(text.endsWith("<transcript>\n**[00:01] Speaker 1:** سلام, let's start\n</transcript>"))
    }

    @Test
    fun `custom prompt replaces default, blank falls back`() {
        fun text(prompt: String) = GeminiNotesEngine.buildSummaryRequest("t", prompt, info).parts().getJSONObject(0).getString("text")

        val custom = text("Summarize in Persian, max 3 bullet points.")
        assertTrue(custom.startsWith("Summarize in Persian"))
        assertFalse(custom.contains("expert meeting assistant"))
        assertTrue(text("   ").startsWith(GeminiNotesEngine.DEFAULT_PROMPT))
    }

    @Test
    fun `file names follow recording - prompt with try prefix for re-runs`() {
        assertEquals("Voice 001 - Transcript", NoteNames.transcript("Voice 001.m4a"))
        assertEquals("2nd try - Voice 001 - Transcript", NoteNames.transcript("Voice 001.m4a", 2))
        assertEquals("Voice 001 - Meeting notes", NoteNames.summary("Voice 001.m4a", "Meeting notes", 1))
        assertEquals("2nd try - Voice 001 - Meeting notes", NoteNames.summary("Voice 001.m4a", "Meeting notes", 2))
        assertEquals("Voice 001 - Q-A notes", NoteNames.summary("Voice 001.m4a", "Q/A notes", 1))
    }

    @Test
    fun `transcript cleanup strips a code fence`() {
        assertEquals("**[00:00] Speaker 1:** hi", GeminiNotesEngine.cleanTranscript("```markdown\n**[00:00] Speaker 1:** hi\n```"))
    }

    @Test
    fun `attempt prefixes use english ordinals`() {
        assertEquals("", Attempts.prefix(1))
        assertEquals("2nd try - ", Attempts.prefix(2))
        assertEquals("3rd try - ", Attempts.prefix(3))
        assertEquals("4th try - ", Attempts.prefix(4))
        assertEquals("11th try - ", Attempts.prefix(11))
        assertEquals("12th try - ", Attempts.prefix(12))
        assertEquals("21st try - ", Attempts.prefix(21))
        assertEquals("22nd try - ", Attempts.prefix(22))
    }

    @Test
    fun `the app only adds a title rule, recording details and the transcript to the prompt`() {
        val text = GeminiNotesEngine.buildSummaryRequest("t", "## Decisions only, in Persian", info).parts().getJSONObject(0).getString("text")
        assertTrue(text.startsWith("## Decisions only, in Persian"))
        assertTrue(text.contains(GeminiNotesEngine.FORMAT_RULE))
        assertTrue(text.contains("Recording file: a.m4a. Recorded: ${MeetingNotes.formatDate(0)}. Length: 1 min."))
        assertFalse(text.contains("keyPoints"))
    }

    @Test
    fun `summary header names the prompt and links transcript and recording`() {
        val notes = MeetingNotes.fromMarkdown("# Budget\n\nBody")
        val md = notes.toMarkdown(
            NoteMeta("a.m4a", 0, 60_000, audioUrl = "https://a", promptName = "Meeting notes", transcriptUrl = "https://t")
        )
        assertTrue(md.contains("**Prompt:** Meeting notes"))
        assertTrue(md.contains("**In Drive:** [Transcript](https://t) · [Recording](https://a)"))
    }

    @Test
    fun `notes keep the model's own sections`() {
        val md = "# Budget review\n\nWe cut **travel** by 10%.\n\n## Risks\n- Hiring freeze\n\n## Next steps\n- Sam sends numbers"
        val notes = MeetingNotes.fromMarkdown(GeminiNotesEngine.responseText(response(md)))
        assertEquals("Budget review", notes.title)
        assertEquals("We cut travel by 10%.", notes.summary)
        assertTrue(notes.isFreeform)
        assertTrue(notes.keyPoints.isEmpty())

        val out = MeetingNotes.fromJson(notes.toJson()).toMarkdown(NoteMeta("a.m4a", 0, 60_000, titlePrefix = "2nd try - "))
        assertTrue(out.startsWith("# 2nd try - Budget review"))
        assertTrue(out.contains("## Risks\n- Hiring freeze"))
        assertTrue(out.contains("## Next steps"))
        assertFalse(out.contains("## Summary"))
        assertFalse(out.contains("## Transcript"))
    }

    @Test
    fun `output without a heading gets a fallback title`() {
        val notes = MeetingNotes.fromMarkdown("Just a paragraph.")
        assertEquals("Untitled recording", notes.title)
        assertEquals("Just a paragraph.", notes.markdown)
    }

    @Test
    fun `recordings path is normalized for MediaStore`() {
        assertEquals("Recordings/Voice Recorder/", com.example.data.AppSettings.normalizePath("/Recordings/Voice Recorder"))
        assertEquals(com.example.data.AppSettings.DEFAULT_RECORDINGS_PATH, com.example.data.AppSettings.normalizePath("  "))
    }
}
