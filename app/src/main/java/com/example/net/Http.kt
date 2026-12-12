package com.example.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Non-2xx HTTP response. [retryable] separates transient failures from ones a retry won't fix. */
class HttpException(val code: Int, val body: String, what: String) :
    IOException("$what failed: HTTP $code ${body.take(300)}") {
    val retryable: Boolean get() = code == 408 || code == 429 || code >= 500

    /** Quota/rate limit: shared by every request to that API, so the whole queue should back off. */
    val isRateLimited: Boolean get() = code == 429
}

object Http {
    /** Long timeouts: audio uploads and long-recording generation can take minutes. */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .writeTimeout(10, TimeUnit.MINUTES)
            .build()
    }

    val JSON: MediaType = "application/json; charset=utf-8".toMediaType()
}

/** Suspends on an OkHttp call; cancelling the coroutine (e.g. WorkManager stopping the job) cancels the request. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }
    })
}

/** Executes the call and returns the body, throwing [HttpException] for non-2xx responses. */
suspend fun Call.bodyOrThrow(what: String): Pair<Response, String> {
    val response = await()
    response.use {
        val body = it.body?.string().orEmpty()
        if (!it.isSuccessful) throw HttpException(it.code, body, what)
        return it to body
    }
}

/** Streams a file from a ContentResolver without loading it into memory. */
class StreamingBody(
    private val mediaType: MediaType,
    private val length: Long,
    private val open: () -> InputStream,
) : RequestBody() {
    override fun contentType() = mediaType
    override fun contentLength() = length
    override fun writeTo(sink: BufferedSink) {
        open().source().use { sink.writeAll(it) }
    }
}
