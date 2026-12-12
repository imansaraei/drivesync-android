package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.model.Folder
import com.example.data.model.RecordingFolder
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<Folder>>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun get(id: Long): Folder?

    @Query("SELECT * FROM folders WHERE name = :name COLLATE NOCASE")
    suspend fun byName(name: String): Folder?

    @Insert
    suspend fun insert(folder: Folder): Long

    /** Removes the folder from the app only; the Drive folder and its copies stay. */
    @Transaction
    suspend fun delete(folderId: Long) {
        deleteAssignments(folderId)
        deleteFolder(folderId)
    }

    @Query("DELETE FROM folders WHERE id = :folderId")
    suspend fun deleteFolder(folderId: Long)

    @Query("DELETE FROM recording_folders WHERE folderId = :folderId")
    suspend fun deleteAssignments(folderId: Long)

    @Query("SELECT * FROM recording_folders WHERE mediaId = :mediaId")
    fun observeFor(mediaId: Long): Flow<List<RecordingFolder>>

    @Query("SELECT * FROM recording_folders WHERE mediaId = :mediaId")
    suspend fun assignedTo(mediaId: Long): List<RecordingFolder>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun assign(link: RecordingFolder)

    @Query("DELETE FROM recording_folders WHERE mediaId = :mediaId AND folderId = :folderId")
    suspend fun unassign(mediaId: Long, folderId: Long)

    /** Assignments whose folder doesn't have a copy of the current transcript yet. */
    @Query(
        "SELECT rf.* FROM recording_folders rf JOIN recordings r ON r.mediaId = rf.mediaId " +
            "WHERE r.status = 'DONE' AND r.transcript IS NOT NULL AND rf.copiedRun < r.transcriptRun"
    )
    suspend fun pendingCopies(): List<RecordingFolder>

    @Query(
        "UPDATE recording_folders SET copiedRun = :run, docId = :docId, docUrl = :docUrl " +
            "WHERE mediaId = :mediaId AND folderId = :folderId"
    )
    suspend fun setCopied(mediaId: Long, folderId: Long, run: Int, docId: String, docUrl: String?)
}
