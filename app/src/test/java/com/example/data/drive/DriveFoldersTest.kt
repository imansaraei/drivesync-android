package com.example.data.drive

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveFoldersTest {

    /** A tiny in-memory Drive: folder search/create, Doc create/update. */
    private class FakeDrive : Interceptor {
        data class Folder(val id: String, val name: String, val parent: String)
        val folders = mutableListOf<Folder>()
        val createdDocParents = mutableListOf<String>()
        var updates = 0

        @Synchronized
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val url = req.url
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            val json: String = when {
                req.method == "GET" && url.encodedPath == "/drive/v3/files" -> {
                    val q = url.queryParameter("q").orEmpty()
                    val match = folders.firstOrNull { f ->
                        q.contains("name = '${f.name.replace("'", "\\'")}'") && q.contains("'${f.parent}' in parents")
                    }
                    JSONObject().put("files", JSONArray().apply { match?.let { put(JSONObject().put("id", it.id)) } }).toString()
                }
                req.method == "POST" && url.encodedPath == "/drive/v3/files" -> {
                    val meta = JSONObject(body)
                    val parent = meta.optJSONArray("parents")?.getString(0) ?: "root"
                    val f = Folder("f${folders.size + 1}", meta.getString("name"), parent)
                    folders += f
                    JSONObject().put("id", f.id).toString()
                }
                req.method == "POST" && url.encodedPath.contains("/upload/drive/v3/files") -> {
                    val parents = Regex("\"parents\":\\[\"([^\"]+)\"\\]").find(body)!!.groupValues[1]
                    createdDocParents += parents
                    JSONObject().put("id", "doc${createdDocParents.size}").toString()
                }
                req.method == "PATCH" -> {
                    updates++
                    JSONObject().put("id", url.encodedPath.substringAfterLast('/')).toString()
                }
                else -> error("unexpected ${req.method} $url")
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }

        fun path(id: String): String {
            val f = folders.first { it.id == id }
            return if (f.parent == "root") f.name else path(f.parent) + "/" + f.name
        }
    }

    private val fake = FakeDrive()
    private val client = DriveClient("token", OkHttpClient.Builder().addInterceptor(fake).build())

    @Test
    fun `new files go to DriveSync subfolders, one folder per prompt`() = runBlocking<Unit> {
        val folders = DriveFolders(client)
        client.upsertTranscriptDoc({ folders.transcriptions() }, 1, "Voice 001 - Transcript", "t", null)
        client.upsertSummaryDoc({ folders.prompted("Summary") }, 1, 10, "Voice 001 - Summary", "s", null)
        client.upsertSummaryDoc({ folders.prompted("Meeting notes") }, 1, 11, "Voice 001 - Meeting notes", "m", null)
        client.upsertSummaryDoc({ folders.prompted("Summary") }, 2, 12, "Voice 002 - Summary", "s", null)

        assertEquals(
            listOf("DriveSync/Transcriptions", "DriveSync/Prompted/Summary", "DriveSync/Prompted/Meeting notes", "DriveSync/Prompted/Summary"),
            fake.createdDocParents.map { fake.path(it) },
        )
        assertEquals("DriveSync/Master Files", fake.path(folders.masterFiles()))
        // Each folder exists once.
        assertEquals(fake.folders.size, fake.folders.map { it.parent + "/" + it.name }.toSet().size)
    }

    @Test
    fun `a new install reuses the existing DriveSync folders`() = runBlocking<Unit> {
        DriveFolders(client).prompted("Summary")
        val before = fake.folders.size
        DriveFolders(client).prompted("Summary") // fresh cache, same Drive
        assertEquals(before, fake.folders.size)
    }

    @Test
    fun `updating an existing Doc never creates or resolves folders`() = runBlocking<Unit> {
        val folders = DriveFolders(client)
        client.upsertSummaryDoc({ folders.prompted("Summary") }, 1, 10, "old", "with audio link", existingId = "oldDoc")
        assertEquals(1, fake.updates)
        assertTrue(fake.folders.isEmpty())
    }

    @Test
    fun `concurrent workers do not create DriveSync twice`() = runBlocking<Unit> {
        val a = DriveFolders(client)
        val b = DriveFolders(client)
        listOf(async { a.transcriptions() }, async { b.masterFiles() }, async { a.prompted("X") }).awaitAll()
        assertEquals(1, fake.folders.count { it.name == DriveFolders.ROOT })
    }

    @Test
    fun `prompt names with quotes are escaped in Drive queries`() = runBlocking<Unit> {
        DriveFolders(client).prompted("Iman's notes")
        val before = fake.folders.size
        DriveFolders(client).prompted("Iman's notes")
        assertEquals(before, fake.folders.size)
    }
}
