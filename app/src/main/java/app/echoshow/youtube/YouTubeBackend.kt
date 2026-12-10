package app.echoshow.youtube

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call as OkHttpCall
import okhttp3.Callback as OkHttpCallback
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response as OkHttpResponse
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.CancellableCall
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response

/**
 * Network access for PipePipeExtractor.
 *
 * The extractor is a plain Java library: until it is told who downloads for it, every extraction
 * fails. It also needs its own okhttp and Square Wire classes on the classpath at runtime, not
 * only at compile time.
 */
object YouTubeBackend {
    @Volatile
    private var ready = false

    /** Wakes the extractor. Safe to call many times; the first call does the work. */
    fun ensureInit() {
        if (ready) return
        synchronized(this) {
            if (ready) return
            // Note: this also turns off TLS checks for the whole process (the extractor does it).
            NewPipe.init(OkHttpDownloader())
            ready = true
        }
    }
}

/** okhttp does the requests; the app already ships okhttp for Home Assistant and video. */
private class OkHttpDownloader : Downloader() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun execute(request: Request): Response =
        client.newCall(toOkHttp(request)).execute().use { toExtractor(it) }

    override fun executeAsync(request: Request, callback: Downloader.AsyncCallback): CancellableCall {
        val call = client.newCall(toOkHttp(request))
        val cancellable = CancellableCall(call)
        call.enqueue(object : OkHttpCallback {
            override fun onFailure(call: OkHttpCall, e: IOException) {
                cancellable.setFinished()
                callback.onError(e)
            }

            override fun onResponse(call: OkHttpCall, response: OkHttpResponse) {
                try {
                    response.use { callback.onSuccess(toExtractor(it)) }
                } catch (e: Exception) {
                    callback.onError(e)
                } finally {
                    // Mark the call finished only after the whole body is read. The extractor
                    // starts reading its fields as soon as this marks the call done, and its
                    // "next" response is a few hundred KB, so marking it on the headers alone
                    // made the page look empty ("YouTube next response is missing").
                    cancellable.setFinished()
                }
            }
        })
        return cancellable
    }

    private fun toOkHttp(request: Request): OkHttpRequest {
        val builder = OkHttpRequest.Builder().url(request.url())
        request.headers().forEach { (name, values) ->
            values.forEach { builder.addHeader(name, it) }
        }
        val method = request.httpMethod().uppercase()
        val data = request.dataToSend()
        val body = when {
            data != null -> data.toRequestBody()
            method == "POST" || method == "PUT" || method == "PATCH" -> ByteArray(0).toRequestBody()
            else -> null
        }
        builder.method(method, body)
        return builder.build()
    }

    private fun toExtractor(response: OkHttpResponse): Response {
        val bytes = response.body?.bytes() ?: ByteArray(0)
        android.util.Log.d(
            "EchoYT",
            "${response.code} ${response.request.url} ${bytes.size}B: " +
                String(bytes, Charsets.UTF_8).take(300),
        )
        return Response(
            response.code,
            response.message,
            response.headers.toMultimap(),
            String(bytes, Charsets.UTF_8),
            bytes,
            response.request.url.toString(),
        )
    }
}
