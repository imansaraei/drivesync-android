package com.example.ai

import android.content.ContentResolver
import com.example.net.Http
import com.example.net.HttpException
import com.example.net.StreamingBody
import com.example.net.bodyOrThrow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini Developer API (free tier works) via REST.
 * Transcription: resumable upload to the Files API (handles multi-hour recordings; files expire after 48h),
 * one generateContent call with [TRANSCRIPTION_PROMPT], then the upload is deleted. The uploaded file's name
 * is saved as the resume state so an interrupted job doesn't re-upload.
 * Summaries: a text-only generateContent call with the transcript and the user's prompt.
 */
class GeminiNotesEngine(
    private val resolver: ContentResolver,
    private val apiKey: String,
    private val model: String,
    private val http: OkHttpClient = Http.client,
) : NotesEngine {

    override suspend fun transcribe(
        input: AudioInput,
        resumeState: String?,
        saveResumeState: suspend (String?) -> Unit,
    ): String {
        requireKey()
        val mime = normalizeMimeType(input.mimeType, input.displayName)

        var file = UploadedFile.parse(resumeState)
            ?.takeIf { System.currentTimeMillis() - it.uploadedAtMs < REUSE_UPLOAD_MS }
            ?.let { prev -> runCatching { getFile(prev.name) }.getOrNull()?.let { prev } }
        if (file == null) {
            file = upload(input, mime)
            saveResumeState(file.serialize())
        }
        awaitActive(file.name)

        val uploaded = file
        val transcript = cleanTranscript(
            generateWithFallback("Gemini transcription") { buildTranscriptionRequest(uploaded.uri, mime, input.info) }
        )
        runCatching { deleteFile(uploaded.name) }
        saveResumeState(null)
        return transcript
    }

    override suspend fun summarize(transcript: String, prompt: String, info: RecordingInfo): MeetingNotes {
        requireKey()
        val text = generateWithFallback("Gemini summary") { buildSummaryRequest(transcript, prompt, info) }
        return MeetingNotes.fromMarkdown(text)
    }

    private fun requireKey() {
        if (apiKey.isBlank()) throw FatalNotesException("No Gemini API key. Add one in the app.")
    }

    private suspend fun upload(input: AudioInput, mime: String): UploadedFile {
        val start = Request.Builder()
            .url("$BASE/upload/v1beta/files")
            .header("x-goog-api-key", apiKey)
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", input.sizeBytes.toString())
            .header("X-Goog-Upload-Header-Content-Type", mime)
            .post(JSONObject().put("file", JSONObject().put("display_name", input.displayName)).toString().toRequestBody(Http.JSON))
            .build()
        val (startResponse, _) = classify("Gemini upload start") { http.newCall(start).bodyOrThrow("Gemini upload start") }
        val uploadUrl = startResponse.header("x-goog-upload-url")
            ?: throw FatalNotesException("Gemini upload start returned no upload URL")

        val body = StreamingBody(mime.toMediaType(), input.sizeBytes) {
            resolver.openInputStream(input.uri) ?: throw FatalNotesException("Recording can no longer be read")
        }
        val finish = Request.Builder()
            .url(uploadUrl)
            .header("X-Goog-Upload-Offset", "0")
            .header("X-Goog-Upload-Command", "upload, finalize")
            .post(body)
            .build()
        val (_, json) = classify("Gemini upload") { http.newCall(finish).bodyOrThrow("Gemini upload") }
        val f = JSONObject(json).getJSONObject("file")
        return UploadedFile(f.getString("name"), f.getString("uri"), System.currentTimeMillis())
    }

    private suspend fun getFile(name: String): JSONObject {
        val req = Request.Builder().url("$BASE/v1beta/$name").header("x-goog-api-key", apiKey).get().build()
        val (_, json) = classify("Gemini file status") { http.newCall(req).bodyOrThrow("Gemini file status") }
        return JSONObject(json)
    }

    private suspend fun awaitActive(name: String) {
        repeat(100) {
            when (val state = getFile(name).optString("state")) {
                "ACTIVE" -> return
                "FAILED" -> throw FatalNotesException("Gemini could not process this audio file")
                else -> if (state.isNotEmpty() && state != "PROCESSING" && state != "STATE_UNSPECIFIED") {
                    throw FatalNotesException("Unexpected Gemini file state: $state")
                }
            }
            delay(3_000)
        }
        throw java.io.IOException("Gemini file still processing after 5 minutes")
    }

    private suspend fun deleteFile(name: String) {
        val req = Request.Builder().url("$BASE/v1beta/$name").header("x-goog-api-key", apiKey).delete().build()
        http.newCall(req).bodyOrThrow("Gemini delete")
    }

    /**
     * Free-tier quotas are counted per model, so when the chosen model is rate limited a lighter one can still
     * answer. If that attempt fails for any reason the original 429 is rethrown, so the job is retried later
     * instead of being marked failed by the fallback model's own problem.
     */
    private suspend fun generateWithFallback(what: String, request: () -> JSONObject): String =
        try {
            generate(what, model, request())
        } catch (e: HttpException) {
            if (!e.isRateLimited || model == FALLBACK_MODEL) throw e
            try {
                generate(what, FALLBACK_MODEL, request())
            } catch (c: CancellationException) {
                throw c
            } catch (fallbackFailure: Exception) {
                throw e
            }
        }

    private suspend fun generate(what: String, useModel: String, body: JSONObject): String {
        val req = Request.Builder()
            .url("$BASE/v1beta/models/$useModel:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody(Http.JSON))
            .build()
        val (_, json) = classify(what) { http.newCall(req).bodyOrThrow(what) }
        return responseText(json)
    }

    /** Maps HTTP failures: 4xx (except 408/429) won't improve on retry. */
    private suspend fun <T> classify(what: String, block: suspend () -> T): T = try {
        block()
    } catch (e: HttpException) {
        if (e.retryable) throw e
        val hint = when (e.code) {
            400 -> " (unsupported audio or bad request)"
            401, 403 -> " (check the Gemini API key)"
            404 -> " (unknown model \"$model\"?)"
            else -> ""
        }
        throw FatalNotesException("$what failed: HTTP ${e.code}$hint. ${e.body.take(200)}", e)
    }

    private data class UploadedFile(val name: String, val uri: String, val uploadedAtMs: Long) {
        fun serialize(): String = JSONObject().put("name", name).put("uri", uri).put("at", uploadedAtMs).toString()

        companion object {
            fun parse(s: String?): UploadedFile? = s?.let {
                runCatching {
                    val o = JSONObject(it)
                    UploadedFile(o.getString("name"), o.getString("uri"), o.getLong("at"))
                }.getOrNull()
            }
        }
    }

    companion object {
        private const val BASE = "https://generativelanguage.googleapis.com"
        /** Tried once when the chosen model returns 429. Has its own free-tier quota. */
        const val FALLBACK_MODEL = "gemini-flash-lite-latest"
        /** Gemini keeps uploads for 48h; re-upload well before that. */
        private const val REUSE_UPLOAD_MS = 40L * 60 * 60 * 1000

        /** Samsung Voice Recorder writes AAC in an MP4 container (.m4a); MediaStore may report odd variants. */
        fun normalizeMimeType(mime: String?, fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when {
                ext == "m4a" || ext == "mp4" || mime == "audio/x-m4a" || mime == "audio/m4a" || mime == "audio/mp4a-latm" -> "audio/mp4"
                ext == "mp3" || mime == "audio/mpeg" -> "audio/mp3"
                ext == "wav" || mime == "audio/x-wav" -> "audio/wav"
                ext == "ogg" -> "audio/ogg"
                ext == "flac" -> "audio/flac"
                ext == "aac" -> "audio/aac"
                ext == "webm" -> "audio/webm"
                !mime.isNullOrBlank() -> mime
                else -> "audio/mp4"
            }
        }

        /**
         * Fixed instructions for the transcription step (the same for every recording). Your library prompts
         * shape only the summaries, which are written from this transcript.
         */
        val TRANSCRIPTION_PROMPT = """
            Transcribe this recording verbatim.
            - Write exactly what is said, in the language it is said in. Do NOT translate anything.
            - Write Persian (Farsi) speech in Persian script and English speech in English. Never transliterate.
            - When a speaker switches language, even mid-sentence, keep every word in the language and script it was spoken in.
            - Start a new paragraph whenever the speaker changes, formatted like: **[mm:ss] Speaker 1:** text
              Use [hh:mm:ss] after the first hour. Use real names instead of "Speaker 1" only when they are clearly stated.
            - Mark words or passages you cannot make out as [unclear].
            - Output only the transcript: no title, no headings, no summary, no commentary.
        """.trimIndent()

        /** The built-in "Meeting notes" summary template. Sections are defined by the prompt text itself. */
        val DEFAULT_PROMPT = """
            You are an expert meeting assistant. Read the transcript below and write meeting notes with these sections:

            ## Summary
            3-6 sentences covering the purpose, the main discussion and the outcome.

            ## Key points
            A bullet list of the most important points, one sentence each.

            ## Decisions
            A bullet list of decisions that were made. Write "None" if there were none.

            ## Action items
            A checklist of concrete follow-ups, formatted like: - [ ] Task — **Owner**, due date
            Include the owner and due date only if they are stated. Do not invent tasks.

            Write in the main language of the conversation. Keep names and technical terms as they were said.
        """.trimIndent()

        /** The only formatting the app adds to a summary prompt: it needs a title line to name the Doc. */
        const val FORMAT_RULE =
            "Format your answer as Markdown. The first line must be a level-1 heading with a short title for this recording, like: # Title"

        fun buildTranscriptionRequest(fileUri: String, mime: String, info: RecordingInfo): JSONObject =
            request(
                JSONArray()
                    .put(JSONObject().put("file_data", JSONObject().put("mime_type", mime).put("file_uri", fileUri)))
                    .put(JSONObject().put("text", "$TRANSCRIPTION_PROMPT\n\n${info.describe()}"))
            )

        /** Your prompt decides the structure; the app adds only [FORMAT_RULE], the recording details and the transcript. */
        fun buildSummaryRequest(transcript: String, prompt: String, info: RecordingInfo): JSONObject {
            val text = "${prompt.ifBlank { DEFAULT_PROMPT }}\n\n$FORMAT_RULE\n\n${info.describe()}\n\n" +
                "Transcript:\n<transcript>\n$transcript\n</transcript>"
            return request(JSONArray().put(JSONObject().put("text", text)))
        }

        private fun request(parts: JSONArray): JSONObject = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("temperature", 0.2))

        /** Strips a code fence or stray title the model may add around the transcript. */
        fun cleanTranscript(text: String): String =
            text.trim().removePrefix("```markdown").removePrefix("```").removeSuffix("```").trim()

        fun responseText(json: String): String {
            val root = JSONObject(json)
            root.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let {
                throw FatalNotesException("Gemini blocked the request: $it")
            }
            val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
                ?: throw FatalNotesException("Gemini returned no result")
            val finish = candidate.optString("finishReason")
            if (finish == "MAX_TOKENS") {
                throw FatalNotesException("Recording too long: the answer hit Gemini's output limit")
            }
            if (finish.isNotEmpty() && finish != "STOP") {
                throw FatalNotesException("Gemini stopped early: $finish")
            }
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val text = (0 until parts.length())
                .map { parts.getJSONObject(it) }
                .filterNot { it.optBoolean("thought") }
                .joinToString("") { it.optString("text") }
            if (text.isBlank()) throw FatalNotesException("Gemini returned an empty response")
            return text
        }
    }
}
