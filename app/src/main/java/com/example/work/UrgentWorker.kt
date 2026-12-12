package com.example.work

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.ai.FatalNotesException
import com.example.ai.GeminiNotesEngine
import com.example.ai.MeetingNotes
import com.example.ai.NoteNames
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import com.example.data.drive.DriveConsentRequiredException
import com.example.data.drive.DriveFolders
import com.example.data.media.AudioSplitter
import com.example.data.media.RecordingStore
import com.example.data.model.Recording
import kotlinx.coroutines.CancellationException
import java.io.File
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * "Urgent": puts a recording in DriveSync/Urgent/<date time name>/ ready to transcribe by hand in the Gemini app:
 * the audio (cut into parts under 100 MB when needed) and an "Open me first" Doc with the steps, the Gemini link and
 * the transcription prompt. The app's own transcription carries on as usual. Every upload is tagged, so a retry
 * finds what was already uploaded.
 */
class UrgentWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val mediaId = inputData.getLong(KEY_MEDIA_ID, -1L)
        val dao = AppDatabase.getDatabase(ctx).recordingDao()
        val r = dao.get(mediaId) ?: return Result.success()
        if (AppSettings.get(ctx).current.driveEmail == null) {
            Notifier.urgentFailed(ctx, mediaId, r.displayName, "Connect Google Drive in the app first.")
            return Result.success()
        }
        val audio = RecordingStore.find(ctx, mediaId) ?: run {
            Notifier.urgentFailed(ctx, mediaId, r.displayName, "The recording is no longer on the phone.")
            return Result.success()
        }
        // Still being recorded: wait until the file stops changing.
        if (!RecordingStore.isStable(ctx, mediaId)) return Result.retry()

        val (client, folders) = try {
            DriveSteps.connect(ctx)
        } catch (e: DriveConsentRequiredException) {
            Notifier.driveConsentNeeded(ctx)
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Drive unavailable", e)
            return Result.retry()
        }

        val folderName = Urgent.folderName(r.dateAddedSec * 1000, r.displayName)
        val folder: suspend () -> String = { folders.urgent(folderName) }
        val outDir = File(ctx.cacheDir, "urgent/$mediaId")
        try {
            val parts = mutableListOf<Urgent.PartLink>()
            if (audio.sizeBytes <= Urgent.SINGLE_FILE_MAX_BYTES) {
                val file = client.uploadUrgentPart(folder, mediaId, 1, r.displayName, audio.mimeType, audio.sizeBytes) {
                    ctx.contentResolver.openInputStream(audio.uri) ?: error("Recording can no longer be read")
                }
                parts += Urgent.PartLink(r.displayName, file.webViewLink, 0)
            } else {
                outDir.deleteRecursively()
                val chunks = AudioSplitter.split(
                    ctx, audio.uri, outDir, Urgent.PART_MAX_BYTES, r.displayName, audio.sizeBytes, r.durationMs,
                )
                chunks.forEachIndexed { i, c ->
                    val endMs = chunks.getOrNull(i + 1)?.startMs ?: r.durationMs
                    val ext = c.file.extension
                    val name = Urgent.partName(r.displayName, i + 1, chunks.size, c.startMs, endMs, ext)
                    val file = client.uploadUrgentPart(folder, mediaId, i + 1, name, Urgent.mimeFor(ext), c.file.length()) {
                        c.file.inputStream()
                    }
                    parts += Urgent.PartLink(name, file.webViewLink, c.startMs)
                }
            }
            client.upsertUrgentDoc(folder, mediaId, Urgent.docTitle(r.displayName), Urgent.docMarkdown(r, folderName, parts))
            val url = DriveFolders.url(folder())
            dao.setUrgentFolder(mediaId, url)
            Notifier.urgentReady(ctx, mediaId, r.displayName, url)
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FatalNotesException) {
            Notifier.urgentFailed(ctx, mediaId, r.displayName, e.message ?: "The audio can't be prepared")
            return Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "Urgent folder failed for ${r.displayName}", e)
            if (runAttemptCount < MAX_ATTEMPTS) return Result.retry()
            Notifier.urgentFailed(ctx, mediaId, r.displayName, e.message ?: "Unknown error")
            return Result.success()
        } finally {
            outDir.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "UrgentWorker"
        private const val KEY_MEDIA_ID = "media_id"
        private const val MAX_ATTEMPTS = 5

        fun enqueue(context: Context, mediaId: Long) {
            val request = OneTimeWorkRequestBuilder<UrgentWorker>()
                .setInputData(workDataOf(KEY_MEDIA_ID to mediaId))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofSeconds(30))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("urgent-$mediaId", ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** Names and the "Open me first" Doc for the Urgent folder. */
object Urgent {
    /** The Gemini app takes files under 100 MB. */
    const val PART_MAX_BYTES = 100L * 1024 * 1024
    /** A recording up to this size is uploaded as it is, without splitting. */
    const val SINGLE_FILE_MAX_BYTES = PART_MAX_BYTES * 95 / 100
    const val GEMINI_URL = "https://gemini.google.com/app"

    data class PartLink(val name: String, val url: String?, val startMs: Long)

    /** "2026-11-20 14-32 Voice 001", from when the recording was made. */
    fun folderName(recordedAtMs: Long, displayName: String, zone: TimeZone = TimeZone.getDefault()): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).apply { timeZone = zone }
        return "${format.format(Date(recordedAtMs))} ${NoteNames.base(displayName)}"
    }

    /** "Voice 001 - Part 2 of 3 (45:10-1:30:20).m4a". */
    fun partName(displayName: String, index: Int, count: Int, startMs: Long, endMs: Long, ext: String) =
        "${NoteNames.base(displayName)} - Part $index of $count (${clock(startMs)}-${clock(endMs)}).$ext"

    fun docTitle(displayName: String) = "Open me first - ${NoteNames.base(displayName)}"

    /** "4:05", or "1:02:03" after the first hour. */
    fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    fun mimeFor(ext: String) = when (ext.lowercase()) {
        "m4a", "mp4" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "mp3" -> "audio/mpeg"
        else -> "application/octet-stream"
    }

    fun docMarkdown(r: Recording, folderName: String, parts: List<PartLink>): String = buildString {
        appendLine("# ${docTitle(r.displayName)}")
        appendLine()
        appendLine("**Recorded:** ${MeetingNotes.formatDate(r.dateAddedSec * 1000)} · **Length:** ${MeetingNotes.formatDuration(r.durationMs)}")
        appendLine()
        appendLine("## Steps")
        appendLine()
        appendLine("1. Open Gemini: $GEMINI_URL")
        appendLine("2. Tap **+**, choose **Drive**, open DriveSync › Urgent › $folderName and attach ${if (parts.size > 1) "Part 1" else "the audio file"}.")
        appendLine("3. Copy the prompt below, paste it into Gemini and send.")
        if (parts.size > 1) {
            appendLine("4. For each next part: attach it in the same chat and send the \"next part\" prompt.")
        }
        appendLine()
        appendLine("## Audio")
        appendLine()
        parts.forEach { p -> appendLine("- " + (p.url?.let { "[${p.name}]($it)" } ?: p.name)) }
        appendLine()
        appendLine("## Prompt")
        appendLine()
        GeminiNotesEngine.TRANSCRIPTION_PROMPT.lines().forEach { appendLine(it.trim()); appendLine() }
        if (parts.size > 1) {
            appendLine("## Prompt for the next part")
            appendLine()
            appendLine(
                "Continue the transcript with this next part of the same recording, following the same rules. " +
                    "Keep the speaker names you used so far. Add the part's start time (shown in its file name) to " +
                    "every timestamp, so they count from the start of the whole recording."
            )
        }
    }
}
