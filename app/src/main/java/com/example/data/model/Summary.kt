package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One prompt run on a recording's transcript. A recording can have many; running the same prompt again adds
 * a new row ([run] 2, 3, ...) with its own "2nd try - …" file and Doc, so nothing is ever overwritten.
 */
@Entity(tableName = "summaries")
data class Summary(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mediaId: Long,
    val promptId: Long?,
    val promptName: String,
    /** 1 for the first run of this prompt on this recording, 2 for the next, ... */
    val run: Int,
    val status: RecordingStatus = RecordingStatus.PENDING,
    val attempts: Int = 0,
    val error: String? = null,
    val title: String? = null,
    /** First paragraph, for lists and notifications. */
    val preview: String? = null,
    /** MeetingNotes JSON (the Markdown body and title). */
    val notesJson: String? = null,
    val localNotesUri: String? = null,
    val docId: String? = null,
    val docUrl: String? = null,
    /** The Doc was written before the audio was in Drive; add the link once it is. */
    val docNeedsAudioLink: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)
