package com.handstrudel.aisong

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OkHttp for the two file transfers of AI songs, with the video upload's timeouts
 * (`AndroidUploadPlatform`). The PUT sends exactly the signed headers (4.7): `Content-Type` and
 * `Content-Length` come from the body, which OkHttp writes as the headers' values, and every
 * other signed header (`If-None-Match: *`) is copied as is. Cancelling the coroutine cancels the
 * call.
 */
class OkHttpAISongTransfer(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) : AISongFileTransfer {

    override suspend fun put(url: String, headers: Map<String, String>, file: File, onProgress: (Float) -> Unit): Int {
        val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
        val body = ProgressFileBody(file, contentType?.toMediaTypeOrNull(), onProgress)
        val builder = Request.Builder().url(url).put(body)
        for ((name, value) in headers) {
            if (name.equals("Content-Length", ignoreCase = true)) continue // written by OkHttp from the body
            builder.header(name, value)
        }
        return http.newCall(builder.build()).await().use { it.code }
    }

    override suspend fun get(url: String, to: File) {
        val response = http.newCall(Request.Builder().url(url).get().build()).await()
        response.use {
            if (!it.isSuccessful) throw IOException("Download failed (${it.code}).")
            val body = it.body ?: throw IOException("Empty download.")
            withContext(Dispatchers.IO) {
                val temp = File(to.parentFile, to.name + ".part")
                temp.outputStream().use { out -> body.byteStream().use { input -> input.copyTo(out) } }
                if (!temp.renameTo(to)) {
                    temp.delete()
                    throw IOException("Couldn't keep the download.")
                }
            }
        }
    }

    private class ProgressFileBody(
        private val file: File,
        private val type: MediaType?,
        private val onProgress: (Float) -> Unit,
    ) : RequestBody() {
        override fun contentType(): MediaType? = type
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = contentLength().coerceAtLeast(1)
            var sent = 0L
            file.source().use { source ->
                val buffer = okio.Buffer()
                while (true) {
                    val read = source.read(buffer, SEGMENT)
                    if (read == -1L) break
                    sink.write(buffer, read)
                    sent += read
                    onProgress((sent.toFloat() / total).coerceIn(0f, 1f))
                }
            }
        }
    }

    private companion object {
        const val SEGMENT = 64L * 1024
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { cont.resume(response) }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
