package com.example.ai

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the model is told about a recording, besides the audio or transcript itself. */
data class RecordingInfo(
    val displayName: String,
    val recordedAtMs: Long,
    val durationMs: Long,
) {
    fun describe(): String =
        "Recording file: $displayName. Recorded: ${MeetingNotes.formatDate(recordedAtMs)}. " +
            "Length: ${MeetingNotes.formatDuration(durationMs)}."
}

data class AudioInput(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val recordedAtMs: Long,
) {
    val info: RecordingInfo get() = RecordingInfo(displayName, recordedAtMs, durationMs)
}

/**
 * Two steps, so prompts can be re-run cheaply:
 * 1. [transcribe] the audio once (long-running and interruptible: it receives the last [resumeState] it saved,
 *    e.g. "already uploaded", and a callback to save a new one);
 * 2. [summarize] the saved transcript text with any prompt, as often as wanted.
 */
interface NotesEngine {
    suspend fun transcribe(
        input: AudioInput,
        resumeState: String?,
        saveResumeState: suspend (String?) -> Unit,
    ): String

    suspend fun summarize(transcript: String, prompt: String, info: RecordingInfo): MeetingNotes
}

/** Thrown for failures a retry won't fix (bad key, unsupported audio, blocked content…). */
class FatalNotesException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ActionItem(val task: String, val owner: String? = null, val due: String? = null)

data class MeetingNotes(
    val title: String,
    val summary: String,
    val keyPoints: List<String>,
    val decisions: List<String>,
    val actionItems: List<ActionItem>,
    val transcript: String,
    /**
     * The note body as written by the model (without the title line). Null only for notes made by earlier
     * app versions, which used the fixed fields above.
     */
    val markdown: String? = null,
) {
    val isFreeform: Boolean get() = markdown != null

    fun toJson(): String = JSONObject().apply {
        putOpt("markdown", markdown)
        put("title", title)
        put("summary", summary)
        put("keyPoints", JSONArray(keyPoints))
        put("decisions", JSONArray(decisions))
        put("actionItems", JSONArray().apply {
            actionItems.forEach { a ->
                put(JSONObject().put("task", a.task).putOpt("owner", a.owner).putOpt("due", a.due))
            }
        })
        put("transcript", transcript)
    }.toString()

    fun toMarkdown(meta: NoteMeta): String = buildString {
        appendLine("# ${meta.titlePrefix}$title")
        appendLine()
        append("**Recorded:** ${formatDate(meta.recordedAtMs)} · **Length:** ${formatDuration(meta.durationMs)}")
        appendLine(" · **File:** ${meta.fileName}")
        meta.promptName?.let {
            appendLine()
            appendLine("**Prompt:** $it")
        }
        val links = listOfNotNull(
            meta.transcriptUrl?.let { "[Transcript](${it})" },
            meta.audioUrl?.let { "[Recording](${it})" },
        )
        if (links.isNotEmpty()) {
            appendLine()
            appendLine("**In Drive:** ${links.joinToString(" · ")}")
        }
        if (markdown != null) {
            appendLine()
            appendLine(markdown.trim())
            return@buildString
        }
        appendLine()
        appendLine("## Summary")
        appendLine()
        appendLine(summary)
        section("Key points", keyPoints)
        section("Decisions", decisions)
        if (actionItems.isNotEmpty()) {
            appendLine()
            appendLine("## Action items")
            appendLine()
            actionItems.forEach { a ->
                val extras = listOfNotNull(
                    a.owner?.takeIf { it.isNotBlank() }?.let { "**$it**" },
                    a.due?.takeIf { it.isNotBlank() }?.let { "due $it" },
                )
                appendLine("- [ ] ${a.task}" + if (extras.isEmpty()) "" else " — ${extras.joinToString(", ")}")
            }
        }
        appendLine()
        appendLine("## Transcript")
        appendLine()
        appendLine(transcript.trim())
    }

    private fun StringBuilder.section(heading: String, items: List<String>) {
        if (items.isEmpty()) return
        appendLine()
        appendLine("## $heading")
        appendLine()
        items.forEach { appendLine("- $it") }
    }

    companion object {
        /** Model output: the first "# " heading is the title, the rest is the body. */
        fun fromMarkdown(text: String): MeetingNotes {
            val lines = text.trim().removePrefix("```markdown").removePrefix("```").removeSuffix("```").trim().lines()
            val titleIndex = lines.indexOfFirst { it.trimStart().startsWith("# ") }
            val title = lines.getOrNull(titleIndex)?.trim()?.removePrefix("# ")?.trim()?.ifBlank { null }
            val body = (if (titleIndex >= 0) lines.filterIndexed { i, _ -> i != titleIndex } else lines)
                .joinToString("\n").trim()
            return MeetingNotes(
                title = title ?: "Untitled recording",
                summary = firstParagraph(body),
                keyPoints = emptyList(),
                decisions = emptyList(),
                actionItems = emptyList(),
                transcript = "",
                markdown = body,
            )
        }

        /** First prose paragraph (skipping headings/rules), stripped of Markdown emphasis, for list previews. */
        private fun firstParagraph(body: String): String =
            body.split(Regex("\\n\\s*\\n"))
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("---") }
                ?.lines()?.joinToString(" ") { it.trim().removePrefix("- ").removePrefix("* ") }
                ?.replace("**", "")?.take(400)
                .orEmpty()

        fun fromJson(json: String): MeetingNotes {
            val o = JSONObject(json)
            o.optString("markdown").takeIf { it.isNotBlank() }?.let { body ->
                return fromMarkdown("# ${o.optString("title")}\n\n$body")
            }
            return MeetingNotes(
                title = o.optString("title").ifBlank { "Untitled recording" },
                summary = o.optString("summary"),
                keyPoints = o.optJSONArray("keyPoints").strings(),
                decisions = o.optJSONArray("decisions").strings(),
                actionItems = o.optJSONArray("actionItems")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        val a = arr.optJSONObject(i) ?: return@mapNotNull null
                        val task = a.optString("task").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        ActionItem(task, a.optString("owner").ifBlank { null }, a.optString("due").ifBlank { null })
                    }
                }.orEmpty(),
                transcript = o.optString("transcript"),
            )
        }

        private fun JSONArray?.strings(): List<String> =
            if (this == null) emptyList()
            else (0 until length()).map { optString(it) }.filter { it.isNotBlank() }

        fun formatDuration(ms: Long): String {
            val totalSec = ms / 1000
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return when {
                h > 0 -> "${h}h ${m}m"
                m > 0 -> "${m} min"
                else -> "${s} s"
            }
        }

        fun formatDate(ms: Long): String =
            SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))
    }
}

