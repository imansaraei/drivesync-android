package com.example.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.AppSettings
import com.example.data.db.AppDatabase
import java.time.Duration

/**
 * Every 15 minutes (Android's minimum for periodic work): notifies about recordings that have made no
 * progress for [AppSettings.STUCK_AFTER_MS]. Each stall is notified once; a recording that moves on and
 * stalls again is notified again.
 */
class StuckCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val settings = AppSettings.get(ctx).current
        if (!settings.enabled || !settings.notifyStuck) return Result.success()
        val stuck = AppDatabase.getDatabase(ctx).recordingDao().stuck(System.currentTimeMillis() - AppSettings.STUCK_AFTER_MS)

        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val notified = prefs.getStringSet(KEY_NOTIFIED, emptySet()).orEmpty()
        val current = stuck.associateBy { key(it.mediaId, it.updatedAtMs) }
        current.filterKeys { it !in notified }.values.forEach { r ->
            Notifier.recordingStuck(ctx, r.mediaId, r.displayName, r.error)
        }
        // Only remember stalls that are still current, so the set stays small.
        prefs.edit().putStringSet(KEY_NOTIFIED, current.keys).apply()
        return Result.success()
    }

    companion object {
        private const val NAME = "stuck-check"
        private const val PREFS = "stuck_check"
        private const val KEY_NOTIFIED = "notified"

        fun key(mediaId: Long, updatedAtMs: Long) = "$mediaId:$updatedAtMs"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<StuckCheckWorker>(Duration.ofMinutes(15)).build(),
            )
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }
}
