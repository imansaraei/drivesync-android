package com.example.ui

import android.app.Application
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import android.net.Uri
import android.content.Intent
import android.os.PowerManager
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.NoteNames
import com.example.data.AppSettings
import com.example.data.PromptLibrary
import com.example.data.SettingsSnapshot
import com.example.data.db.AppDatabase
import com.example.data.drive.DriveAuth
import com.example.data.drive.DriveClient
import com.example.data.drive.DriveFolders
import com.example.data.media.RecordingStore
import com.example.data.model.Folder
import com.example.data.model.Prompt
import com.example.data.model.Recording
import com.example.data.model.RecordingFolder
import com.example.data.model.RecordingStatus
import com.example.data.model.Summary
import com.example.work.DriveSyncWorker
import com.example.work.ProcessQueueWorker
import com.example.work.RecordingActions
import com.example.work.RecordingWatcher
import com.example.work.UrgentWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DeviceStatus(
    val audioPermission: Boolean = false,
    val batteryUnrestricted: Boolean = false,
)

class VoiceNotesViewModel(app: Application) : AndroidViewModel(app) {
    private val settingsStore = AppSettings.get(app)
    private val dao = AppDatabase.getDatabase(app).recordingDao()
    private val summaryDao = AppDatabase.getDatabase(app).summaryDao()
    private val folderDao = AppDatabase.getDatabase(app).folderDao()

    val settings: StateFlow<SettingsSnapshot> = settingsStore.state
    private val library = PromptLibrary.get(app)

    val prompts: StateFlow<List<Prompt>> =
        library.prompts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The prompt new recordings use (the configured default, or the built-in meeting template). */
    val defaultPrompt: StateFlow<Prompt?> = combine(library.prompts, settingsStore.state) { list, s ->
        list.firstOrNull { it.id == s.defaultPromptId } ?: list.firstOrNull { it.builtInKey == PromptLibrary.KEY_MEETING }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch { library.ensureSeeded() }
    }

    fun recording(mediaId: Long): Flow<Recording?> = dao.observe(mediaId)

    fun summaries(mediaId: Long): Flow<List<Summary>> = summaryDao.observeFor(mediaId)

