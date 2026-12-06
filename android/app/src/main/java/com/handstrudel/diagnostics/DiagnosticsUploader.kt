package com.handstrudel.diagnostics

import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The POST the uploader sends, split out so tests can check it without a network. */
data class DiagnosticsRequest(val url: String, val headers: Map<String, String>, val body: String)

/** The backend's answer: the HTTP status and, for a refusal, the start of PostgREST's error body. */
data class DiagnosticsResponse(val status: Int, val body: String = "")

/**
 * Posts `app_diagnostics` rows to our own Supabase table and keeps the ones worth retrying
 * (iOS `DiagnosticsUploader`). No third-party SDK.
 *
 * Only when the player opted in to Usage Analytics: while opted out nothing is uploaded and
 * whatever was pending is deleted. Calls block on the network; run them off the main thread.
 * [transport] returns the backend's answer and throws [IOException] when there was none.
 */
class DiagnosticsUploader(
    private val backend: () -> Backend?,
    private val isOptedIn: () -> Boolean,
    private val store: DiagnosticsStore,
    private val transport: (DiagnosticsRequest) -> DiagnosticsResponse = { post(it) },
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
        val response = try {
            transport(request(rows, backend))
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        if (response != null && isFinal(response)) {
            // Accepted, or rejected for good (a retry would fail the same way). Rows the crash
            // handler added while this ran stay.
            store.update { current -> current.filterNot { it in rows } }
        } else {
            if (response != null && backendLacksAndroid(response)) {
                Log.w(TAG, "the backend does not take Android diagnostics yet (its app_diagnostics migration is not applied): keeping ${rows.size} row(s)")
            }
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
        private const val TAG = "Diagnostics"
        private const val TIMEOUT_MS = 15_000

        /** As much of an error body as is read: PostgREST's `{code, details, hint, message}` is far shorter. */
        internal const val MAX_ERROR_BODY_BYTES = 16 * 1024

        /** PostgreSQL's `check_violation`. */
        private const val CHECK_VIOLATION = "23514"

        /** The table's check on `platform`, which allows `android` once the Android migration is applied. */
        internal const val PLATFORM_CHECK = "app_diagnostics_platform_check"

        /**
         * The rows need not be sent again: accepted (2xx), or rejected for good (4xx: a retry
         * would fail the same way), as on iOS. Anything else keeps them for the next launch,
         * and so does the one refusal that is not about the rows ([backendLacksAndroid]).
         */
        fun isFinal(response: DiagnosticsResponse): Boolean = when (response.status) {
            in 200..299 -> true
            in 400..499 -> !backendLacksAndroid(response)
            else -> false
        }

        /**
         * The backend's `app_diagnostics` table still only takes `ios`: the migration
         * `20261201010000_app_diagnostics_android.sql` is not applied yet. PostgREST then
         * refuses the insert (HTTP 400) with PostgreSQL's error, `{"code":"23514","message":"new
         * row for relation … violates check constraint \"app_diagnostics_platform_check\"", …}`.
         * The error code and the constraint decide, not which 4xx status carries them.
         *
         * An app released ahead of that migration would otherwise throw every report away.
         * Kept, they are accepted once it is applied; the pending file never holds more than
         * [DiagnosticsStore.MAX_PENDING_ROWS] rows, and opting out still deletes them.
         */
        fun backendLacksAndroid(response: DiagnosticsResponse): Boolean {
            if (response.status !in 400..499) return false
            val error = try {
                Json.parseToJsonElement(response.body) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return false
            fun text(name: String) = (error[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return text("code") == CHECK_VIOLATION && text("message").orEmpty().contains(PLATFORM_CHECK)
        }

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

        /**
         * No auth header, no cookies, no cache, 15 s (iOS uses an ephemeral session). The body of
         * a refusal is read only to recognise [backendLacksAndroid]; it is never logged or kept.
         */
        fun post(request: DiagnosticsRequest): DiagnosticsResponse {
            val connection = URL(request.url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.useCaches = false
                connection.doOutput = true
                request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                connection.outputStream.use { it.write(request.body.toByteArray()) }
                val status = connection.responseCode
                return DiagnosticsResponse(status, if (status in 400..499) errorBody(connection) else "")
            } finally {
                connection.disconnect()
            }
        }

        /** The start of the error body; empty when it cannot be read, and the status alone then decides. */
        private fun errorBody(connection: HttpURLConnection): String = try {
            connection.errorStream?.use { stream ->
                val buffer = ByteArray(MAX_ERROR_BODY_BYTES)
                var length = 0
                while (length < buffer.size) {
                    val read = stream.read(buffer, length, buffer.size - length)
                    if (read < 0) break
                    length += read
                }
                String(buffer, 0, length, Charsets.UTF_8)
            }.orEmpty()
        } catch (_: IOException) {
            ""
        }
    }
}
