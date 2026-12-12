package com.example.work

import android.content.Context
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.Duration

/**
 * Detection without a long-running service: a WorkManager job with a MediaStore content-URI trigger.
 * The system wakes the app when audio is added, even if the app process is dead, and it respects Doze.
 * Content-URI triggers fire once, so ScanWorker re-arms the trigger after every run.
 * An hourly periodic scan catches anything a trigger missed.
 */
object RecordingWatcher {
    private const val TRIGGER = "scan-trigger"
    private const val PERIODIC = "scan-periodic"
    private const val SCAN_NOW = "scan-now"
    const val KEY_REARM = "rearm"

    fun start(context: Context, scanImmediately: Boolean = true) {
        armTrigger(context, ExistingWorkPolicy.KEEP)
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScanWorker>(Duration.ofHours(1)).build()
        )
        StuckCheckWorker.schedule(context)
        if (scanImmediately) scanNow(context)
    }

    fun stop(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(TRIGGER)
        wm.cancelUniqueWork(PERIODIC)
        StuckCheckWorker.cancel(context)
    }

    /** Called by ScanWorker from inside the running trigger job: queue the next trigger behind it. */
    fun rearm(context: Context) = armTrigger(context, ExistingWorkPolicy.APPEND_OR_REPLACE)

    fun scanNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            SCAN_NOW, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ScanWorker>().build()
        )
    }

    private fun armTrigger(context: Context, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<ScanWorker>()
            .setInputData(workDataOf(KEY_REARM to true))
            .setConstraints(
                Constraints.Builder()
                    .addContentUriTrigger(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true)
                    // Let the recorder finish writing and batch bursts of MediaStore changes.
                    .setTriggerContentUpdateDelay(Duration.ofSeconds(20))
                    .setTriggerContentMaxDelay(Duration.ofMinutes(2))
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(TRIGGER, policy, request)
    }
}
