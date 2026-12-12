package com.example.data.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs on a device/emulator: splitting uses Android's real MediaExtractor/MediaMuxer. */
@RunWith(AndroidJUnit4::class)
class AudioSplitterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun splitsAacIntoPlayablePartsUnderTheLimit() {
        // 16 s, ~138 KB AAC recording (generated with macOS `say` + `afconvert`).
        val source = File(context.cacheDir, "speech.m4a")
        testContext.assets.open("speech.m4a").use { input -> source.outputStream().use { input.copyTo(it) } }
        val outDir = File(context.cacheDir, "split-test").apply { deleteRecursively() }
        val limit = 40_000L

        val chunks = AudioSplitter.split(context, Uri.fromFile(source), outDir, limit, "speech.m4a", source.length(), 16_320)

        assertTrue("expected several parts, got ${chunks.size}", chunks.size >= 3)
        var totalUs = 0L
        chunks.forEachIndexed { i, c ->
            assertTrue("${c.fileName} is ${c.file.length()} bytes", c.file.length() <= limit)
            assertTrue(c.fileName.endsWith(".m4a"))
            if (i > 0) assertTrue(c.startMs > chunks[i - 1].startMs)
            val ex = MediaExtractor().apply { setDataSource(c.file.path) }
            val format = ex.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, format.getString(MediaFormat.KEY_MIME))
            totalUs += format.getLong(MediaFormat.KEY_DURATION)
            ex.release()
        }
        // The parts together cover the whole recording (within a few frames).
        assertTrue("parts cover ${totalUs / 1000} ms", kotlin.math.abs(totalUs / 1000 - 16_320) < 500)
        outDir.deleteRecursively()
        source.delete()
    }
}
