package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.MeetingNotes
import com.example.ai.NoteNames
import com.example.ai.PastedTranscript
import com.example.data.model.Folder
import com.example.data.model.Prompt
import com.example.data.model.Recording
import com.example.data.model.RecordingStatus
import com.example.data.model.Summary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingDetailScreen(
    viewModel: VoiceNotesViewModel,
    snackbar: SnackbarHostState,
    mediaId: Long,
    /** Opened from the "Your transcription is ready" notification: show the prompts-and-folders picker straight away. */
    openPicker: Boolean = false,
    onBack: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val context = LocalContext.current
    val rec by remember(mediaId) { viewModel.recording(mediaId) }.collectAsState(initial = null)
    val summaries by remember(mediaId) { viewModel.summaries(mediaId) }.collectAsState(initial = emptyList())
    val prompts by viewModel.prompts.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val links by remember(mediaId) { viewModel.recordingFolders(mediaId) }.collectAsState(initial = emptyList())
    var picking by remember { mutableStateOf(openPicker) }
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    var confirmRetranscribe by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        summaries.firstOrNull { it.status == RecordingStatus.DONE }?.title ?: rec?.displayName ?: "Recording",
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton(onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val r = rec
        if (r == null) {
            Spacer(Modifier.fillMaxSize().padding(padding))
            return@Scaffold
        }

        Column(
            Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${MeetingNotes.formatDate(r.dateAddedSec * 1000)} · ${MeetingNotes.formatDuration(r.durationMs)} · ${r.displayName}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Transcript: made once from the audio; every summary is written from it.
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Transcript", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TranscriptStatusChip(r)
                    }
                    r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    val usedKey = when (r.transcriptEngine) {
                        Recording.ENGINE_GEMINI_BACKUP -> "Transcribed with the backup Gemini key"
                        Recording.ENGINE_GEMINI_APP -> "Pasted from the Gemini app"
                        Recording.ENGINE_GROQ -> "Transcribed with Groq Whisper (no speaker labels)"
                        else -> null
                    }
                    if (r.transcript != null && usedKey != null) {
                        Text(
                            usedKey,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // Not transcribed yet and not running right now: let the user push it along.
                    if (r.transcript == null && (r.status == RecordingStatus.FAILED || r.status == RecordingStatus.PENDING)) {
                        OutlinedButton(onClick = { viewModel.retryTranscription(r.mediaId) }) { Text("Retry") }
                    }
                    if (r.transcript == null && r.status == RecordingStatus.DONE) {
                        Text(
                            "Made before transcripts were saved separately. Running a prompt transcribes it first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        r.transcriptDocUrl?.let { url -> TextButton(onClick = { openUrl(context, url) }) { Text("Open Doc") } }
                        r.transcriptUri?.let { uri -> TextButton(onClick = { openLocal(context, uri) }) { Text("File") } }
                        r.audioUrl?.let { url -> TextButton(onClick = { openUrl(context, url) }) { Text("Audio in Drive") } }
                        if (r.transcript != null) {
                            TextButton(onClick = { showTranscript = !showTranscript }) { Text(if (showTranscript) "Hide" else "Show") }
                        }
                    }
                    if (showTranscript) {
                        r.transcript?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
                    }
                    if (r.transcript != null && r.status != RecordingStatus.PROCESSING) {
                        OutlinedButton(onClick = { confirmRetranscribe = true }) { Text("Transcribe again") }
                    }
                }
            }

            Button(onClick = { picking = true }, enabled = r.status != RecordingStatus.PROCESSING) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Prompts and folders…")
            }

            // Folders this recording was added to; each holds a copy of the transcript.
            if (links.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Folders", style = MaterialTheme.typography.titleSmall)
                        links.forEach { link ->
                            val folder = folders.firstOrNull { it.id == link.folderId } ?: return@forEach
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(folder.name, modifier = Modifier.weight(1f))
                                val url = link.docUrl
                                if (url != null && link.copiedRun == r.transcriptRun) {
                                    TextButton(onClick = { openUrl(context, url) }) { Text("Open copy") }
                                } else {
                                    Text(
                                        if (r.transcript == null) "After transcription" else "Copying…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Urgent: audio and prompt in Drive, to transcribe by hand in the Gemini app right away.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { viewModel.makeUrgent(r.mediaId) }) { Text("Urgent: use Gemini app") }
                r.urgentFolderUrl?.let { url -> TextButton(onClick = { openUrl(context, url) }) { Text("Open Urgent folder") } }
            }
            // Quicker still: copy the prompt, then share the audio straight to the Gemini app.
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { copyTranscriptionPrompt(context) }) { Text("Copy prompt") }
                TextButton(onClick = { shareAudio(context, r) }) { Text("Share to Gemini") }
            }
            // Then bring Gemini's transcript back: it replaces the app's own transcription.
            TextButton(onClick = {
                val clip = clipboardText(context)
                if (clip.isNullOrBlank()) {
                    android.widget.Toast.makeText(context, "Copy the transcript in Gemini first", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    pasted = PastedTranscript.clean(clip)
                }
            }) { Text("Paste transcript from Gemini") }

            Text(
                when {
                    summaries.isNotEmpty() -> "Summaries"
                    r.transcript != null -> "No summaries yet. Tap “Prompts and folders…” to turn the transcript into notes."
                    else -> "No summaries yet."
                },
                style = MaterialTheme.typography.titleSmall,
            )
            summaries.forEach { s -> SummaryCard(r, s, onRetry = { viewModel.retrySummary(s) }) }
            Spacer(Modifier.size(24.dp))
        }
    }

    val current = rec
    if (confirmRetranscribe && current != null) {
        AlertDialog(
            onDismissRequest = { confirmRetranscribe = false },
            title = { Text("Transcribe again?") },
            text = {
                Text(
                    "Gemini makes a new transcript: “${NoteNames.transcript(current.displayName, current.transcriptRun + 1)}”. " +
                        "The current transcript and its Doc are kept. Summaries already made stay as they are; " +
                        "run prompts again once the new transcript is ready."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmRetranscribe = false; viewModel.transcribeAgain(current.mediaId) }) {
                    Text("Transcribe again")
                }
            },
            dismissButton = { TextButton(onClick = { confirmRetranscribe = false }) { Text("Cancel") } },
        )
    }
    val pastedText = pasted
    if (pastedText != null && current != null) {
        PasteTranscriptDialog(
            initial = pastedText,
            nextName = NoteNames.transcript(current.displayName, current.transcriptRun + if (current.transcript != null) 1 else 0),
            replacing = current.transcript != null,
            onDismiss = { pasted = null },
            onConfirm = { text ->
                pasted = null
                scope.launch {
                    viewModel.usePastedTranscript(current.mediaId, text)
                    picking = true // next: prompts and folders
                }
            },
        )
    }
    if (picking && current != null) {
        ChoicesDialog(
            prompts = prompts,
            folders = folders,
            assigned = links.map { it.folderId }.toSet(),
            nextName = { p ->
                val run = (summaries.filter { it.promptName == p.name }.maxOfOrNull { it.run } ?: 0) + 1
                NoteNames.summary(current.displayName, p.name, run)
            },
            needsTranscript = current.transcript == null,
            onAddFolder = viewModel::addFolder,
            onDismiss = { picking = false },
            onManagePrompts = { picking = false; onOpenLibrary() },
            onConfirm = { chosen, folderIds -> picking = false; viewModel.applyChoices(current.mediaId, chosen, folderIds) },
        )
    }
}

