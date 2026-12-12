package com.example.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Status of a recording's transcription, and of each [Summary] job. */
enum class RecordingStatus {
    /** Waiting to run. [Recording.error] / [Summary.error] holds the last transient error, if any. */
    PENDING,
    PROCESSING,
    /** Finished and saved locally. Drive uploads may still be pending. */
    DONE,
    /** Gave up; needs a manual retry. */
    FAILED
}

/**
 * One Samsung Voice Recorder file, its transcript and its audio backup; summaries live in [Summary].
 * Each stage stores its output here so a worker that is stopped (Doze, 10-minute job limit, reboot)
 * resumes where it left off. [title]/[summary] mirror the latest finished summary for lists; the other
 * notes and doc fields are only used by notes made before transcripts were separate (copied to summaries).
 */
@Entity(tableName = "recordings")
data class Recording(
    @PrimaryKey val mediaId: Long,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateAddedSec: Long,
    val status: RecordingStatus = RecordingStatus.PENDING,
    val attempts: Int = 0,
    val error: String? = null,
    /** Opaque resume token owned by the NotesEngine (e.g. an uploaded Gemini file). */
    val engineState: String? = null,
    val notesJson: String? = null,
    val title: String? = null,
    val summary: String? = null,
    val localNotesUri: String? = null,
    val docId: String? = null,
    val docUrl: String? = null,
    /** True when the Drive doc was written before the audio link existed and needs a refresh. */
    val docNeedsAudioLink: Boolean = false,
    /** True when the notes were regenerated and the existing Drive doc must be overwritten. */
    @ColumnInfo(defaultValue = "0") val docNeedsRefresh: Boolean = false,
    /** Library prompt to use (set when reprocessing) and, after processing, the one that was used. */
    val promptId: Long? = null,
    val promptName: String? = null,
    /** 1 for the first processing, 2 after the first "Reprocess", ... Earlier results live in note_versions. */
    @ColumnInfo(defaultValue = "1") val attempt: Int = 1,
    /** Verbatim transcript (Markdown). Summaries are generated from this text, never from the audio again. */
    val transcript: String? = null,
    val transcriptUri: String? = null,
    val transcriptDocId: String? = null,
    val transcriptDocUrl: String? = null,
    /** Which key made the transcript: null = the main Gemini key, [ENGINE_GEMINI_BACKUP] = the backup key, [ENGINE_GEMINI_APP] = pasted, [ENGINE_GROQ] = retired Groq fallback. */
    val transcriptEngine: String? = null,
    /** 1 for the first transcript, 2 after "Transcribe again" ... Earlier transcript files and Docs are kept. */
    @ColumnInfo(defaultValue = "1") val transcriptRun: Int = 1,
    val audioDriveId: String? = null,
    val audioUrl: String? = null,
    /** DriveSync/Urgent/<date time name>: audio parts and a ready prompt for transcribing in the Gemini app. */
    val urgentFolderUrl: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
    /** Unused: the retired Second Brain sync. Kept only because the database columns exist. */
    val brainSyncedAtMs: Long? = null,
    val brainRequestedAtMs: Long? = null,
) {
    companion object {
        const val ENGINE_GEMINI_BACKUP = "gemini-backup"
        /** Transcribed by hand in the Gemini app and pasted into this app. */
        const val ENGINE_GEMINI_APP = "gemini-app"
        /** Only on transcripts made before the Groq fallback was removed. */
        const val ENGINE_GROQ = "groq"
    }
}
