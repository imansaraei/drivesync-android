package com.example.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import com.example.data.media.RecordingStore
import com.example.data.model.Recording

/** Finds new Voice Recorder files, queues them, and kicks the processing and Drive workers. */
class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        if (!settings.enabled) return Result.success()

        if (RecordingStore.hasAudioPermission(ctx)) {
            val dao = AppDatabase.getDatabase(ctx).recordingDao()
            RecordingStore.findRecordings(ctx, listOf(settings.recordingsPath, RecordingStore.importsRelativePath), settings.baselineSec).forEach { a ->
                dao.insertIfNew(
                    Recording(
                        mediaId = a.mediaId,
                        displayName = a.displayName,
                        relativePath = a.relativePath,
                        mimeType = a.mimeType,
                        sizeBytes = a.sizeBytes,
                        durationMs = a.durationMs,
                        dateAddedSec = a.dateAddedSec,
                    )
                )
            }
            val sdao = AppDatabase.getDatabase(ctx).summaryDao()
            if (dao.queue().isNotEmpty() || sdao.queue().isNotEmpty()) ProcessQueueWorker.enqueue(ctx)
            val driveBehind = sdao.needingDrive().isNotEmpty() || dao.needingDrive().any {
                (it.transcript != null && it.transcriptDocId == null) || (settings.backupAudio && it.audioDriveId == null)
            }
            if (settings.driveEmail != null && driveBehind) DriveSyncWorker.enqueueAll(ctx)
        }

        if (inputData.getBoolean(RecordingWatcher.KEY_REARM, false)) RecordingWatcher.rearm(ctx)
        return Result.success()
    }
}
