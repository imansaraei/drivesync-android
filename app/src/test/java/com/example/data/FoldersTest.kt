package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.Folder
import com.example.data.model.Recording
import com.example.data.model.RecordingFolder
import com.example.data.model.RecordingStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FoldersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `a folder gets one copy per transcript run, and removing the folder drops its assignments`() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.recordingDao()
        val fdao = db.folderDao()
        val rec = Recording(
            mediaId = 1, displayName = "Voice 001.m4a", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1, status = RecordingStatus.PROCESSING,
        )
        dao.insertIfNew(rec)
        val work = fdao.insert(Folder(name = "Work"))
        fdao.assign(RecordingFolder(1, work))
        assertTrue("no copy before the transcript exists", fdao.pendingCopies().isEmpty())

        dao.save(rec.copy(transcript = "text", status = RecordingStatus.DONE))
        assertEquals(listOf(work), fdao.pendingCopies().map { it.folderId })

        fdao.setCopied(1, work, 1, "doc-1", "https://doc/1")
        assertTrue(fdao.pendingCopies().isEmpty())

        // "Transcribe again" finished: the folder needs a copy of run 2.
        dao.save(dao.get(1)!!.copy(transcriptRun = 2))
        assertEquals(listOf(work), fdao.pendingCopies().map { it.folderId })

        fdao.delete(work)
        assertTrue(fdao.assignedTo(1).isEmpty())
        db.close()
    }

    @Test
    fun `a stale full-row save keeps the Urgent folder link`() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.recordingDao()
        val stale = Recording(
            mediaId = 2, displayName = "Voice 002.m4a", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1,
        )
        dao.insertIfNew(stale)
        dao.setUrgentFolder(2, "https://drive/urgent")
        dao.save(stale.copy(status = RecordingStatus.DONE))
        assertEquals("https://drive/urgent", dao.get(2)!!.urgentFolderUrl)
        db.close()
    }
}
