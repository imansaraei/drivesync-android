package com.example.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.net.HttpException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiRateLimitTest {

    private val primary = "gemini-flash-latest"
    private val fallback = GeminiNotesEngine.FALLBACK_MODEL

    private val rateLimited = 429 to """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded"}}"""
    private val badRequest = 400 to """{"error":{"code":400,"message":"unsupported"}}"""
    private val ok = 200 to JSONObject()
        .put("candidates", JSONArray().put(JSONObject()
            .put("finishReason", "STOP")
            .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "# Title\n\nbody"))))))
        .toString()

    private class FakeGemini(private val onGenerate: (model: String) -> Pair<Int, String>) : Interceptor {
        val generateModels = mutableListOf<String>()

        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val url = req.url.toString()
            val (code, body) = when {
                ":generateContent" in url -> {
                    val model = url.substringAfter("/models/").substringBefore(":generateContent")
                    generateModels += model
                    onGenerate(model)
                }
                req.method == "GET" && "/v1beta/files/" in url -> 200 to """{"state":"ACTIVE"}"""
                req.method == "DELETE" -> 200 to "{}"
                else -> error("unexpected request: ${req.method} $url")
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun engine(model: String, fake: FakeGemini): GeminiNotesEngine {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return GeminiNotesEngine(context.contentResolver, "key", model, OkHttpClient.Builder().addInterceptor(fake).build())
    }

    /** Transcription with an already-uploaded file (resume state), so no upload request is made. */
    private fun transcribe(model: String, fake: FakeGemini): String {
        val uploaded = JSONObject().put("name", "files/abc").put("uri", "https://example/files/abc")
            .put("at", System.currentTimeMillis()).toString()
        val input = AudioInput(Uri.parse("content://recording/1"), "a.m4a", "audio/mp4", 1, 1_000, 0)
        return runBlocking { engine(model, fake).transcribe(input, uploaded) { } }
    }

    private fun generate(model: String, fake: FakeGemini): MeetingNotes =
        runBlocking { engine(model, fake).summarize("transcript", "prompt", RecordingInfo("a.m4a", 0, 1_000)) }

    @Test
    fun `429 on the chosen model is answered by the fallback model`() {
        val fake = FakeGemini { if (it == primary) rateLimited else ok }
        val notes = generate(primary, fake)
        assertEquals("Title", notes.title)
        assertEquals(listOf(primary, fallback), fake.generateModels)
    }

    @Test
    fun `transcription also falls back on 429`() {
        val fake = FakeGemini { if (it == primary) rateLimited else ok }
        assertEquals("# Title\n\nbody", transcribe(primary, fake))
        assertEquals(listOf(primary, fallback), fake.generateModels)
    }

    @Test
    fun `a failing fallback surfaces the original 429, never a permanent failure`() {
        val fake = FakeGemini { if (it == primary) rateLimited else badRequest }
        try {
            generate(primary, fake)
            fail("expected the 429 to be rethrown")
        } catch (e: HttpException) {
            assertEquals(429, e.code)
            assertTrue(e.isRateLimited)
        }
        assertEquals(listOf(primary, fallback), fake.generateModels)
    }

    @Test
    fun `no second attempt when already on the fallback model`() {
        val fake = FakeGemini { rateLimited }
        try {
            generate(fallback, fake)
            fail("expected a 429")
        } catch (e: HttpException) {
            assertTrue(e.isRateLimited)
        }
        assertEquals(listOf(fallback), fake.generateModels)
    }

    @Test
    fun `other errors do not trigger the fallback`() {
        val fake = FakeGemini { badRequest }
        try {
            generate(primary, fake)
            fail("expected a fatal error")
        } catch (e: FatalNotesException) {
            assertFalse(e.message.isNullOrBlank())
        }
        assertEquals(listOf(primary), fake.generateModels)
    }
}
