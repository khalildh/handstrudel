package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Opening a file", 3.10). iOS
// `ContentView.openInstrumentFile(_:)`.

/**
 * What `LinkHooks.instrumentFile` runs: a `.handstrudel-instrument` file opened from another app
 * (a file manager, a chat app, this app's own export) is imported into My instruments.
 *
 * The bytes are read off the main thread ([read], at most [READ_LIMIT] of them, so a file over
 * the import limit is refused as too large without reading all of it); the import and [present]
 * run on [scope]'s (main) thread. [present] gets the notice: "Added <name> to My instruments."
 * or the error text. The app decides where it shows (an alert over a running session, else My
 * instruments on the Music tab).
 */
class InstrumentFileOpener(
    private val read: suspend (url: String) -> ByteArray,
    private val importFile: (ByteArray) -> MyInstrument,
    private val sync: () -> Unit,
    private val scope: CoroutineScope,
    private val present: (notice: String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * Returns true for every `content://` and `file://` URL: only the instrument file filters of
     * the manifest deliver those to the app (iOS `InstrumentDocument.isInstrumentFile(url)`).
     */
    fun open(url: String): Boolean {
        if (!accepts(url)) return false
        scope.launch {
            val notice = try {
                val bytes = withContext(io) { read(url) }
                val item = importFile(bytes)
                sync()
                added(item.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(e)
            }
            present(notice)
        }
        return true
    }

    companion object {
        /** One byte more than the import limit, so an oversized file is still seen as oversized. */
        const val READ_LIMIT = InstrumentSpec.BYTE_LIMIT * 4 + 1

        /** Android's own text for a file that could not be read at all (iOS shows the system's error). */
        const val READ_FAILED = "Couldn't open this instrument file."

        fun accepts(url: String): Boolean =
            url.startsWith("content://", ignoreCase = true) || url.startsWith("file://", ignoreCase = true)

        fun added(name: String): String = "Added $name to My instruments."

        /** The notice for a failed open: the loader's or the store's text, else [READ_FAILED]. */
        fun message(error: Throwable): String = when (error) {
            is com.handstrudel.instruments.InstrumentLoadException -> error.message
            is MyInstrumentsException -> error.message
            else -> null
        } ?: READ_FAILED

        /** Reads at most [limit] bytes of [stream] (and closes it). */
        fun readLimited(stream: InputStream, limit: Int = READ_LIMIT): ByteArray = stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() < limit) {
                val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
                if (count < 0) break
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
    }
}
