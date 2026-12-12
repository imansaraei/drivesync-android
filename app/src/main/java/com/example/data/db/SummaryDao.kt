package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.Summary
import kotlinx.coroutines.flow.Flow

@Dao
interface SummaryDao {
    @Query("SELECT * FROM summaries ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<Summary>>

    @Query("SELECT * FROM summaries WHERE mediaId = :mediaId ORDER BY createdAtMs DESC")
    fun observeFor(mediaId: Long): Flow<List<Summary>>

    @Query("SELECT * FROM summaries WHERE id = :id")
    suspend fun get(id: Long): Summary?

    @Query("SELECT COUNT(*) FROM summaries WHERE mediaId = :mediaId")
    suspend fun countFor(mediaId: Long): Int

    @Query("SELECT COALESCE(MAX(run), 0) FROM summaries WHERE mediaId = :mediaId AND promptName = :promptName")
    suspend fun maxRun(mediaId: Long, promptName: String): Int

    /** Jobs waiting to run, oldest first. Jobs whose recording has no transcript yet are skipped by the worker. */
    @Query("SELECT * FROM summaries WHERE status IN ('PENDING', 'PROCESSING') ORDER BY createdAtMs ASC")
    suspend fun queue(): List<Summary>

    @Query("SELECT * FROM summaries WHERE status = 'DONE' AND (docId IS NULL OR docNeedsAudioLink = 1) ORDER BY createdAtMs ASC")
    suspend fun needingDrive(): List<Summary>

    @Query("UPDATE summaries SET docNeedsAudioLink = 1 WHERE mediaId = :mediaId AND docId IS NOT NULL")
    suspend fun markNeedsAudioLink(mediaId: Long)

    @Query("UPDATE summaries SET status = 'PENDING', attempts = 0, error = NULL WHERE status = 'FAILED'")
    suspend fun resetFailed(): Int

    @Insert
    suspend fun insert(summary: Summary): Long

    @Update
    suspend fun update(summary: Summary)
}
