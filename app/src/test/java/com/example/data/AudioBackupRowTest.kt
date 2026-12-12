package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.Recording
import com.example.data.model.RecordingStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioBackupRowTest {
    @Test
    fun `audio uploaded during transcription survives the transcriber's later writes`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.recordingDao()
        val stale = Recording(
            mediaId = 1, displayName = "Voice 001.m4a", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1, status = RecordingStatus.PROCESSING,
        )
        dao.insertIfNew(stale)
        assertEquals(listOf(1L), dao.needingDrive().map { it.mediaId }) // audio is due before transcription ends

        dao.setAudio(1, "drive-audio-id", "https://drive/audio")
        val saved = dao.save(stale.copy(transcript = "text", status = RecordingStatus.DONE))

        assertEquals("drive-audio-id", saved.audioDriveId)
        val row = dao.get(1)!!
        assertEquals("drive-audio-id", row.audioDriveId)
        assertEquals("https://drive/audio", row.audioUrl)
        assertEquals("text", row.transcript)
        db.close()
    }

    @Test
    fun `a stale writer can't erase a pasted transcript`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.recordingDao()
        val stale = Recording(
            mediaId = 3, displayName = "Voice 003.m4a", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1, status = RecordingStatus.PROCESSING,
        )
        dao.insertIfNew(stale)
        dao.update(stale.copy(transcript = "pasted", status = RecordingStatus.DONE))
        dao.save(stale.copy(engineState = "upload", status = RecordingStatus.FAILED, error = "429"))
        val row = dao.get(3)!!
        assertEquals("pasted", row.transcript)
        assertEquals(RecordingStatus.DONE, row.status)
        db.close()
    }
}