    /** All summaries grouped by recording, for the list's status chips. */
    val summariesByRecording: StateFlow<Map<Long, List<Summary>>> = summaryDao.observeAll()
        .map { list -> list.groupBy { it.mediaId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val recordings: StateFlow<List<Recording>> =
        dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _device = MutableStateFlow(DeviceStatus())
    val device: StateFlow<DeviceStatus> = _device.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _connecting = MutableStateFlow(false)
    val connecting: StateFlow<Boolean> = _connecting.asStateFlow()

    fun refreshDeviceStatus() {
        val app = getApplication<Application>()
        val power = app.getSystemService(PowerManager::class.java)
        _device.value = DeviceStatus(
            audioPermission = RecordingStore.hasAudioPermission(app),
            batteryUnrestricted = power.isIgnoringBatteryOptimizations(app.packageName),
        )
    }

    fun clearMessage() { _message.value = null }

    /** Set by a notification tap: the screen route to open ("rec/<id>", or "rec/<id>?pick" with the prompt picker). */
    private val _openRoute = MutableStateFlow<String?>(null)
    val openRoute: StateFlow<String?> = _openRoute.asStateFlow()

    fun openPromptPicker(mediaId: Long) { _openRoute.value = "rec/$mediaId?pick" }
    fun openRecording(mediaId: Long) { _openRoute.value = "rec/$mediaId" }
    fun routeOpened() { _openRoute.value = null }

    fun saveBackupKey(key: String) {
        settingsStore.setBackupApiKey(key)
        _message.value = if (key.isBlank()) "Backup key removed" else "Backup key saved"
    }

    fun setNotifyStuck(on: Boolean) = settingsStore.setNotifyStuck(on)

    fun retryTranscription(mediaId: Long) = viewModelScope.launch {
        RecordingActions.retry(getApplication(), mediaId)
        _message.value = "Retrying transcription"
    }


    fun transcribeAgain(mediaId: Long) = viewModelScope.launch {
        RecordingActions.transcribeAgain(getApplication(), mediaId)
        _message.value = "Transcribing again with Gemini"
    }

    suspend fun usePastedTranscript(mediaId: Long, text: String) {
        RecordingActions.usePastedTranscript(getApplication(), mediaId, text)
        _message.value = "Transcript saved"
    }

    fun setAutoSummarize(on: Boolean) = settingsStore.setAutoSummarize(on)

    fun setEnabled(on: Boolean) {
        settingsStore.setEnabled(on)
        val app = getApplication<Application>()
        if (on) RecordingWatcher.start(app) else RecordingWatcher.stop(app)
    }

    fun saveApiKey(key: String) {
        settingsStore.setApiKey(key)
        if (key.isNotBlank()) ProcessQueueWorker.enqueue(getApplication())
        _message.value = if (key.isBlank()) "API key removed" else "API key saved"
    }

    fun saveModel(model: String) = settingsStore.setModel(model)

    // --- Prompt library ---

    fun savePrompt(prompt: Prompt, makeDefault: Boolean, onSaved: (Long) -> Unit = {}) = viewModelScope.launch {
        val id = library.save(prompt)
        if (makeDefault) library.setDefault(id)
        _message.value = "Saved “${prompt.name.trim().ifBlank { "Untitled prompt" }}”"
        onSaved(id)
    }

    fun deletePrompt(prompt: Prompt) = viewModelScope.launch {
        library.delete(prompt)
        _message.value = "Deleted “${prompt.name}”"
    }

    fun setDefaultPrompt(prompt: Prompt) {
        library.setDefault(prompt.id)
        _message.value = "New recordings will use “${prompt.name}”"
    }

    /** Runs [prompt] on every recording added between [fromSec] and [toSec]. Returns how many were queued. */
    fun runPromptOnRange(prompt: Prompt, fromSec: Long, toSec: Long) = viewModelScope.launch {
        val recs = dao.inRange(fromSec, toSec)
        recs.forEach { queueSummary(it, prompt) }
        if (recs.isNotEmpty()) ProcessQueueWorker.enqueue(getApplication())
        _message.value = when (recs.size) {
            0 -> "No recordings in that period"
            1 -> "Running “${prompt.name}” on 1 recording"
            else -> "Running “${prompt.name}” on ${recs.size} recordings, one at a time"
        }
    }

    /** Recordings in a period, so the UI can say how many a bulk run would cover before starting it. */
    suspend fun countInRange(fromSec: Long, toSec: Long): Int = dao.inRange(fromSec, toSec).size

    private suspend fun queueSummary(rec: Recording, prompt: Prompt): Int {
        val run = summaryDao.maxRun(rec.mediaId, prompt.name) + 1
        summaryDao.insert(Summary(mediaId = rec.mediaId, promptId = prompt.id, promptName = prompt.name, run = run))
        // No transcript yet and not already queued (or failed earlier): transcribe it first.
        if (rec.transcript == null && rec.status == RecordingStatus.DONE) {
            dao.update(rec.copy(status = RecordingStatus.PENDING, attempts = 0, error = null))
        }
        return run
    }

    // --- Folders ---

    val folders: StateFlow<List<Folder>> =
        folderDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun recordingFolders(mediaId: Long): Flow<List<RecordingFolder>> = folderDao.observeFor(mediaId)

    /** Adds a folder (DriveSync/<name> in Drive, made on first use). Returns false and explains when the name can't be used. */
    suspend fun addFolder(name: String): Boolean {
        val clean = name.trim()
        val problem = when {
            clean.isEmpty() -> "Type a folder name"
            clean.any { it == '/' || it == '\\' } -> "A folder name can't contain / or \\"
            DriveFolders.RESERVED.any { it.equals(clean, ignoreCase = true) } -> "“$clean” is one of the app's own folders"
            folderDao.byName(clean) != null -> "“$clean” already exists"
            else -> null
        }
        if (problem != null) {
            _message.value = problem
            return false
        }
        folderDao.insert(Folder(name = clean))
        return true
    }

    /** Removes the folder from the app. The Drive folder and the copies in it stay. */
    fun deleteFolder(folder: Folder) = viewModelScope.launch {
        folderDao.delete(folder.id)
        _message.value = "Removed “${folder.name}” from the app. The Drive folder and its files stay."
    }

    /**
     * The choices from the picker: runs each prompt (notes go to Prompted/<prompt>) and sets the recording's folders
     * (each gets a copy of the transcript). An unticked folder keeps the copy it already has.
     */
    fun applyChoices(mediaId: Long, prompts: List<Prompt>, folderIds: Set<Long>) = viewModelScope.launch {
        val rec = dao.get(mediaId) ?: return@launch
        prompts.forEach { queueSummary(rec, it) }
        if (prompts.isNotEmpty()) ProcessQueueWorker.enqueue(getApplication())

        val before = folderDao.assignedTo(mediaId).map { it.folderId }.toSet()
        (folderIds - before).forEach { folderDao.assign(RecordingFolder(mediaId, it)) }
        (before - folderIds).forEach { folderDao.unassign(mediaId, it) }
        if ((folderIds - before).isNotEmpty() && settings.value.driveEmail != null) DriveSyncWorker.enqueueAll(getApplication())

        _message.value = when {
            prompts.isEmpty() && folderIds == before -> null
            settings.value.geminiApiKey.isBlank() && prompts.isNotEmpty() -> "Saved. Add your Gemini API key to run the prompts."
            prompts.isNotEmpty() -> "Running ${prompts.joinToString { "“${it.name}”" }}"
            else -> "Folders saved"
        }
    }

    /** Prepares DriveSync/Urgent/<date time name> to transcribe this recording by hand in the Gemini app. */
    fun makeUrgent(mediaId: Long) {
        if (settings.value.driveEmail == null) {
            _message.value = "Connect Google Drive first"
            return
        }
        UrgentWorker.enqueue(getApplication(), mediaId)
        _message.value = "Preparing the Urgent folder in Drive…"
    }

    fun retrySummary(summary: Summary) = viewModelScope.launch {
        summaryDao.update(summary.copy(status = RecordingStatus.PENDING, attempts = 0, error = null))
        ProcessQueueWorker.enqueue(getApplication())
    }

    /** Folders with audio the app can see, for the folder picker. */
    suspend fun audioFolders(): List<Pair<String, Int>> =
        withContext(Dispatchers.IO) { RecordingStore.audioFolders(getApplication()) }

    /** Copies recordings shared to DriveSync into its imports folder, then scans. */
    fun importShared(uris: List<Uri>) = viewModelScope.launch {
        val app = getApplication<Application>()
        var imported = 0
        var skipped = 0
        var failed = 0
        withContext(Dispatchers.IO) {
            uris.forEach { uri ->
                runCatching { RecordingStore.importAudio(app, uri) }
                    .onSuccess { if (it) imported++ else skipped++ }
                    .onFailure { failed++ }
            }
        }
        if (imported > 0) RecordingWatcher.scanNow(app)
        _message.value = buildList {
            if (imported > 0) add("Imported $imported recording(s)")
            if (skipped > 0) add("$skipped already imported")
            if (failed > 0) add("$failed couldn't be read")
            if (imported > 0 && !settings.value.enabled) add("turn on Auto-process to transcribe")
        }.joinToString(" · ").ifEmpty { "Nothing to import" }
    }

    fun saveRecordingsPath(path: String) {
        settingsStore.setRecordingsPath(path)
        RecordingWatcher.scanNow(getApplication())
    }

    fun setBackupAudio(on: Boolean) {
        settingsStore.setBackupAudio(on)
        if (on && settings.value.driveEmail != null) DriveSyncWorker.enqueueAll(getApplication())
    }

    fun scanNow() {
        RecordingWatcher.scanNow(getApplication())
        _message.value = "Scanning for new recordings…"
    }

    fun includeOlderRecordings() {
        settingsStore.setBaseline(0)
        scanNow()
    }

    fun retryFailed() = viewModelScope.launch {
        val n = dao.resetFailed() + summaryDao.resetFailed()
        ProcessQueueWorker.enqueue(getApplication())
        _message.value = if (n == 0) "Nothing to retry" else "Retrying $n item(s)"
    }

    /** Starts Drive authorization; [launch] shows Google's consent UI when needed. */
    fun connectDrive(launch: (IntentSenderRequest) -> Unit) = viewModelScope.launch {
        _connecting.value = true
        runCatching { DriveAuth.authorize(getApplication()) }
            .onSuccess { result ->
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else {
                    finishDriveConnect(result.accessToken)
                }
            }
            .onFailure { e ->
                _connecting.value = false
                _message.value = "Drive sign-in failed: ${e.message}. Check the Android OAuth client (package + SHA-1)."
            }
    }

    fun onDriveConsentResult(data: Intent?) = viewModelScope.launch {
        runCatching { DriveAuth.resultFromIntent(getApplication(), data) }
            .onSuccess { finishDriveConnect(it.accessToken) }
            .onFailure { e ->
                _connecting.value = false
                _message.value = "Drive access not granted: ${e.message}"
            }
    }

    private suspend fun finishDriveConnect(token: String?) {
        try {
            if (token == null) error("no access token returned")
            val client = DriveClient(token)
            val email = client.userEmail() ?: "Google account"
            client.findOrCreateFolder(DriveFolders.ROOT, null) // create "DriveSync" now so it's visible in Drive
            settingsStore.setDriveEmail(email)
            DriveSyncWorker.enqueueAll(getApplication())
            _message.value = "Connected to Drive as $email"
        } catch (e: Exception) {
            _message.value = "Drive connection failed: ${e.message}"
        } finally {
            _connecting.value = false
        }
    }

    fun disconnectDrive() {
        settingsStore.setDriveEmail(null)
        _message.value = "Drive disconnected. Notes are still saved on the phone."
    }
}
