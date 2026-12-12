package com.example.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SettingsSnapshot(
    val enabled: Boolean,
    val geminiApiKey: String,
    val model: String,
    /** Library prompt used for new recordings; null means the built-in meeting template. */
    val defaultPromptId: Long?,
    val recordingsPath: String,
    /** Recordings added (MediaStore DATE_ADDED, seconds) before this are ignored. */
    val baselineSec: Long,
    val backupAudio: Boolean,
    /** After transcription: true runs the default prompt; false notifies so you can choose a prompt. */
    val autoSummarize: Boolean,
    /** Gemini key from another Google account, used when the main key is rate limited; blank = none. */
    val backupGeminiKey: String,
    /** Notify when a recording makes no progress for [AppSettings.STUCK_AFTER_MS], or fails. */
    val notifyStuck: Boolean,
    val driveEmail: String?,
    val driveFolderId: String?,
)

/** Small SharedPreferences store; private to the app, so a personal API key is kept here rather than in the APK. */
class AppSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("voice_notes_settings", Context.MODE_PRIVATE)

    init {
        if (RETIRED_KEYS.any(prefs::contains)) prefs.edit(commit = true) { RETIRED_KEYS.forEach(::remove) }
    }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<SettingsSnapshot> = _state.asStateFlow()
    val current: SettingsSnapshot get() = _state.value

    private fun read() = SettingsSnapshot(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        geminiApiKey = prefs.getString(KEY_API_KEY, "").orEmpty(),
        model = prefs.getString(KEY_MODEL, null) ?: DEFAULT_MODEL,
        defaultPromptId = prefs.getLong(KEY_DEFAULT_PROMPT, -1L).takeIf { it > 0 },
        recordingsPath = prefs.getString(KEY_PATH, null) ?: DEFAULT_RECORDINGS_PATH,
        baselineSec = prefs.getLong(KEY_BASELINE, 0L),
        backupAudio = prefs.getBoolean(KEY_BACKUP_AUDIO, true),
        autoSummarize = prefs.getBoolean(KEY_AUTO_SUMMARIZE, false),
        backupGeminiKey = prefs.getString(KEY_BACKUP_KEY, "").orEmpty(),
        notifyStuck = prefs.getBoolean(KEY_NOTIFY_STUCK, true),
        driveEmail = prefs.getString(KEY_DRIVE_EMAIL, null),
        driveFolderId = prefs.getString(KEY_DRIVE_FOLDER, null),
    )

    fun update(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit(commit = true, action = block)
        _state.value = read()
    }

    fun setEnabled(enabled: Boolean) = update {
        putBoolean(KEY_ENABLED, enabled)
        // First activation: only process recordings made from now on.
        if (enabled && !prefs.contains(KEY_BASELINE)) putLong(KEY_BASELINE, System.currentTimeMillis() / 1000)
    }

    fun setApiKey(key: String) = update { putString(KEY_API_KEY, key.trim()) }
    fun setModel(model: String) = update { putString(KEY_MODEL, model.trim().ifBlank { DEFAULT_MODEL }) }
    fun setDefaultPromptId(id: Long?) = update {
        if (id == null) remove(KEY_DEFAULT_PROMPT) else putLong(KEY_DEFAULT_PROMPT, id)
    }

    /** Returns and clears the single custom prompt saved by the previous app version, if any. */
    fun takeLegacyCustomPrompt(): String? {
        val legacy = prefs.getString(KEY_LEGACY_PROMPT, null) ?: return null
        update { remove(KEY_LEGACY_PROMPT) }
        return legacy.takeIf { it.isNotBlank() }
    }
    fun setRecordingsPath(path: String) = update { putString(KEY_PATH, normalizePath(path)) }
    fun setBaseline(sec: Long) = update { putLong(KEY_BASELINE, sec) }
    fun setBackupAudio(on: Boolean) = update { putBoolean(KEY_BACKUP_AUDIO, on) }
    fun setAutoSummarize(on: Boolean) = update { putBoolean(KEY_AUTO_SUMMARIZE, on) }
    fun setBackupApiKey(key: String) = update { putString(KEY_BACKUP_KEY, key.trim()) }
    fun setNotifyStuck(on: Boolean) = update { putBoolean(KEY_NOTIFY_STUCK, on) }
    fun setDriveEmail(email: String?) = update { putString(KEY_DRIVE_EMAIL, email) }
    fun setDriveFolderId(id: String?) = update { putString(KEY_DRIVE_FOLDER, id) }

    companion object {
        const val DEFAULT_MODEL = "gemini-flash-latest"
        const val DEFAULT_RECORDINGS_PATH = "Recordings/Voice Recorder/"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL = "gemini_model"
        private const val KEY_LEGACY_PROMPT = "custom_prompt"
        private const val KEY_DEFAULT_PROMPT = "default_prompt_id"
        private const val KEY_PATH = "recordings_path"
        private const val KEY_BASELINE = "baseline_sec"
        private const val KEY_BACKUP_AUDIO = "backup_audio"
        private const val KEY_AUTO_SUMMARIZE = "auto_summarize"
        private const val KEY_BACKUP_KEY = "gemini_backup_key"
        private const val KEY_NOTIFY_STUCK = "notify_stuck"
        private const val KEY_DRIVE_EMAIL = "drive_email"

        /** A recording with no progress for this long counts as stuck. */
        const val STUCK_AFTER_MS = 30L * 60 * 1000
        private const val KEY_DRIVE_FOLDER = "drive_folder_id"
        /** Settings of retired features (Second Brain sync, Groq fallback), removed on first launch; some are secrets. */
        private val RETIRED_KEYS =
            listOf("brain_enabled", "brain_url", "brain_token", "brain_baseline_sec", "groq_api_key")

        /** MediaStore RELATIVE_PATH values have no leading slash and end with one. */
        fun normalizePath(path: String): String {
            val trimmed = path.trim().trim('/')
            return if (trimmed.isEmpty()) DEFAULT_RECORDINGS_PATH else "$trimmed/"
        }

        @Volatile
        private var INSTANCE: AppSettings? = null

        fun get(context: Context): AppSettings = INSTANCE ?: synchronized(this) {
            INSTANCE ?: AppSettings(context.applicationContext).also { INSTANCE = it }
        }
    }
}
