package com.example.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Handles the "Retry" and "Urgent" buttons on stuck / failed notifications without opening the app. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mediaId = intent.getLongExtra(EXTRA_MEDIA_ID, -1L).takeIf { it > 0 } ?: return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val message = when (intent.action) {
                    ACTION_RETRY -> { RecordingActions.retry(app, mediaId); "Retrying transcription" }
                    ACTION_URGENT -> { UrgentWorker.enqueue(app, mediaId); "Preparing the Urgent folder in Drive" }
                    else -> null
                }
                if (message != null) withContext(Dispatchers.Main) { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_RETRY = "com.example.action.RETRY_TRANSCRIPTION"
        const val ACTION_URGENT = "com.example.action.URGENT"
        const val EXTRA_MEDIA_ID = "media_id"
    }
}
