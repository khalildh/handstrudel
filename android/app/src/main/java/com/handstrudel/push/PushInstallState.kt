package com.handstrudel.push

import android.content.Context
import com.handstrudel.app.PrefsStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Push's own flags for this install: whether the notification prompt was answered
 * ([FcmPushRegistrar.ASKED_KEY]) and the token last registered from here
 * ([FcmPushRegistrar.REGISTERED_TOKEN_KEY]).
 *
 * They live in a file in the app's no-backup directory, not in its preferences file. The
 * preferences are part of Auto Backup and of device-to-device transfer, and both values would be
 * wrong on the install they are restored to: "asked" would be set although the system never
 * showed its prompt there, so the prompt would never come and the Notifications sheet would say
 * "off" instead of offering to turn them on; and the remembered token would be another phone's,
 * whose `device_tokens` row a sign-out here would delete. iOS keeps its flag in `UserDefaults`,
 * which a reinstall clears.
 *
 * The file is read once, on first use; [preload] makes that happen off the main thread at
 * process start. Changes are written through [io], off the caller's thread.
 */
class PushInstallState(private val file: () -> File?, private val io: Executor) : PrefsStore {
    private val lock = Any()
    private var values: MutableMap<String, String>? = null

    /** Reads the file on [io], so the first [getString] on the main thread finds it in memory. */
    fun preload() = io.execute { synchronized(lock) { loaded() } }

    override fun getString(key: String): String? = synchronized(lock) { loaded()[key] }

    override fun putString(key: String, value: String?) {
        synchronized(lock) {
            val values = loaded()
            if (values[key] == value) return
            if (value == null) values.remove(key) else values[key] = value
        }
        // Writes what is current when it runs, so two changes in a row cannot land out of order.
        io.execute { write(synchronized(lock) { loaded().toMap() }) }
    }

    /** Call with [lock] held. */
    private fun loaded(): MutableMap<String, String> = values ?: read().also { values = it }

    private fun read(): MutableMap<String, String> {
        val result = mutableMapOf<String, String>()
        try {
            val file = file() ?: return result
            if (!file.exists()) return result
            val json = Json.parseToJsonElement(file.readText()) as? JsonObject ?: return result
            for ((key, value) in json) (value as? JsonPrimitive)?.contentOrNull?.let { result[key] = it }
        } catch (_: Exception) {
            // Unreadable or half-written: like a fresh install, which only means asking again.
            result.clear()
        }
        return result
    }

    private fun write(snapshot: Map<String, String>) {
        try {
            val file = file() ?: return
            if (snapshot.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            // Write beside the file and rename, so a crash mid-write leaves the old state intact.
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(JsonObject(snapshot.mapValues { JsonPrimitive(it.value) }).toString())
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) temp.delete()
            }
        } catch (_: Exception) {
            // Best effort: the state stays right in memory for this process.
        }
    }

    companion object {
        const val FILE_NAME = "push-state.json"

        @Volatile private var instance: PushInstallState? = null

        /** The one store of this process, over `noBackupFilesDir` (never part of a backup or a transfer). */
        fun of(context: Context): PushInstallState = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                val io = Executors.newSingleThreadExecutor { task -> Thread(task, "push-state").apply { isDaemon = true } }
                PushInstallState({ File(app.noBackupFilesDir, FILE_NAME) }, io).also { instance = it }
            }
        }
    }
}
