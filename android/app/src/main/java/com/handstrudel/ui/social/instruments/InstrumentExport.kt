package com.handstrudel.ui.social.instruments

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.handstrudel.instruments.InstrumentDocument
import java.io.File

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "export").

/**
 * "Export file" in My instruments (iOS `exportFile()` and the share sheet): writes the
 * instrument as a `.handstrudel-instrument` file under `cacheDir/instrument-export/` (the
 * `instrument_exports` root of `res/xml/file_paths.xml`) and offers it with the system share
 * sheet. Throws when the file cannot be written; the caller shows the error.
 */
object InstrumentExport {
    const val DIRECTORY = "instrument-export"

    fun directory(context: Context): File = File(context.cacheDir, DIRECTORY)

    fun share(context: Context, document: InstrumentDocument) {
        val file = document.exportFile(directory(context))
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = InstrumentDocument.MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
