package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * An earlier result for a recording, kept when it is reprocessed. Its notes file and Google Doc are
 * left untouched; the new attempt gets its own "2nd try - …" files.
 */
@Entity(tableName = "note_versions")
data class NoteVersion(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaId: Long,
    val attempt: Int,
    val promptName: String?,
    val title: String?,
    val summary: String?,
    val notesJson: String?,
    val localNotesUri: String?,
    val docId: String?,
    val docUrl: String?,
    val createdAtMs: Long = System.currentTimeMillis(),
)
