package com.example.data.drive

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Drive layout for new files:
 *
 *     DriveSync/
 *       Transcriptions/         "Voice 001 - Transcript"
 *       Prompted/<prompt name>/ "Voice 001 - Meeting notes"
 *       Master Files/           the original recordings
 *       <user folder>/          copies of transcripts ("Work", "Personal", ...)
 *       Urgent/<date time name>/ audio parts and a ready prompt for the Gemini app
 *
 * Folders are found or created on first use. Files made by earlier versions stay where they are (the old
 * "Voice Notes" folder); updating one of those, e.g. to add the audio link, edits it in place.
 */
class DriveFolders(private val client: DriveClient) {
    private val cache = mutableMapOf<String, String>()

    suspend fun transcriptions(): String = folder(root(), TRANSCRIPTIONS)
    suspend fun masterFiles(): String = folder(root(), MASTER_FILES)
    suspend fun prompted(promptName: String): String =
        folder(folder(root(), PROMPTED), promptName.trim().ifBlank { "Untitled prompt" })

    /** A folder the user made in the app. */
    suspend fun user(name: String): String = folder(root(), name.trim())
    suspend fun urgent(name: String): String = folder(folder(root(), URGENT), name)

    private suspend fun root(): String = folder(null, ROOT)

    // One lock for the whole app process: the processing and Drive-sync workers can run at the same time
    // and must not both create "DriveSync".
    private suspend fun folder(parentId: String?, name: String): String =
        cache["$parentId/$name"] ?: lock.withLock {
            cache.getOrPut("$parentId/$name") { client.findOrCreateFolder(name, parentId) }
        }

    companion object {
        const val ROOT = "DriveSync"
        const val TRANSCRIPTIONS = "Transcriptions"
        const val PROMPTED = "Prompted"
        const val MASTER_FILES = "Master Files"
        const val URGENT = "Urgent"

        /** The app's own folders; a user folder can't take one of these names. */
        val RESERVED = setOf(TRANSCRIPTIONS, PROMPTED, MASTER_FILES, URGENT)

        fun url(folderId: String) = "https://drive.google.com/drive/folders/$folderId"
        private val lock = Mutex()
    }
}
