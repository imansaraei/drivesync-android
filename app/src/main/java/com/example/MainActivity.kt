package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import com.example.ui.VoiceNotesScreen
import com.example.ui.VoiceNotesViewModel
import com.example.ui.theme.MyApplicationTheme
import com.example.work.Notifier

class MainActivity : ComponentActivity() {

    private val viewModel: VoiceNotesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            handleNotificationIntent(intent)
            handleShareIntent(intent)
        }
        setContent {
            MyApplicationTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    VoiceNotesScreen(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
        handleShareIntent(intent)
    }

    /** Audio shared to DriveSync: copy it in so it's transcribed like any recording. */
    private fun handleShareIntent(intent: Intent?) {
        val uris = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        if (uris.isNotEmpty()) viewModel.importShared(uris)
        intent?.action = null // don't import again on rotation
    }

    /** Notification taps: open the recording, with the prompt picker for "Your transcription is ready". */
    private fun handleNotificationIntent(intent: Intent?) {
        val mediaId = intent?.getLongExtra(Notifier.EXTRA_PICK_PROMPT_FOR, -1L) ?: -1L
        if (mediaId > 0) {
            viewModel.openPromptPicker(mediaId)
            intent?.removeExtra(Notifier.EXTRA_PICK_PROMPT_FOR) // don't reopen on rotation
        }
        // "Recording stuck" / "Transcription failed" → open that recording.
        val openId = intent?.getLongExtra(Notifier.EXTRA_OPEN_RECORDING, -1L) ?: -1L
        if (openId > 0) {
            viewModel.openRecording(openId)
            intent?.removeExtra(Notifier.EXTRA_OPEN_RECORDING)
        }
    }
}