@Composable
private fun SummaryCard(rec: Recording, s: Summary, onRetry: () -> Unit) {
    val context = LocalContext.current
    var expanded by rememberSaveable(s.id) { mutableStateOf(false) }
    val notes = remember(s.notesJson) { s.notesJson?.let { runCatching { MeetingNotes.fromJson(it) }.getOrNull() } }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    NoteNames.summary(rec.displayName, s.promptName, s.run),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                SummaryStatusChip(s)
            }
            s.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold) }
            if (!expanded) {
                s.preview?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            }
            s.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                s.docUrl?.let { url -> TextButton(onClick = { openUrl(context, url) }) { Text("Open Doc") } }
                s.localNotesUri?.let { uri -> TextButton(onClick = { openLocal(context, uri) }) { Text("File") } }
                if (notes != null) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Show") }
                if (s.status == RecordingStatus.FAILED) TextButton(onClick = onRetry) { Text("Retry") }
            }
            if (expanded && notes != null) {
                HorizontalDivider()
                NotesBody(notes)
            }
        }
    }
}

/** Free-form Markdown notes as text; notes from older app versions with their fixed sections. */
@Composable
private fun NotesBody(notes: MeetingNotes) {
    val markdown = notes.markdown
    if (markdown != null) {
        SelectionContainer { Text(markdown, style = MaterialTheme.typography.bodyMedium) }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section("Summary") { Text(notes.summary, style = MaterialTheme.typography.bodyMedium) }
        if (notes.actionItems.isNotEmpty()) Section("Action items") {
            notes.actionItems.forEach { a ->
                val extras = listOfNotNull(a.owner, a.due?.let { "due $it" }).joinToString(", ")
                Text("☐ ${a.task}" + if (extras.isEmpty()) "" else " — $extras", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (notes.keyPoints.isNotEmpty()) Section("Key points") {
            notes.keyPoints.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }
        if (notes.decisions.isNotEmpty()) Section("Decisions") {
            notes.decisions.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/**
 * After a transcript: optional prompts to run (notes go to Prompted/<prompt>) and optional folders that get a copy of
 * the transcript. Choosing nothing leaves the transcript in Transcriptions only.
 */
@Composable
private fun ChoicesDialog(
    prompts: List<Prompt>,
    folders: List<Folder>,
    assigned: Set<Long>,
    nextName: (Prompt) -> String,
    needsTranscript: Boolean,
    onAddFolder: suspend (String) -> Boolean,
    onDismiss: () -> Unit,
    onManagePrompts: () -> Unit,
    onConfirm: (List<Prompt>, Set<Long>) -> Unit,
) {
    var promptIds by remember { mutableStateOf(emptySet<Long>()) }
    var folderIds by remember(assigned) { mutableStateOf(assigned) }
    var newFolder by remember { mutableStateOf("") }
    var justAdded by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // Tick a folder made from this dialog once it shows up in the list.
    LaunchedEffect(folders, justAdded) {
        val added = justAdded ?: return@LaunchedEffect
        folders.firstOrNull { it.name.equals(added, ignoreCase = true) }?.let { folderIds = folderIds + it.id; justAdded = null }
    }
    val chosen = prompts.filter { it.id in promptIds }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Prompts and folders") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Both are optional. The transcript always stays in Transcriptions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Run prompts", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                prompts.forEach { p ->
                    CheckRow(p.name, p.id in promptIds) { on -> promptIds = if (on) promptIds + p.id else promptIds - p.id }
                }
                if (chosen.isNotEmpty()) {
                    Text(
                        "Creates ${chosen.joinToString { "“${nextName(it)}”" }} in Prompted." +
                            if (needsTranscript) " The recording is transcribed first." else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onManagePrompts) { Text("Manage prompts") }

                Text("Add to folders", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                if (folders.isEmpty()) {
                    Text(
                        "No folders yet. Add one below, e.g. Work or Personal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                folders.forEach { f ->
                    CheckRow(f.name, f.id in folderIds) { on -> folderIds = if (on) folderIds + f.id else folderIds - f.id }
                }
                if ((assigned - folderIds).isNotEmpty()) {
                    Text(
                        "Copies already in unticked folders stay in Drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newFolder, onValueChange = { newFolder = it }, singleLine = true,
                        label = { Text("New folder") }, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        val name = newFolder.trim()
                        scope.launch { if (onAddFolder(name)) { justAdded = name; newFolder = "" } }
                    }) { Text("Add") }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(chosen, folderIds) },
                enabled = chosen.isNotEmpty() || folderIds != assigned,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Skip") } },
    )
}

/** The cleaned transcript from the clipboard, editable before it's saved. */
@Composable
private fun PasteTranscriptDialog(
    initial: String,
    nextName: String,
    replacing: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Use Gemini's transcript?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Saved as “$nextName”. The app stops its own transcription of this recording." +
                        if (replacing) " The current transcript is kept." else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    textStyle = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank()) { Text("Use transcript") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onChange, role = Role.Checkbox)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}
