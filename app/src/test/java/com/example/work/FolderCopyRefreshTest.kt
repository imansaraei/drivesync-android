package com.example.work

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.drive.DriveClient
import com.example.data.drive.DriveFolders
import com.example.data.model.Folder
import com.example.data.model.Recording
import com.example.data.model.RecordingFolder
import com.example.data.model.RecordingStatus
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The audio run refreshes folder copies; only the docs run may create them, or two runs race and both create one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FolderCopyRefreshTest {
    private var created = 0

    private val drive = Interceptor { chain ->
        val req = chain.request()
        val json = when {
            req.method == "GET" -> """{"files":[]}""" // nothing found: folders and copies are new
            req.url.encodedPath.startsWith("/upload/") -> { created++; """{"id":"doc$created","webViewLink":"https://doc/$created"}""" }
            else -> """{"id":"folder"}"""
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(json.toResponseBody("application/json".toMediaType())).build()
    }

    @Test
    fun `a refresh never creates a folder copy, the docs run does once`() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val fdao = db.folderDao()
        val rec = Recording(
            mediaId = 1, displayName = "Voice 001.m4a", relativePath = "R/", mimeType = "audio/mp4",
            sizeBytes = 1, durationMs = 1, dateAddedSec = 1, status = RecordingStatus.DONE, transcript = "text",
        )
        db.recordingDao().insertIfNew(rec)
        val work = fdao.insert(Folder(name = "Work"))
        fdao.assign(RecordingFolder(1, work))
        val client = DriveClient("token", OkHttpClient.Builder().addInterceptor(drive).build())
        val folders = DriveFolders(client)

        DriveSteps.pushFolderCopies(fdao, client, folders, rec, refresh = true)
        assertEquals(0, created)

        DriveSteps.pushFolderCopies(fdao, client, folders, rec)
        DriveSteps.pushFolderCopies(fdao, client, folders, rec)
        assertEquals(1, created)
        db.close()
    }
}
