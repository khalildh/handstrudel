package com.handstrudel.diagnostics

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The POST the uploader sends, split out so tests can check it without a network. */
data class DiagnosticsRequest(val url: String, val headers: Map<String, String>, val body: String)

/**
 * Posts `app_diagnostics` rows to our own Supabase table and keeps the ones worth retrying
 * (iOS `DiagnosticsUploader`). No third-party SDK.
 *
 * Only when the player opted in to Usage Analytics: while opted out nothing is uploaded and
 * whatever was pending is deleted. Calls block on the network; run them off the main thread.
 * [transport] returns the HTTP status and throws [IOException] when there was no answer.
 */
class DiagnosticsUploader(
    private val backend: () -> Backend?,
    private val isOptedIn: () -> Boolean,
    private val store: DiagnosticsStore,
    private val transport: (DiagnosticsRequest) -> Int = { post(it) },
) {
    /** Null when the Supabase URL or key is not configured: then nothing is sent or kept. */
    data class Backend(val baseUrl: String, val anonKey: String)

    /** New rows from this launch (process exits the system recorded), sent with anything pending. */
    @Synchronized
    fun receive(rows: List<JsonObject>) {
        if (!isOptedIn()) return store.clear()
        val backend = backend() ?: return
        if (rows.isEmpty()) return
        upload(store.load() + rows, backend)
    }

    /** Retries what an earlier launch could not send, including the row a crash left behind. */
    @Synchronized
    fun flushPending() {
        if (!isOptedIn()) return store.clear()
        val pending = store.load()
        val backend = backend() ?: return
        if (pending.isEmpty()) return
        upload(pending, backend)
    }

    fun pendingCount(): Int = store.count()

    /** Usage Analytics was switched: turning it off deletes what was waiting. */
    fun optInChanged(optedIn: Boolean) {
        if (!optedIn) store.clear()
    }

    private fun upload(all: List<JsonObject>, backend: Backend) {
        val rows = all.takeLast(DiagnosticsStore.MAX_PENDING_ROWS)
        val status = try {
            transport(request(rows, backend))
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        if (status != null && (status in 200..299 || status in 400..499)) {
            // Accepted, or rejected for good (a retry would fail the same way). Rows the crash
            // handler added while this ran stay.
            store.update { current -> current.filterNot { it in rows } }
        } else {
            store.update { current -> merge(current, rows).takeLast(DiagnosticsStore.MAX_PENDING_ROWS) }
        }
    }

    /**
     * What to keep after a failed upload of [sent], oldest first: the rows already on file, with
     * the ones that were only in memory put after the pending rows they were sent with and
     * before anything the crash handler added since.
     */
    private fun merge(current: List<JsonObject>, sent: List<JsonObject>): List<JsonObject> {
        val unsaved = sent.filterNot { it in current }
        val lastSent = current.indexOfLast { it in sent }
        return current.subList(0, lastSent + 1) + unsaved + current.subList(lastSent + 1, current.size)
    }

    companion object {
        private const val TIMEOUT_MS = 15_000

        fun request(rows: List<JsonObject>, backend: Backend): DiagnosticsRequest = DiagnosticsRequest(
            url = backend.baseUrl.trimEnd('/') + "/rest/v1/app_diagnostics",
            headers = mapOf(
                "Content-Type" to "application/json",
                "apikey" to backend.anonKey,
                // The app has no select grant on the table, so it must not ask for the row back.
                "Prefer" to "return=minimal",
            ),
            body = JsonArray(rows).toString(),
        )

        /** No auth header, no cookies, no cache, 15 s (iOS uses an ephemeral session). */
        fun post(request: DiagnosticsRequest): Int {
            val connection = URL(request.url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.useCaches = false
                connection.doOutput = true
                request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                connection.outputStream.use { it.write(request.body.toByteArray()) }
                return connection.responseCode
            } finally {
                connection.disconnect()
            }
        }
    }
}
