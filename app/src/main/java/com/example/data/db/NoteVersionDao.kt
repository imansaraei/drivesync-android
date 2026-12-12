package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.data.model.NoteVersion
import kotlinx.coroutines.flow.Flow

@Dao
interface NoteVersionDao {
    @Query("SELECT * FROM note_versions WHERE mediaId = :mediaId ORDER BY attempt DESC")
    fun observeFor(mediaId: Long): Flow<List<NoteVersion>>

    @Insert
    suspend fun insert(version: NoteVersion): Long
}
