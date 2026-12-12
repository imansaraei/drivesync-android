package com.example.work

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import com.example.data.model.Recording
import com.example.data.model.RecordingStatus

/** "Retry" for a recording's transcription, from a notification or the app. */
object RecordingActions {

    /** Queues the transcription again with the same service. */
    suspend fun retry(context: Context, mediaId: Long) =
        requeue(context, mediaId) { it }

    /**
     * Makes a new transcript with Gemini ("2nd try - Voice 001 - Transcript"). The earlier file and Doc stay;
     * the app only forgets them, and new prompt runs use the new transcript.
     */
    suspend fun transcribeAgain(context: Context, mediaId: Long) {
        val dao = AppDatabase.getDatabase(context).recordingDao()
        val rec = dao.get(mediaId)?.takeIf { it.transcript != null } ?: return
        dao.update(
            rec.copy(
                transcript = null, transcriptUri = null, transcriptDocId = null, transcriptDocUrl = null,
                transcriptEngine = null, engineState = null, transcriptRun = rec.transcriptRun + 1,
                status = RecordingStatus.PENDING, attempts = 0, error = null, updatedAtMs = System.currentTimeMillis(),
            )
        )
        ProcessQueueWorker.enqueue(context)
    }

    /**
     * Uses a transcript pasted from the Gemini app instead of the app's own transcription, which is dropped if it
     * is still running. An existing transcript is kept: the pasted one becomes the next run ("2nd try - …").
     */
    suspend fun usePastedTranscript(context: Context, mediaId: Long, text: String) {
        val dao = AppDatabase.getDatabase(context).recordingDao()
        val rec = dao.get(mediaId) ?: return
        var r = rec.copy(
            transcript = text, transcriptUri = null, transcriptDocId = null, transcriptDocUrl = null,
            transcriptEngine = Recording.ENGINE_GEMINI_APP, engineState = null,
            transcriptRun = if (rec.transcript != null) rec.transcriptRun + 1 else rec.transcriptRun,
            status = RecordingStatus.DONE, attempts = 0, error = null, updatedAtMs = System.currentTimeMillis(),
        )
        dao.update(r) // replaces the row on purpose: the pasted transcript wins
        r = dao.save(DriveSteps.writeLocalTranscript(context, r))
        NotificationManagerCompat.from(context).cancel(Notifier.problemId(mediaId))
        // The transcript Doc and folder copies; summaries waiting for a transcript run now.
        if (AppSettings.get(context).current.driveEmail != null) DriveSyncWorker.enqueueAll(context)
        ProcessQueueWorker.enqueue(context)
    }

    private suspend fun requeue(context: Context, mediaId: Long, change: (Recording) -> Recording) {
        val dao = AppDatabase.getDatabase(context).recordingDao()
        val rec = dao.get(mediaId) ?: return
        if (rec.transcript != null) return // already done; nothing to retry
        dao.update(
            change(rec).copy(
                status = RecordingStatus.PENDING, attempts = 0, error = null, updatedAtMs = System.currentTimeMillis(),
            )
        )
        NotificationManagerCompat.from(context).cancel(Notifier.problemId(mediaId))
        ProcessQueueWorker.enqueue(context)
    }
}
