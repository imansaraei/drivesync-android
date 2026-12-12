package com.example.data.media

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

data class AudioItem(
    val mediaId: Long,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val isPending: Boolean,
) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
}

/** MediaStore access: finding Voice Recorder files and writing the Markdown notes. */
object RecordingStore {
    const val NOTES_RELATIVE_PATH = "Documents/VoiceNotes/"

    private val AUDIO_PROJECTION = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.DISPLAY_NAME,
        MediaStore.Audio.Media.RELATIVE_PATH,
        MediaStore.Audio.Media.MIME_TYPE,
        MediaStore.Audio.Media.SIZE,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.DATE_ADDED,
        MediaStore.Audio.Media.DATE_MODIFIED,
        MediaStore.Audio.Media.IS_PENDING,
    )

    val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun hasAudioPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED

    /**
     * Where recordings shared to DriveSync are copied (e.g. from Xiaomi Recorder, whose files live in
     * Android/data, which no other app can read). Always watched, next to the chosen folder.
     * Audio files may only go under Recordings/ from Android 12; Music/ before that.
     */
    val importsRelativePath: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Recordings/DriveSync imports/" else "Music/DriveSync imports/"

    /** Finalized recordings under any of [relativePaths] (and their subfolders) added at or after [sinceSec]. */
    fun findRecordings(context: Context, relativePaths: List<String>, sinceSec: Long): List<AudioItem> {
        val (pathClause, pathArgs) = pathSelection(relativePaths)
        val selection = "$pathClause AND ${MediaStore.Audio.Media.DATE_ADDED} >= ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
        return queryAudio(context, selection, (pathArgs + sinceSec.toString()).toTypedArray())
    }

    /** `(RELATIVE_PATH LIKE ? OR ...)` matching each folder and its subfolders. */
    fun pathSelection(relativePaths: List<String>): Pair<String, List<String>> {
        val paths = relativePaths.distinct()
        val clause = paths.joinToString(" OR ", "(", ")") { "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?" }
        return clause to paths.map { "$it%" }
    }

    /** Folders that contain audio this app can see, with how many files each, most files first. */
    fun audioFolders(context: Context): List<Pair<String, Int>> {
        val paths = mutableListOf<String>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media.RELATIVE_PATH),
            "${MediaStore.Audio.Media.IS_PENDING} = 0", null, null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(paths::add) }
        return countFolders(paths)
    }

    fun countFolders(paths: List<String>): List<Pair<String, Int>> =
        paths.groupingBy { it }.eachCount().toList().sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    /**
     * Copies a shared audio file into [importsRelativePath] so the normal pipeline picks it up.
     * Returns false when the same file (name and size) was already imported.
     */
    fun importAudio(context: Context, source: Uri): Boolean {
        val resolver = context.contentResolver
        var name = "Shared recording ${System.currentTimeMillis()}.m4a"
        var size = -1L
        resolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (size >= 0) {
            val dupe = "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND " +
                "${MediaStore.Audio.Media.SIZE} = ?"
            if (queryAudio(context, dupe, arrayOf(importsRelativePath, name, size.toString())).isNotEmpty()) return false
        }

        val target = resolver.insert(
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, resolver.getType(source) ?: "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, importsRelativePath)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        ) ?: error("Could not create $name in $importsRelativePath")
        try {
            resolver.openInputStream(source)!!.use { input -> resolver.openOutputStream(target)!!.use { input.copyTo(it) } }
            resolver.update(target, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null) // don't leave a half-written copy behind
            throw e
        }
        return true
    }

    fun find(context: Context, mediaId: Long): AudioItem? =
        queryAudio(context, "${MediaStore.Audio.Media._ID} = ?", arrayOf(mediaId.toString())).firstOrNull()

    private fun queryAudio(context: Context, selection: String, args: Array<String>): List<AudioItem> {
        val result = mutableListOf<AudioItem>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            AUDIO_PROJECTION,
            selection,
            args,
            "${MediaStore.Audio.Media.DATE_ADDED} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                result += AudioItem(
                    mediaId = c.getLong(0),
                    displayName = c.getString(1).orEmpty(),
                    relativePath = c.getString(2).orEmpty(),
                    mimeType = c.getString(3) ?: "audio/mp4",
                    sizeBytes = c.getLong(4),
                    durationMs = c.getLong(5),
                    dateAddedSec = c.getLong(6),
                    dateModifiedSec = c.getLong(7),
                    isPending = c.getInt(8) != 0,
                )
            }
        }
        return result
    }

    /**
     * True when the recorder has finished writing: not pending, not modified in the last
     * [quietMs], and the size is unchanged across a short wait.
     */
    suspend fun isStable(context: Context, mediaId: Long, quietMs: Long = 15_000, probeMs: Long = 4_000): Boolean {
        val first = find(context, mediaId) ?: return false
        if (first.isPending || first.sizeBytes <= 0) return false
        if (System.currentTimeMillis() - first.dateModifiedSec * 1000 < quietMs) return false
        delay(probeMs)
        val second = find(context, mediaId) ?: return false
        return !second.isPending && second.sizeBytes == first.sizeBytes
    }

    /** Writes (or overwrites) a Markdown file in Documents/VoiceNotes/ and returns its content Uri. */
    fun writeNotes(context: Context, fileName: String, markdown: String, existing: Uri? = null): Uri {
        val resolver = context.contentResolver
        val target = existing?.takeIf { uri ->
            runCatching { resolver.openOutputStream(uri, "wt")?.close() }.isSuccess
        } ?: resolver.insert(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
                put(MediaStore.MediaColumns.RELATIVE_PATH, NOTES_RELATIVE_PATH)
            }
        ) ?: error("Could not create $fileName in $NOTES_RELATIVE_PATH")

        resolver.openOutputStream(target, "wt")!!.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
        return target
    }
}
