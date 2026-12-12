package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.ai.MeetingNotes
import com.example.data.AppSettings
import com.example.data.media.RecordingStore
import com.example.data.model.Recording
import com.example.work.Urgent
import com.example.ai.GeminiNotesEngine
import com.example.data.model.RecordingStatus
import com.example.data.model.Summary

/** App host: a tiny back stack of string routes (home, library, prompt/<id|new|copy:id>, rec/<mediaId>). */
@Composable
fun VoiceNotesScreen(viewModel: VoiceNotesViewModel) {
    var stack by rememberSaveable { mutableStateOf(listOf("home")) }
    val route = stack.last()
    val go: (String) -> Unit = { stack = stack + it }
    val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    BackHandler(enabled = stack.size > 1, onBack = back)

    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() }
    }

    // From a notification: go to that recording (with the prompt picker open for "transcription ready").
    val openRoute by viewModel.openRoute.collectAsState()
    LaunchedEffect(openRoute) {
        openRoute?.let { route ->
            stack = listOf("home", route)
            viewModel.routeOpened()
        }
    }

    when {
        route == "folders" -> FoldersScreen(viewModel, snackbar, onBack = back)
        route == "library" -> PromptLibraryScreen(viewModel, snackbar, onBack = back, onOpen = { go("prompt/$it") })
        route.startsWith("prompt/") -> PromptEditorScreen(
            viewModel, snackbar, route.removePrefix("prompt/"), onBack = back, onOpen = { go("prompt/$it") },
        )
        route.startsWith("rec/") -> RecordingDetailScreen(
            viewModel, snackbar,
            mediaId = route.removePrefix("rec/").substringBefore('?').toLong(),
            openPicker = route.endsWith("?pick"),
            onBack = back, onOpenLibrary = { go("library") },
        )
        else -> HomeScreen(
            viewModel, snackbar, onOpenLibrary = { go("library") }, onOpenFolders = { go("folders") },
            onOpenRecording = { go("rec/$it") },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    viewModel: VoiceNotesViewModel,
    snackbar: SnackbarHostState,
    onOpenLibrary: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenRecording: (Long) -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val device by viewModel.device.collectAsState()
    val recordings by viewModel.recordings.collectAsState()
    val summaries by viewModel.summariesByRecording.collectAsState()
    val connecting by viewModel.connecting.collectAsState()
    val defaultPrompt by viewModel.defaultPrompt.collectAsState()
    val folders by viewModel.folders.collectAsState()
    var notificationsGranted by remember { mutableStateOf(hasNotificationPermission(context)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshDeviceStatus()
        notificationsGranted = hasNotificationPermission(context)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refreshDeviceStatus()
        notificationsGranted = hasNotificationPermission(context)
    }
    val consentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onDriveConsentResult(it.data)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Voice Notes") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                AutoProcessCard(
                    enabled = settings.enabled,
                    ready = device.audioPermission && settings.geminiApiKey.isNotBlank(),
                    onToggle = viewModel::setEnabled,
                    onScan = viewModel::scanNow,
                )
            }
            item {
                SetupCard {
                    SetupRow(Icons.Filled.Mic, "Recordings access", "Read Samsung Voice Recorder files", device.audioPermission, "Allow") {
                        permissionLauncher.launch(arrayOf(RecordingStore.audioPermission))
                    }
                    SetupRow(Icons.Filled.Notifications, "Notifications", "Get told when notes are ready", notificationsGranted, "Allow") {
                        permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    }
                    ApiKeyRow(
                        "Gemini API key", settings.geminiApiKey, emptyHint = "Free from Google AI Studio",
                        onSave = viewModel::saveApiKey, onGetKey = { openUrl(context, "https://aistudio.google.com/apikey") },
                    )
                    ApiKeyRow(
                        "Backup Gemini key", settings.backupGeminiKey,
                        emptyHint = "Optional: key from another Google account, used when the main key hits its limit",
                        onSave = viewModel::saveBackupKey,
                        onGetKey = { openUrl(context, "https://aistudio.google.com/apikey") },
                    )
                    SetupRow(
                        Icons.Filled.CloudUpload, "Google Drive",
                        settings.driveEmail?.let { "Files go to the “DriveSync” folder in $it" } ?: "Save notes as Google Docs (optional)",
                        settings.driveEmail != null,
                        if (connecting) "…" else if (settings.driveEmail != null) "Disconnect" else "Connect",
                        alwaysShowAction = true,
                    ) {
                        if (settings.driveEmail != null) viewModel.disconnectDrive()
                        else viewModel.connectDrive { consentLauncher.launch(it) }
                    }
                    SetupRow(
                        Icons.Filled.BatteryChargingFull, "Battery: unrestricted",
                        "Stops Samsung from putting the app to sleep", device.batteryUnrestricted, "Allow",
                    ) {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                        )
                    }
                }
            }
            item {
                AdvancedCard(
                    path = settings.recordingsPath,
                    model = settings.model,
                    backupAudio = settings.backupAudio,
                    autoSummarize = settings.autoSummarize,
                    onAutoSummarize = viewModel::setAutoSummarize,
                    notifyStuck = settings.notifyStuck,
                    onNotifyStuck = viewModel::setNotifyStuck,
                    onPath = viewModel::saveRecordingsPath,
                    loadFolders = viewModel::audioFolders,
                    onModel = viewModel::saveModel,
                    onBackupAudio = viewModel::setBackupAudio,
                    onIncludeOlder = viewModel::includeOlderRecordings,
                    onRetryFailed = { viewModel.retryFailed() },
                )
            }
            item {
                PromptLibraryCard(defaultName = defaultPrompt?.name, autoSummarize = settings.autoSummarize, onOpen = onOpenLibrary)
            }
            item { FoldersCard(count = folders.size, onOpen = onOpenFolders) }
            item {
                Text(
                    if (recordings.isEmpty()) "No recordings yet. Record something in Voice Recorder." else "Recordings",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(recordings, key = { it.mediaId }) { rec ->
                RecordingCard(rec, summaries[rec.mediaId].orEmpty(), onClick = { onOpenRecording(rec.mediaId) })
            }
        }
    }
}

