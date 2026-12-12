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
import com.example.ai.AudioInput
import com.example.ai.FailoverNotesEngine
import com.example.ai.FatalNotesException
import com.example.ai.GeminiNotesEngine
import com.example.ai.NotesEngine
import com.example.data.AppSettings
import com.example.data.PromptLibrary
import com.example.data.db.AppDatabase
import com.example.data.db.RecordingDao
import com.example.data.db.SummaryDao
import com.example.data.drive.DriveConsentRequiredException
import com.example.data.media.RecordingStore
import com.example.data.model.Recording
import com.example.data.model.RecordingStatus
import com.example.data.model.Summary
import com.example.net.HttpException
import kotlinx.coroutines.CancellationException
import java.time.Duration

/**
 * Drains two queues, one item at a time (keeps within free-tier rate limits):
 * 1. recordings to transcribe (audio → verbatim transcript, saved once),
 * 2. summary jobs (transcript text + a library prompt → notes), which can be re-run cheaply.
 * The database is the queue. No foreground service: a regular job gets up to 10 minutes, and every stage is
 * checkpointed, so a stopped job resumes on the next run.
 */
class ProcessQueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val db = AppDatabase.getDatabase(context)
    private val dao: RecordingDao = db.recordingDao()
    private val sdao: SummaryDao = db.summaryDao()

    private val rateLimitWho: String
        get() = if (AppSettings.get(applicationContext).current.backupGeminiKey.isBlank()) "Gemini" else "Gemini (both keys)"

    /** Set when Gemini returns 429: the quota is shared by every queued item, so stop and back off. */
    private var rateLimited = false

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        if (settings.geminiApiKey.isBlank()) {
            if (dao.queue().isNotEmpty() || sdao.queue().isNotEmpty()) Notifier.apiKeyMissing(ctx)
            return Result.success() // re-enqueued when a key is saved
        }
        val engine = FailoverNotesEngine(
            GeminiNotesEngine(ctx.contentResolver, settings.geminiApiKey, settings.model),
            settings.backupGeminiKey.takeIf { it.isNotBlank() }
                ?.let { GeminiNotesEngine(ctx.contentResolver, it, settings.model) },
        )

        var retryLater = false
        for (rec in dao.queue()) {
            if (isStopped || rateLimited) break
            if (!transcribeOne(engine, rec)) retryLater = true
        }
        for (job in sdao.queue()) {
            if (isStopped || rateLimited) break
            val rec = dao.get(job.mediaId)
            if (rec == null) {
                sdao.update(job.copy(status = RecordingStatus.FAILED, error = "The recording no longer exists"))
                continue
            }
            // Waits for its transcript; a pending transcription already makes this worker retry.
            val transcript = rec.transcript ?: continue
            if (!summarizeOne(engine, rec, transcript, job)) retryLater = true
        }
        if (rateLimited) retryLater = true
        return if (retryLater) Result.retry() else Result.success()
    }

    /** Returns false when the recording should be retried later. */
    private suspend fun transcribeOne(engine: FailoverNotesEngine, initial: Recording): Boolean {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        val audio = RecordingStore.find(ctx, initial.mediaId)
        if (audio == null) {
            dao.update(initial.copy(status = RecordingStatus.FAILED, error = "Recording was deleted from the phone"))
            return true
        }
        if (!RecordingStore.isStable(ctx, initial.mediaId)) return false // still being written

        var r = initial.copy(
            status = RecordingStatus.PROCESSING,
            sizeBytes = audio.sizeBytes,
            durationMs = audio.durationMs,
            updatedAtMs = System.currentTimeMillis(),
        )
        r = dao.save(r)

        try {
            // 1. Verbatim transcript; the upload is checkpointed in engineState.
            val input = AudioInput(audio.uri, r.displayName, r.mimeType, audio.sizeBytes, audio.durationMs, r.dateAddedSec * 1000)
            val checkpoint: suspend (String?) -> Unit = { state ->
                r = dao.save(r.copy(engineState = state))
            }
            val transcript = engine.transcribe(input, r.engineState, checkpoint)
            // Pasted from the Gemini app while this ran: that one wins, this result is dropped.
            if (dao.get(r.mediaId)?.transcript != null) return true
            val usedKey = if (engine.usingBackup) Recording.ENGINE_GEMINI_BACKUP else null
            r = r.copy(transcript = transcript, engineState = null, transcriptEngine = usedKey)
            r = dao.save(r)

            // 2. "Voice 001 - Transcript.md" on the phone, and its Doc right away when Drive is connected
            r = dao.save(DriveSteps.writeLocalTranscript(ctx, r)) // r already carries any audio link saved meanwhile
            if (settings.driveEmail != null) {
                r = tryDrive(r.displayName) { (client, folders) -> DriveSteps.pushTranscriptDoc(dao, client, folders, r) } ?: r
            }

            r = dao.save(r.copy(status = RecordingStatus.DONE, attempts = 0, error = null, updatedAtMs = System.currentTimeMillis()))
            // Folder copies (folders may have been picked before the transcript was ready).
            if (settings.driveEmail != null) DriveSyncWorker.enqueueAll(ctx)

            // 3. Nothing chosen yet: run the default prompt, or (the default) ask which prompt to use.
            if (sdao.countFor(r.mediaId) == 0) {
                if (settings.autoSummarize) {
                    val prompt = PromptLibrary.get(ctx).resolve(r.promptId)
                    sdao.insert(Summary(mediaId = r.mediaId, promptId = prompt.id, promptName = prompt.name, run = 1))
                } else {
                    Notifier.transcriptReady(ctx, r.mediaId, r.displayName)
                }
            } else if (r.transcriptRun > 1) {
                Notifier.transcriptReady(ctx, r.mediaId, r.displayName) // re-transcribed: pick prompts to re-run
            }
            return true
        } catch (e: Exception) {
            return handleFailure(e, r.displayName, r.attempts) { status, attempts, error ->
                dao.save(r.copy(status = status, attempts = attempts, error = error))
                if (status == RecordingStatus.FAILED) {
                    Notifier.transcriptionFailed(ctx, r.mediaId, r.displayName, error)
                }
            }
        }
    }

    /** Returns false when the summary should be retried later. */
    private suspend fun summarizeOne(engine: NotesEngine, rec: Recording, transcript: String, initial: Summary): Boolean {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        var s = initial.copy(status = RecordingStatus.PROCESSING, updatedAtMs = System.currentTimeMillis())
        sdao.update(s)

        try {
            // A deleted prompt falls back to the default; the job keeps its original name.
            val prompt = PromptLibrary.get(ctx).resolve(s.promptId)
            val notes = engine.summarize(transcript, prompt.text, DriveSteps.info(rec))
            s = s.copy(notesJson = notes.toJson(), title = notes.title, preview = notes.summary)
            sdao.update(s)

            s = DriveSteps.writeLocalSummary(ctx, rec, s).also { sdao.update(it) }
            if (settings.driveEmail != null) {
                s = tryDrive(rec.displayName) { (client, folders) ->
                    DriveSteps.pushSummaryDoc(ctx, sdao, client, folders, rec, s)
                } ?: s
            }

            s = s.copy(status = RecordingStatus.DONE, attempts = 0, error = null, updatedAtMs = System.currentTimeMillis())
            sdao.update(s)
            dao.save(rec.copy(title = s.title, summary = s.preview, updatedAtMs = System.currentTimeMillis()))
            Notifier.notesReady(ctx, s.id, s.title, s.preview, s.docUrl)
            if (settings.driveEmail != null) DriveSyncWorker.enqueueAll(ctx)
            return true
        } catch (e: Exception) {
            return handleFailure(e, "${rec.displayName} / ${s.promptName}", s.attempts) { status, attempts, error ->
                sdao.update(s.copy(status = status, attempts = attempts, error = error))
            }
        }
    }

    /** Drive problems never fail a job: the Drive-sync worker catches up later. */
    private suspend fun <T> tryDrive(label: String, block: suspend (Pair<com.example.data.drive.DriveClient, com.example.data.drive.DriveFolders>) -> T): T? =
        try {
            block(DriveSteps.connect(applicationContext))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is DriveConsentRequiredException) Notifier.driveConsentNeeded(applicationContext)
            Log.w(TAG, "Drive upload deferred for $label", e)
            null
        }

    /**
     * Shared error policy. Returns true when the item is finished (gave up), false to retry later.
     * - Fatal errors (bad key, unsupported audio, output limit): failed, with the message.
     * - 429: not the item's fault, so it stays queued without spending an attempt and the queue pauses;
     *   WorkManager's exponential backoff (1 min, 2, 4 ... up to hours for a daily quota) spaces out retries.
     * - Anything else: retried up to [MAX_ATTEMPTS] times.
     */
    private suspend fun handleFailure(
        e: Exception, label: String, attempts: Int,
        save: suspend (status: RecordingStatus, attempts: Int, error: String?) -> Unit,
    ): Boolean {
        when {
            e is CancellationException -> {
                save(RecordingStatus.PENDING, attempts, null)
                throw e
            }
            e is FatalNotesException -> {
                Log.w(TAG, "Giving up on $label", e)
                save(RecordingStatus.FAILED, attempts, e.message)
                return true
            }
            e is HttpException && e.isRateLimited -> {
                Log.w(TAG, "Rate limited on $label; pausing the queue", e)
                save(RecordingStatus.PENDING, attempts, "$rateLimitWho rate limit reached. Retrying automatically.")
                rateLimited = true
                return false
            }
            else -> {
                Log.w(TAG, "Will retry $label", e)
                val next = attempts + 1
                val failed = next >= MAX_ATTEMPTS
                save(if (failed) RecordingStatus.FAILED else RecordingStatus.PENDING, next, e.message ?: e.javaClass.simpleName)
                return failed
            }
        }
    }

    companion object {
        private const val TAG = "ProcessQueueWorker"
        private const val NAME = "process-queue"
        private const val MAX_ATTEMPTS = 6

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<ProcessQueueWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(1))
                .build()
            // Append so an item that arrives mid-run is picked up by a follow-up run.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
