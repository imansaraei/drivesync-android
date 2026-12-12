package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A folder the user made ("Work", "Personal", ...). It lives in Drive as DriveSync/<name>. */
@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * A recording assigned to a folder. The folder gets a copy of the transcript Doc; the original stays in
 * Transcriptions. [copiedRun] is the transcript run last copied (0 = none yet), so "Transcribe again" adds a
 * new copy next to the old one. Removing the assignment leaves the copies in Drive.
 */
@Entity(tableName = "recording_folders", primaryKeys = ["mediaId", "folderId"])
data class RecordingFolder(
    val mediaId: Long,
    val folderId: Long,
    val copiedRun: Int = 0,
    val docId: String? = null,
    val docUrl: String? = null,
)