data class NoteMeta(
    val fileName: String,
    val recordedAtMs: Long,
    val durationMs: Long,
    val audioUrl: String? = null,
    /** "" for the first attempt, "2nd try - " for the second, ... */
    val titlePrefix: String = "",
    val promptName: String? = null,
    val transcriptUrl: String? = null,
)

/**
 * File and Doc names. A recording "Voice 001.m4a" gets "Voice 001 - Transcript" and, per prompt,
 * "Voice 001 - Meeting notes"; running the same prompt again gives "2nd try - Voice 001 - Meeting notes".
 */
object NoteNames {
    fun base(displayName: String): String = displayName.substringBeforeLast('.').ifBlank { displayName }

    fun transcript(displayName: String, run: Int = 1): String = "${Attempts.prefix(run)}${base(displayName)} - Transcript"

    fun summary(displayName: String, promptName: String, run: Int): String =
        "${Attempts.prefix(run)}${base(displayName)} - ${safe(promptName)}"

    /** Keeps file names valid: no path separators or characters Android/Drive reject. */
    private fun safe(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|]"), "-").trim()
}

object Attempts {
    /** "" for attempt 1; "2nd try - ", "3rd try - ", "11th try - ", "21st try - " ... after that. */
    fun prefix(attempt: Int): String = if (attempt <= 1) "" else "${ordinal(attempt)} try - "

    fun ordinal(n: Int): String {
        val suffix = when {
            n % 100 in 11..13 -> "th"
            n % 10 == 1 -> "st"
            n % 10 == 2 -> "nd"
            n % 10 == 3 -> "rd"
            else -> "th"
        }
        return "$n$suffix"
    }
}