@Composable
private fun AutoProcessCard(enabled: Boolean, ready: Boolean, onToggle: (Boolean) -> Unit, onScan: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-process new recordings", style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !ready -> "Finish setup below first"
                            enabled -> "On: new recordings get a transcript, summary and action items"
                            else -> "Off"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }
            if (enabled) {
                TextButton(onClick = onScan) { Text("Scan now") }
            }
        }
    }
}

@Composable
private fun SetupCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text("Setup", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            content()
        }
    }
}

@Composable
private fun SetupRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    alwaysShowAction: Boolean = false,
    onAction: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
            contentDescription = if (done) "Done" else "Not done",
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.width(12.dp))
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!done || alwaysShowAction) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun ApiKeyRow(title: String, current: String, emptyHint: String, onSave: (String) -> Unit, onGetKey: () -> Unit) {
    var editing by rememberSaveable(title) { mutableStateOf(false) }
    var draft by rememberSaveable(title) { mutableStateOf("") }
    SetupRow(
        Icons.Filled.Key, title,
        if (current.isBlank()) emptyHint else "Saved (…${current.takeLast(4)})",
        current.isNotBlank(), if (current.isBlank()) "Add" else "Change", alwaysShowAction = true,
    ) { editing = !editing; draft = "" }
    if (editing) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Paste API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row {
                TextButton(onClick = onGetKey) { Text("Get a free key") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { editing = false }) { Text("Cancel") }
                Button(onClick = { onSave(draft); editing = false }, enabled = draft.isNotBlank()) { Text("Save") }
            }
        }
    }
}

