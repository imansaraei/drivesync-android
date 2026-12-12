package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.Recording
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY dateAddedSec DESC")
    fun observeAll(): Flow<List<Recording>>

    @Query("SELECT * FROM recordings WHERE mediaId = :mediaId")
    fun observe(mediaId: Long): Flow<Recording?>

    @Query("SELECT * FROM recordings WHERE mediaId = :mediaId")
    suspend fun get(mediaId: Long): Recording?

    /** Returns -1 when the recording is already known. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(recording: Recording): Long

    @Update
    suspend fun update(recording: Recording)

    /**
     * Full-row update that never clears a transcript, the audio backup or the Urgent folder link. Other workers set those while
     * transcription runs, so a writer holding an older copy of the row would otherwise erase them. Returns what was saved.
     */
    @Transaction
    suspend fun save(recording: Recording): Recording {
        val current = get(recording.mediaId)
        // A transcript appeared meanwhile (pasted from the Gemini app): this writer is stale, so keep the row.
        if (recording.transcript == null && current?.transcript != null) return current
        var merged = recording
        if (merged.audioDriveId == null && current?.audioDriveId != null) {
            merged = merged.copy(audioDriveId = current.audioDriveId, audioUrl = current.audioUrl)
        }
        if (merged.urgentFolderUrl == null && current?.urgentFolderUrl != null) {
            merged = merged.copy(urgentFolderUrl = current.urgentFolderUrl)
        }
        update(merged)
        return merged
    }

    @Query("UPDATE recordings SET audioDriveId = :driveId, audioUrl = :url WHERE mediaId = :mediaId")
    suspend fun setAudio(mediaId: Long, driveId: String, url: String?)

    @Query("UPDATE recordings SET urgentFolderUrl = :url WHERE mediaId = :mediaId")
    suspend fun setUrgentFolder(mediaId: Long, url: String)

    /** Recordings waiting to be transcribed, oldest first. */
    @Query("SELECT * FROM recordings WHERE status IN ('PENDING', 'PROCESSING') ORDER BY dateAddedSec ASC")
    suspend fun queue(): List<Recording>

    /** Recordings still waiting to be transcribed with no progress since [beforeMs]. */
    @Query("SELECT * FROM recordings WHERE status IN ('PENDING', 'PROCESSING') AND updatedAtMs < :beforeMs")
    suspend fun stuck(beforeMs: Long): List<Recording>

    @Query("SELECT * FROM recordings WHERE dateAddedSec BETWEEN :fromSec AND :toSec ORDER BY dateAddedSec ASC")
    suspend fun inRange(fromSec: Long, toSec: Long): List<Recording>

    /** Recordings whose audio backup isn't in Drive yet (any status), or finished ones missing their transcript Doc. */
    @Query(
        "SELECT * FROM recordings WHERE audioDriveId IS NULL OR " +
            "(status = 'DONE' AND transcript IS NOT NULL AND transcriptDocId IS NULL) ORDER BY dateAddedSec ASC"
    )
    suspend fun needingDrive(): List<Recording>

    @Query("UPDATE recordings SET status = 'PENDING', attempts = 0, error = NULL WHERE status = 'FAILED'")
    suspend fun resetFailed(): Int
}
