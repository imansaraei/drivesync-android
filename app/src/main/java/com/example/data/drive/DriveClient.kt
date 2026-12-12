package com.example.data.drive

import android.content.ContentResolver
import android.net.Uri
import com.example.net.Http
import com.example.net.StreamingBody
import com.example.net.bodyOrThrow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.URLEncoder

data class DriveFile(val id: String, val webViewLink: String?)

/**
 * Minimal Drive v3 REST client. Files are tagged with appProperties (mediaId + kind) so a retry after
 * a crash finds the earlier upload instead of creating a duplicate.
 */
class DriveClient(private val token: String, private val http: OkHttpClient = Http.client) {

    suspend fun userEmail(): String? {
        val (_, json) = http.newCall(get("$API/about?fields=user(emailAddress)")).bodyOrThrow("Drive about")
        return JSONObject(json).optJSONObject("user")?.optString("emailAddress")
    }

    /**
     * Finds the folder [name] inside [parentId] (My Drive's top level when null), or creates it.
     * With the drive.file scope the app only sees folders it created itself.
     */
    suspend fun findOrCreateFolder(name: String, parentId: String?): String {
        val parent = parentId ?: "root"
        search(
            "name = '${escape(name)}' and mimeType = '$FOLDER_MIME' and '${escape(parent)}' in parents and trashed = false"
        )?.let { return it.id }

        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parentId != null) meta.put("parents", JSONArray().put(parentId))
        val req = Request.Builder().url("$API/files?fields=id")
            .header("Authorization", "Bearer $token")
            .post(meta.toString().toRequestBody(Http.JSON))
            .build()
        val (_, json) = http.newCall(req).bodyOrThrow("Drive create folder")
        return JSONObject(json).getString("id")
    }

    /** Drive query string literal escaping: backslash and single quote. */
    private fun escape(value: String) = value.replace("\\", "\\\\").replace("'", "\\'")

    /** The recording's transcript Doc (one per recording). */
    suspend fun upsertTranscriptDoc(
        folder: suspend () -> String, mediaId: Long, title: String, markdown: String, existingId: String?, run: Int = 1,
    ) = upsertDoc(folder, mediaId, KIND_TRANSCRIPT, run.takeIf { it > 1 }?.toString(), title, markdown, existingId)

    /** One summary's Doc. Each summary is tagged with its own id, so a new run never touches an earlier Doc. */
    suspend fun upsertSummaryDoc(
        folder: suspend () -> String, mediaId: Long, summaryId: Long, title: String, markdown: String, existingId: String?,
    ) = upsertDoc(folder, mediaId, KIND_SUMMARY, summaryId.toString(), title, markdown, existingId)

    /** A copy of the transcript in a user folder; one per folder and transcript run. */
    suspend fun upsertFolderCopyDoc(
        folder: suspend () -> String, mediaId: Long, folderId: Long, run: Int, title: String, markdown: String, existingId: String?,
    ) = upsertDoc(folder, mediaId, KIND_FOLDER_COPY, "$folderId-$run", title, markdown, existingId)

    /** The "Open me first" Doc in a recording's Urgent folder. */
    suspend fun upsertUrgentDoc(folder: suspend () -> String, mediaId: Long, title: String, markdown: String) =
        upsertDoc(folder, mediaId, KIND_URGENT_DOC, null, title, markdown, null)

    /**
     * Creates a Google Doc from Markdown, or updates that same Doc in place (e.g. to add the audio link) without
     * moving it. [folder] is only resolved when a new Doc is created. Docs are tagged with mediaId + kind (+ [ref])
     * so a retry after a crash finds the Doc instead of creating a duplicate.
     */
    private suspend fun upsertDoc(
        folder: suspend () -> String, mediaId: Long, kind: String, ref: String?, title: String, markdown: String, existingId: String?,
    ): DriveFile {
        val media = markdown.toRequestBody(MARKDOWN)
        val docId = existingId ?: findTagged(mediaId, kind, ref)?.id
        if (docId != null) {
            // Multipart PATCH: replace the content and keep the name in sync.
            val body = MultipartBody.Builder()
                .setType("multipart/related".toMediaType())
                .addPart(JSONObject().put("name", title).toString().toRequestBody(Http.JSON))
                .addPart(media)
                .build()
            val req = Request.Builder()
                .url("$UPLOAD/files/$docId?uploadType=multipart&fields=id,webViewLink")
                .header("Authorization", "Bearer $token")
                .patch(body)
                .build()
            return parseFile(http.newCall(req).bodyOrThrow("Drive update doc").second)
        }

        val meta = JSONObject()
            .put("name", title)
            .put("mimeType", "application/vnd.google-apps.document") // Drive converts the Markdown
            .put("parents", JSONArray().put(folder()))
            .put("appProperties", tags(mediaId, kind).apply { if (ref != null) put("ref", ref) })
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(Http.JSON))
            .addPart(media)
            .build()
        val req = Request.Builder()
            .url("$UPLOAD/files?uploadType=multipart&fields=id,webViewLink")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        return parseFile(http.newCall(req).bodyOrThrow("Drive create doc").second)
    }

    /** Resumable upload of the original audio, streamed from MediaStore. */
    suspend fun uploadAudio(
        resolver: ContentResolver, uri: Uri, folder: suspend () -> String, mediaId: Long,
        name: String, mime: String, size: Long,
    ): DriveFile = upload(folder, mediaId, KIND_AUDIO, null, name, mime, size) {
        resolver.openInputStream(uri) ?: error("Recording can no longer be read")
    }

    /** One audio part in an Urgent folder ([part] 1, 2, ...). A retry finds the part already uploaded. */
    suspend fun uploadUrgentPart(
        folder: suspend () -> String, mediaId: Long, part: Int, name: String, mime: String, size: Long, open: () -> InputStream,
    ): DriveFile = upload(folder, mediaId, KIND_URGENT_PART, part.toString(), name, mime, size, open)

    private suspend fun upload(
        folder: suspend () -> String, mediaId: Long, kind: String, ref: String?,
        name: String, mime: String, size: Long, open: () -> InputStream,
    ): DriveFile {
        findTagged(mediaId, kind, ref)?.let { return it }

        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put(folder()))
            .put("appProperties", tags(mediaId, kind).apply { if (ref != null) put("ref", ref) })
        val start = Request.Builder()
            .url("$UPLOAD/files?uploadType=resumable&fields=id,webViewLink")
            .header("Authorization", "Bearer $token")
            .header("X-Upload-Content-Type", mime)
            .header("X-Upload-Content-Length", size.toString())
            .post(meta.toString().toRequestBody(Http.JSON))
            .build()
        val (startResponse, _) = http.newCall(start).bodyOrThrow("Drive audio upload start")
        val session = startResponse.header("Location") ?: error("Drive returned no upload session URL")

        val put = Request.Builder()
            .url(session)
            .put(StreamingBody(mime.toMediaType(), size, open))
            .build()
        return parseFile(http.newCall(put).bodyOrThrow("Drive audio upload").second)
    }

    private suspend fun findTagged(mediaId: Long, kind: String, ref: String? = null): DriveFile? = search(
        "appProperties has { key='mediaId' and value='$mediaId' } and " +
            "appProperties has { key='kind' and value='$kind' } and " +
            (ref?.let { "appProperties has { key='ref' and value='$it' } and " } ?: "") +
            "trashed = false"
    )

    private suspend fun search(q: String): DriveFile? {
        val url = "$API/files?q=${URLEncoder.encode(q, "UTF-8")}&fields=files(id,webViewLink)&pageSize=1&spaces=drive"
        val (_, json) = http.newCall(get(url)).bodyOrThrow("Drive search")
        val first = JSONObject(json).optJSONArray("files")?.optJSONObject(0) ?: return null
        return DriveFile(first.getString("id"), first.optString("webViewLink").ifBlank { null })
    }

    private fun get(url: String) = Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()

    private fun parseFile(json: String): DriveFile {
        val o = JSONObject(json)
        return DriveFile(o.getString("id"), o.optString("webViewLink").ifBlank { null })
    }

    private fun tags(mediaId: Long, kind: String) = JSONObject().put("mediaId", mediaId.toString()).put("kind", kind)

    companion object {
        private const val API = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val KIND_TRANSCRIPT = "transcript"
        private const val KIND_SUMMARY = "summary"
        private const val KIND_AUDIO = "audio"
        private const val KIND_FOLDER_COPY = "folder-copy"
        private const val KIND_URGENT_PART = "urgent-part"
        private const val KIND_URGENT_DOC = "urgent-doc"
        private val MARKDOWN = "text/markdown; charset=utf-8".toMediaType()
    }
}
