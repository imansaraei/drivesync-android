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
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import com.example.data.drive.DriveConsentRequiredException
import com.example.data.media.RecordingStore
import com.example.data.model.RecordingStatus
import com.example.net.HttpException
import kotlinx.coroutines.CancellationException
import java.time.Duration

/**
 * Catches up Drive work for recordings and summaries:
 * - "docs" run: creates transcript and summary Docs that couldn't be created during processing, and the transcript
 *   copies for the folders a recording was added to.
 * - "audio" run: uploads the original audio as soon as the recording is found (any network, before transcription
 *   finishes) and adds its link to Docs that already exist. It never creates a Doc; it queues a docs run for
 *   the summary links.
 */
class DriveSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        if (settings.driveEmail == null) return Result.success()
        // Two chains run side by side: "audio" only uploads audio; "docs" is the only one that creates Docs, so two
        // runs never race to create the same Doc (Drive's find-then-create can't stop that).
        val audioRun = inputData.getBoolean(KEY_AUDIO, false)
        if (audioRun && !settings.backupAudio) return Result.success()
        val dao = AppDatabase.getDatabase(ctx).recordingDao()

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

        val sdao = AppDatabase.getDatabase(ctx).summaryDao()
        var retryLater = false

        if (audioRun) {
            var uploaded = false
            for (initial in dao.needingDrive()) {
                if (isStopped) break
                if (initial.audioDriveId != null) continue
                try {
                    val r = DriveSteps.pushAudio(ctx, dao, sdao, client, folders, initial)
                    if (r.audioDriveId != null) uploaded = true
                    // Still being recorded: try again shortly.
                    else if (RecordingStore.find(ctx, r.mediaId) != null) retryLater = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Audio upload failed for ${initial.displayName}", e)
                    retryLater = true
                    if (e is HttpException && e.isRateLimited) break
                }
            }
            // Summary Docs get the new audio link in the docs run.
            if (uploaded) enqueueDocs(ctx)
            return if (retryLater) Result.retry() else Result.success()
        }

        // Missing transcript Docs.
        for (initial in dao.needingDrive()) {
            if (isStopped) break
            var r = dao.get(initial.mediaId) ?: continue // fresh: the list may be minutes old by now
            try {
                if (r.status == RecordingStatus.DONE && r.transcript != null && r.transcriptDocId == null) {
                    r = DriveSteps.pushTranscriptDoc(dao, client, folders, r)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Drive step failed for ${r.displayName}", e)
                // Re-read: transcription may have moved this row on. Its own errors take priority until it's done.
                dao.get(r.mediaId)?.takeIf { it.status == RecordingStatus.DONE }
                    ?.let { dao.save(it.copy(error = "Drive: ${e.message}")) }
                retryLater = true
                if (e is HttpException && e.isRateLimited) break // back off instead of hammering Drive
            }
        }

        // Transcript copies for the folders a recording was added to.
        val fdao = AppDatabase.getDatabase(ctx).folderDao()
        for (mediaId in fdao.pendingCopies().map { it.mediaId }.distinct()) {
            if (isStopped) break
            val rec = dao.get(mediaId) ?: continue
            try {
                DriveSteps.pushFolderCopies(fdao, client, folders, rec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Folder copy failed for ${rec.displayName}", e)
                retryLater = true
                if (e is HttpException && e.isRateLimited) break
            }
        }

        // Summaries: missing Docs, and Docs that should now link to the uploaded audio.
        for (initial in sdao.needingDrive()) {
            if (isStopped) break
            val rec = dao.get(initial.mediaId) ?: continue
            val addLink = initial.docNeedsAudioLink && rec.audioUrl != null
            if (initial.docId != null && !addLink) continue
            var s = initial
            try {
                if (addLink) s = DriveSteps.writeLocalSummary(ctx, rec, s).also { sdao.update(it) }
                s = DriveSteps.pushSummaryDoc(ctx, sdao, client, folders, rec, s)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Drive step failed for ${rec.displayName} / ${s.promptName}", e)
                sdao.update(s.copy(error = "Drive: ${e.message}"))
                retryLater = true
                if (e is HttpException && e.isRateLimited) break
            }
        }
        return if (retryLater) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "DriveSyncWorker"
        private const val KEY_AUDIO = "audio"

        fun enqueueAll(context: Context) {
            enqueueDocs(context)
            val wm = WorkManager.getInstance(context)
            if (AppSettings.get(context).current.backupAudio) {
                wm.enqueueUniqueWork(
                    // APPEND: never interrupt an upload in progress; a recording found meanwhile goes next.
                    "drive-audio", ExistingWorkPolicy.APPEND_OR_REPLACE,
                    request(audio = true, Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                )
            }
        }

        /** Doc work only. Runs one at a time (APPEND), so a Doc is never created twice. */
        fun enqueueDocs(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "drive-docs", ExistingWorkPolicy.APPEND_OR_REPLACE,
                request(audio = false, Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            )
        }

        private fun request(audio: Boolean, constraints: Constraints) = OneTimeWorkRequestBuilder<DriveSyncWorker>()
            .setInputData(workDataOf(KEY_AUDIO to audio))
            .setConstraints(constraints)
            // Audio: steady 2-minute retries, so a recording that was still being made is uploaded soon after it ends.
            .setBackoffCriteria(
                if (audio) BackoffPolicy.LINEAR else BackoffPolicy.EXPONENTIAL,
                Duration.ofMinutes(if (audio) 2 else 5),
            )
            .build()
    }
}
