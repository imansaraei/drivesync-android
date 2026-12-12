package com.example.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

object Notifier {
    private const val CHANNEL_RESULTS = "voice_notes_results"
    private const val CHANNEL_ATTENTION = "voice_notes_attention"
    private const val ID_DRIVE_CONSENT = 1
    private const val ID_API_KEY = 2

    /** Intent extra (recording mediaId): open that recording with the prompt picker. */
    const val EXTRA_PICK_PROMPT_FOR = "pick_prompt_for"

    /** Intent extra (recording mediaId): open that recording's screen. */
    const val EXTRA_OPEN_RECORDING = "open_recording"

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, "Notes ready", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "A recording has been transcribed and summarized" }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ATTENTION, "Needs attention", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Setup problems that stop recordings from being processed" }
        )
    }

    /** A summary finished. Tapping opens its Doc when there is one, otherwise the app. */
    fun notesReady(context: Context, summaryId: Long, title: String?, preview: String?, docUrl: String?) {
        val intent = docUrl?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) } ?: appIntent(context)
        val text = preview?.take(300).orEmpty()
        post(
            context, summaryId.toInt() + 1000,
            NotificationCompat.Builder(context, CHANNEL_RESULTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title ?: "Notes ready")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending(context, summaryId.toInt() + 1000, intent))
                .setAutoCancel(true)
        )
    }

    /** Tapping opens the recording with the picker, so you choose prompts and folders for the transcript. */
    fun transcriptReady(context: Context, mediaId: Long, displayName: String) {
        val intent = appIntent(context).putExtra(EXTRA_PICK_PROMPT_FOR, mediaId)
        val text = "Tap to choose prompts and folders for “$displayName”, or leave it in Transcriptions."
        post(
            context, mediaId.toInt() + 500_000,
            NotificationCompat.Builder(context, CHANNEL_RESULTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Your transcription is ready")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                // A distinct request code per recording keeps each notification's extra.
                .setContentIntent(pending(context, mediaId.toInt() + 500_000, intent))
                .setAutoCancel(true)
        )
    }

    /** One notification slot per recording for "stuck" and "failed", so the newer one replaces the older. */
    fun problemId(mediaId: Long) = mediaId.toInt() + 700_000

    fun recordingStuck(context: Context, mediaId: Long, displayName: String, error: String?) =
        problem(
            context, mediaId, "Recording stuck: $displayName",
            "No progress for 30 minutes." + (error?.let { " Last error: $it" } ?: ""),
        )

    fun transcriptionFailed(context: Context, mediaId: Long, displayName: String, error: String?) =
        problem(context, mediaId, "Transcription failed: $displayName", error ?: "Unknown error")

    /** The Urgent folder is ready; tapping opens it in Drive. Replaces any earlier urgent notice for this recording. */
    fun urgentReady(context: Context, mediaId: Long, displayName: String, folderUrl: String) {
        val id = mediaId.toInt() + 900_000
        val text = "Audio and the transcription prompt are in Drive. Tap to open the folder, then follow “Open me first”."
        post(
            context, id,
            NotificationCompat.Builder(context, CHANNEL_ATTENTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Urgent folder ready: $displayName")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending(context, id, Intent(Intent.ACTION_VIEW, Uri.parse(folderUrl))))
                .setAutoCancel(true)
        )
    }

    fun urgentFailed(context: Context, mediaId: Long, displayName: String, error: String) {
        val id = mediaId.toInt() + 900_000
        post(
            context, id,
            NotificationCompat.Builder(context, CHANNEL_ATTENTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Urgent folder failed: $displayName")
                .setContentText(error)
                .setStyle(NotificationCompat.BigTextStyle().bigText(error))
                .setContentIntent(pending(context, id, appIntent(context).putExtra(EXTRA_OPEN_RECORDING, mediaId)))
                .setAutoCancel(true)
        )
    }

    /** Tap opens the recording; the buttons retry, or prepare the Urgent folder to transcribe by hand. */
    private fun problem(context: Context, mediaId: Long, title: String, text: String) {
        val id = problemId(mediaId)
        val builder = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending(context, id, appIntent(context).putExtra(EXTRA_OPEN_RECORDING, mediaId)))
            .setAutoCancel(true)
            .addAction(0, "Retry", actionIntent(context, NotificationActionReceiver.ACTION_RETRY, mediaId, id))
            .addAction(0, "Urgent", actionIntent(context, NotificationActionReceiver.ACTION_URGENT, mediaId, id + 100_000))
        post(context, id, builder)
    }

    private fun actionIntent(context: Context, action: String, mediaId: Long, requestCode: Int) = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, NotificationActionReceiver::class.java).setAction(action)
            .putExtra(NotificationActionReceiver.EXTRA_MEDIA_ID, mediaId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun driveConsentNeeded(context: Context) = attention(
        context, ID_DRIVE_CONSENT, "Reconnect Google Drive",
        "Drive access was revoked or expired. Open the app and tap Connect."
    )

    fun apiKeyMissing(context: Context) = attention(
        context, ID_API_KEY, "Gemini API key needed",
        "Recordings are waiting. Open the app and add your free Gemini API key."
    )

    private fun attention(context: Context, id: Int, title: String, text: String) = post(
        context, id,
        NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending(context, id, appIntent(context)))
            .setAutoCancel(true)
    )

    private fun appIntent(context: Context) =
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun pending(context: Context, requestCode: Int, intent: Intent) = PendingIntent.getActivity(
        context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun post(context: Context, id: Int, builder: NotificationCompat.Builder) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }
}
