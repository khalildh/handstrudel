package com.handstrudel.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * The rows waiting for an upload (iOS `pending-diagnostics.json`): written by the crash handler
 * as the process dies, and kept after an upload that failed for a reason worth retrying.
 * At most [MAX_PENDING_ROWS], newest kept.
 *
 * Every operation is short and holds the lock only for its own file access, so the crash handler
 * never waits on an upload in progress.
 */
class DiagnosticsStore(private val file: () -> File?) {
    private val lock = Any()

    fun load(): List<JsonObject> = synchronized(lock) { read() }

    fun count(): Int = load().size

    /** Adds one row and writes the file before returning (the process may be about to die). */
    fun append(row: JsonObject) = update { it + row }

    /** Replaces the pending rows with [transform] of the current ones, as one step. */
    fun update(transform: (List<JsonObject>) -> List<JsonObject>) = synchronized(lock) { write(transform(read())) }

    fun clear() = synchronized(lock) { write(emptyList()) }

    private fun read(): List<JsonObject> {
        val file = file() ?: return emptyList()
        return try {
            if (!file.exists()) return emptyList()
            (Json.parseToJsonElement(file.readText()) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
        } catch (_: Exception) {
            // Unreadable or half-written: nothing to retry.
            emptyList()
        }
    }

    private fun write(rows: List<JsonObject>) {
        val file = file() ?: return
        try {
            if (rows.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            // Write beside the file and rename, so a crash mid-write leaves the old rows intact.
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(JsonArray(rows.takeLast(MAX_PENDING_ROWS)).toString())
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) temp.delete()
            }
        } catch (_: Exception) {
            // Best effort: diagnostics must never cause a failure of their own.
        }
    }

    companion object {
        /** At most this many rows wait on the device for a retry (iOS `maxPendingRows`). */
        const val MAX_PENDING_ROWS = 50
        const val FILE_NAME = "pending-diagnostics.json"
    }
}
