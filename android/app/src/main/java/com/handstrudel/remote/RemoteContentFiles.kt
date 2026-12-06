package com.handstrudel.remote

import java.io.File

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Store behaviour"). iOS `RemoteCache` plus the
// DEBUG fixture variables `HANDSTRUDEL_REMOTE_CONFIG_FIXTURE` / `HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE`,
// which Android replaces with files a tester pushes with `adb shell run-as`.

/**
 * The folder that holds the remote caches (`filesDir/RemoteContent` in the app, a temporary
 * directory in tests). Every read and write fails quietly: a missing or broken cache means
 * "start from the defaults".
 */
class RemoteContentFiles(val directory: File) {
    /** The file's text, or null when it does not exist or cannot be read. */
    fun read(name: String): String? = runCatching {
        File(directory, name).takeIf { it.isFile }?.readText()
    }.getOrNull()

    /** Writes [text] to [name] atomically (temporary file, then rename). Failures are ignored. */
    fun write(name: String, text: String) {
        runCatching {
            directory.mkdirs()
            val target = File(directory, name)
            val temporary = File(directory, "$name.tmp")
            temporary.writeText(text)
            if (!temporary.renameTo(target)) {
                target.delete()
                if (!temporary.renameTo(target)) {
                    temporary.delete()
                }
            }
        }
    }

    fun exists(name: String): Boolean = File(directory, name).isFile

    /**
     * Debug builds only: the content of a fixture file that replaces the network response (a JSON
     * array of rows in the RPC's format), or null. Release builds never look for it.
     */
    fun fixture(name: String, debug: Boolean): String? = if (debug) read(name) else null

    companion object {
        /** `filesDir/RemoteContent` (iOS: Application Support/RemoteContent). */
        const val DIRECTORY = "RemoteContent"
        const val CONFIG_CACHE = "remote-config.json"
        const val CATALOG_CACHE = "instrument-catalog.json"
        const val CONFIG_FIXTURE = "remote-config-fixture.json"
        const val CATALOG_FIXTURE = "instrument-catalog-fixture.json"
    }
}