@Composable
private fun AdvancedCard(
    path: String,
    model: String,
    backupAudio: Boolean,
    autoSummarize: Boolean,
    onAutoSummarize: (Boolean) -> Unit,
    notifyStuck: Boolean,
    onNotifyStuck: (Boolean) -> Unit,
    onPath: (String) -> Unit,
    loadFolders: suspend () -> List<Pair<String, Int>>,
    onModel: (String) -> Unit,
    onBackupAudio: (Boolean) -> Unit,
    onIncludeOlder: () -> Unit,
    onRetryFailed: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var pathDraft by rememberSaveable(path) { mutableStateOf(path) }
    var modelDraft by rememberSaveable(model) { mutableStateOf(model) }
    var confirmOlder by remember { mutableStateOf(false) }
    var pickingFolder by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Options", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Show") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Recordings folder")
                    Text(path, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { pickingFolder = true }) { Text("Choose") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Summarize automatically")
                    Text(
                        if (autoSummarize) "On: the default prompt runs after each transcription"
                        else "Off: you get a notification to choose a prompt",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = autoSummarize, onCheckedChange = onAutoSummarize)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Notify when a recording is stuck")
                    Text("After 30 minutes without progress, or when it fails", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = notifyStuck, onCheckedChange = onNotifyStuck)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Back up audio to Drive")
                    Text("Uploads as soon as a recording is found, on any network", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = backupAudio, onCheckedChange = onBackupAudio)
            }
            if (expanded) {
                Spacer(Modifier.size(8.dp))
                OutlinedTextField(
                    value = pathDraft, onValueChange = { pathDraft = it },
                    label = { Text("Recordings folder") },
                    supportingText = { Text("Default: ${AppSettings.DEFAULT_RECORDINGS_PATH}") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = modelDraft, onValueChange = { modelDraft = it },
                    label = { Text("Gemini model") },
                    supportingText = { Text("Default: ${AppSettings.DEFAULT_MODEL} (free tier)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onPath(pathDraft); onModel(modelDraft) }) { Text("Save") }
                    OutlinedButton(onClick = onRetryFailed) { Text("Retry failed") }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedButton(onClick = { confirmOlder = true }) { Text("Also process older recordings") }
            }
        }
    }

    if (pickingFolder) {
        FolderPickerDialog(
            load = loadFolders,
            current = path,
            onDismiss = { pickingFolder = false },
            onPick = { folder -> pickingFolder = false; onPath(folder) },
        )
    }

    if (confirmOlder) {
        AlertDialog(
            onDismissRequest = { confirmOlder = false },
            title = { Text("Process all existing recordings?") },
            text = { Text("Every recording already in the folder will be sent to Gemini one by one. With many files this can use up the free tier's daily limit.") },
            confirmButton = { TextButton(onClick = { confirmOlder = false; onIncludeOlder() }) { Text("Process all") } },
            dismissButton = { TextButton(onClick = { confirmOlder = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Lists the folders that hold audio this app can actually read (from MediaStore), so the choice always works.
 * Folders inside Android/data never appear: Android doesn't let other apps read them.
 */
@Composable
private fun FolderPickerDialog(
    load: suspend () -> List<Pair<String, Int>>,
    current: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var folders by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    LaunchedEffect(Unit) { folders = load() }
    val list = folders

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose recordings folder") },
        text = {
            Column {
                when {
                    list == null -> CircularProgressIndicator(Modifier.padding(16.dp))
                    list.isEmpty() -> Text("No audio found. Allow “Recordings access” in Setup first.")
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(list, key = { it.first }) { (folder, count) ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .selectable(selected = folder == current, onClick = { onPick(folder) }, role = Role.RadioButton)
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = folder == current, onClick = null)
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(folder.trimEnd('/'), style = MaterialTheme.typography.bodyMedium)
                                    Text("$count audio file(s)", style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Text(
                    "Recorder not listed? Some, like Xiaomi Recorder, save inside Android/data, which other apps " +
                        "can't read. Open the recording there and tap Share → DriveSync instead.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun FoldersCard(count: Int, onOpen: () -> Unit) {
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Folder, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Folders", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (count == 0) "Sort transcripts into folders like Work or Personal" else "$count folder(s) in DriveSync",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpen) { Text("Manage") }
        }
    }
}

@Composable
private fun PromptLibraryCard(defaultName: String?, autoSummarize: Boolean, onOpen: () -> Unit) {
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.AutoAwesome, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Prompt library", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (autoSummarize) "New recordings use: ${defaultName ?: "Meeting notes"}"
                    else "You choose a prompt after each transcription",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onOpen) { Text("Manage") }
        }
    }
}

@Composable
private fun RecordingCard(rec: Recording, summaries: List<Summary>, onClick: () -> Unit) {
    val context = LocalContext.current
    val latest = summaries.firstOrNull { it.status == RecordingStatus.DONE }
    val error = rec.error ?: summaries.firstOrNull()?.error
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        latest?.title ?: rec.title ?: rec.displayName,
                        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${MeetingNotes.formatDate(rec.dateAddedSec * 1000)} · ${MeetingNotes.formatDuration(rec.durationMs)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                RecordingStatusChip(rec, summaries)
            }
            (latest?.preview ?: rec.summary)?.let {
                Spacer(Modifier.size(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            error?.let {
                Spacer(Modifier.size(6.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                latest?.docUrl?.let { url -> TextButton(onClick = { openUrl(context, url) }) { Text("Open Doc") } }
                if (latest?.docUrl == null) latest?.localNotesUri?.let { uri -> TextButton(onClick = { openLocal(context, uri) }) { Text("Notes file") } }
                (rec.transcriptDocUrl?.let { url -> { openUrl(context, url) } } ?: rec.transcriptUri?.let { uri -> { openLocal(context, uri) } })
                    ?.let { open -> TextButton(onClick = open) { Text("Transcript") } }
            }
        }
    }
}

/** One chip for the whole recording: transcription first, then its summaries (newest first). */
@Composable
private fun RecordingStatusChip(rec: Recording, summaries: List<Summary>) {
    val scheme = MaterialTheme.colorScheme
    when (rec.status) {
        RecordingStatus.PENDING -> StatusChip(if (rec.error != null) "Retrying" else "Queued", scheme.secondaryContainer)
        RecordingStatus.PROCESSING -> StatusChip("Transcribing", scheme.tertiaryContainer, busy = true)
        RecordingStatus.FAILED -> StatusChip("Failed", scheme.errorContainer)
        RecordingStatus.DONE -> when {
            summaries.any { it.status == RecordingStatus.PROCESSING } -> StatusChip("Summarizing", scheme.tertiaryContainer, busy = true)
            summaries.any { it.status == RecordingStatus.PENDING } -> StatusChip("Queued", scheme.secondaryContainer)
            summaries.firstOrNull()?.status == RecordingStatus.FAILED -> StatusChip("Failed", scheme.errorContainer)
            summaries.isEmpty() && rec.transcript != null -> StatusChip("Choose a prompt", scheme.secondaryContainer)
            summaries.firstOrNull()?.docId != null -> StatusChip("In Drive", scheme.primaryContainer)
            else -> StatusChip("Notes ready", scheme.primaryContainer)
        }
    }
}

@Composable
internal fun StatusChip(label: String, color: androidx.compose.ui.graphics.Color, busy: Boolean = false) {
    Surface(color = color, shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Status of a single summary (detail screen). */
@Composable
internal fun SummaryStatusChip(s: Summary) {
    val scheme = MaterialTheme.colorScheme
    when (s.status) {
        RecordingStatus.PENDING -> StatusChip(if (s.error != null) "Retrying" else "Queued", scheme.secondaryContainer)
        RecordingStatus.PROCESSING -> StatusChip("Summarizing", scheme.tertiaryContainer, busy = true)
        RecordingStatus.DONE -> StatusChip(if (s.docId == null) "Ready" else "In Drive", scheme.primaryContainer)
        RecordingStatus.FAILED -> StatusChip("Failed", scheme.errorContainer)
    }
}

/** Status of a recording's transcription (detail screen). */
@Composable
internal fun TranscriptStatusChip(rec: Recording) {
    val scheme = MaterialTheme.colorScheme
    when {
        rec.status == RecordingStatus.PENDING -> StatusChip(if (rec.error != null) "Retrying" else "Queued", scheme.secondaryContainer)
        rec.status == RecordingStatus.PROCESSING -> StatusChip("Transcribing", scheme.tertiaryContainer, busy = true)
        rec.status == RecordingStatus.FAILED -> StatusChip("Failed", scheme.errorContainer)
        rec.transcript != null -> StatusChip(if (rec.transcriptDocId == null) "Ready" else "In Drive", scheme.primaryContainer)
        else -> StatusChip("Not transcribed", scheme.surfaceVariant)
    }
}

private fun hasNotificationPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

internal fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Puts the app's transcription prompt on the clipboard, to paste into the Gemini app. */
internal fun copyTranscriptionPrompt(context: Context) {
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Transcription prompt", GeminiNotesEngine.TRANSCRIPTION_PROMPT))
    Toast.makeText(context, "Prompt copied", Toast.LENGTH_SHORT).show()
}

internal fun clipboardText(context: Context): String? =
    context.getSystemService(android.content.ClipboardManager::class.java)
        .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

/** Opens the share sheet for the recording's audio, e.g. to send it to the Gemini app (it takes files under 100 MB). */
internal fun shareAudio(context: Context, rec: Recording) {
    val audio = RecordingStore.find(context, rec.mediaId)
    if (audio == null) {
        Toast.makeText(context, "The recording is no longer on the phone", Toast.LENGTH_SHORT).show()
        return
    }
    if (audio.sizeBytes > Urgent.PART_MAX_BYTES) {
        Toast.makeText(context, "Over 100 MB: Gemini may refuse it. Use Urgent for parts.", Toast.LENGTH_LONG).show()
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType(audio.mimeType)
        .putExtra(Intent.EXTRA_STREAM, audio.uri)
        .apply { clipData = android.content.ClipData.newRawUri(rec.displayName, audio.uri) } // file name in the share sheet
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(send, "Share ${rec.displayName}")) }
}

internal fun openLocal(context: Context, uri: String) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "text/plain")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "Saved in Documents/VoiceNotes", Toast.LENGTH_SHORT).show()
    }
}
