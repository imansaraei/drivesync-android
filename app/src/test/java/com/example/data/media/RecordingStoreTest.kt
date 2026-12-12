package com.example.data.media

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingStoreTest {

    @Test
    fun `scan matches the chosen folder and the imports folder, each with subfolders`() {
        val (clause, args) = RecordingStore.pathSelection(listOf("Recordings/Voice Recorder/", RecordingStore.importsRelativePath))
        assertEquals("(relative_path LIKE ? OR relative_path LIKE ?)", clause)
        assertEquals(listOf("Recordings/Voice Recorder/%", "Recordings/DriveSync imports/%"), args)
    }

    @Test
    fun `same folder twice is matched once`() {
        val (clause, args) = RecordingStore.pathSelection(listOf("Music/", "Music/"))
        assertEquals("(relative_path LIKE ?)", clause)
        assertEquals(listOf("Music/%"), args)
    }

    @Test
    fun `folder picker lists folders by number of audio files`() {
        val folders = RecordingStore.countFolders(
            listOf("Recordings/Voice Recorder/", "Music/", "Recordings/Voice Recorder/", "Download/", "Music/", "Recordings/Voice Recorder/")
        )
        assertEquals(listOf("Recordings/Voice Recorder/" to 3, "Music/" to 2, "Download/" to 1), folders)
    }
}
