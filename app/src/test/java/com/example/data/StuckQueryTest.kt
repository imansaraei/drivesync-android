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
class StuckQueryTest {
    @Test
    fun `only unfinished recordings without progress since the cutoff are stuck`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.recordingDao()
        fun rec(id: Long, status: RecordingStatus, updated: Long) = Recording(
            mediaId = id, displayName = "Voice $id", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1, status = status, updatedAtMs = updated,
        )
        dao.insertIfNew(rec(1, RecordingStatus.PENDING, 100))     // stuck
        dao.insertIfNew(rec(2, RecordingStatus.PROCESSING, 100))  // stuck
        dao.insertIfNew(rec(3, RecordingStatus.PENDING, 5_000))   // recent progress
        dao.insertIfNew(rec(4, RecordingStatus.DONE, 100))        // finished
        dao.insertIfNew(rec(5, RecordingStatus.FAILED, 100))      // failed: has its own notification
        assertEquals(listOf(1L, 2L), dao.stuck(1_000).map { it.mediaId }.sorted())
        db.close()
    }
}
