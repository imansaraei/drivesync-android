package com.example.data.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.example.ai.FatalNotesException
import java.io.File
import java.nio.ByteBuffer

/**
 * Splits a recording into files under a size limit without re-encoding, for the Urgent folder (the Gemini app
 * takes files under 100 MB). AAC (.m4a/.mp4) and Opus are re-muxed sample by sample;
 * MP3 is cut by bytes, which MP3 decoders tolerate.
 */
object AudioSplitter {
    data class Chunk(val file: File, val startMs: Long, val fileName: String)

    fun split(
        context: Context, uri: Uri, outDir: File, maxBytes: Long,
        displayName: String, sizeBytes: Long, durationMs: Long,
    ): List<Chunk> {
        outDir.mkdirs()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw FatalNotesException("No audio track found in $displayName")
            val format = extractor.getTrackFormat(track)
            return when (val mime = format.getString(MediaFormat.KEY_MIME)) {
                MediaFormat.MIMETYPE_AUDIO_AAC -> remux(extractor, track, format, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, "m4a", outDir, maxBytes)
                MediaFormat.MIMETYPE_AUDIO_OPUS -> remux(extractor, track, format, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG, "ogg", outDir, maxBytes)
                MediaFormat.MIMETYPE_AUDIO_MPEG -> byteSplit(context, uri, outDir, maxBytes, sizeBytes, durationMs)
                else -> throw FatalNotesException(
                    "$displayName is too big for one file and its format ($mime) can't be split on the phone"
                )
            }
        } finally {
            extractor.release()
        }
    }

    private fun remux(
        extractor: MediaExtractor, track: Int, format: MediaFormat, container: Int, ext: String,
        outDir: File, maxBytes: Long,
    ): List<Chunk> {
        extractor.selectTrack(track)
        val bufferSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
        val buffer = ByteBuffer.allocate(maxOf(bufferSize, 64 * 1024))
        val info = MediaCodec.BufferInfo()
        val budget = maxBytes * 9 / 10 // leave room for container overhead
        val chunks = mutableListOf<Chunk>()
        var muxer: MediaMuxer? = null
        var muxTrack = -1
        var written = 0L
        var chunkStartUs = 0L

        fun finish() {
            muxer?.run { stop(); release() }
            muxer = null
        }

        try {
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val timeUs = extractor.sampleTime
                if (muxer == null || written + size > budget) {
                    finish()
                    val name = "part%03d.%s".format(chunks.size + 1, ext)
                    val file = File(outDir, name)
                    muxer = MediaMuxer(file.path, container).also {
                        muxTrack = it.addTrack(format)
                        it.start()
                    }
                    chunkStartUs = timeUs
                    written = 0
                    chunks += Chunk(file, timeUs / 1000, name)
                }
                info.set(0, size, timeUs - chunkStartUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer!!.writeSampleData(muxTrack, buffer, info)
                written += size
                extractor.advance()
            }
        } finally {
            finish()
        }
        return chunks
    }

    /** MP3 frames are self-contained, so plain byte ranges play; start times are estimated from the byte offset. */
    private fun byteSplit(
        context: Context, uri: Uri, outDir: File, maxBytes: Long, sizeBytes: Long, durationMs: Long,
    ): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        val part = maxBytes * 9 / 10
        context.contentResolver.openInputStream(uri)!!.use { input ->
            var offset = 0L
            val buf = ByteArray(64 * 1024)
            while (true) {
                val name = "part%03d.mp3".format(chunks.size + 1)
                val file = File(outDir, name)
                var n = 0L
                file.outputStream().use { out ->
                    while (n < part) {
                        val read = input.read(buf, 0, minOf(buf.size.toLong(), part - n).toInt())
                        if (read < 0) break
                        out.write(buf, 0, read)
                        n += read
                    }
                }
                if (n == 0L) { file.delete(); break }
                val startMs = if (sizeBytes > 0) durationMs * offset / sizeBytes else 0
                chunks += Chunk(file, startMs, name)
                offset += n
                if (n < part) break
            }
        }
        return chunks
    }
}
