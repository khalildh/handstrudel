package com.handstrudel.ui.social.instruments

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.instruments.InstrumentFileOpener
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.social.instruments.MyInstrumentsStore
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.studio.common.StudioSheet
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "My instruments"). iOS `MyInstrumentsView`.

/** The screen's texts. */
object MyInstrumentsText {
    const val TITLE = "My instruments"
    const val EMPTY_TITLE = "No instruments yet"
    const val EMPTY_DETAIL = "Save an instrument from a post, remix one, or import a .${InstrumentDocument.FILE_EXTENSION} file."
    const val DEVICE_ONLY = "On this device only"
    const val DELETE_TITLE = "Delete this instrument?"
    fun deleteButton(name: String) = "Delete $name"
    fun play(name: String) = "Play $name"
    fun more(name: String) = "More for $name"

    /** Android's own text for a failed export (iOS shows the system's error for the export). */
    const val EXPORT_FAILED = "Couldn't export this instrument."

    /** The document picker's types: the instrument type, JSON, and anything (types vary by sender). */
    val IMPORT_TYPES = arrayOf(InstrumentDocument.MIME_TYPE, "application/json", "application/octet-stream", "*/*")
}

/**
 * Saved, created, remixed and imported instruments, synced to the account. Each one can be
 * played, edited (copies you own), exported as a `.handstrudel-instrument` file or deleted.
 *
 * [onPlay] closes the screen and plays (`navigator.playInstrument`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyInstrumentsScreen(
    store: MyInstrumentsStore,
    notice: String?,
    onDismiss: () -> Unit,
    onPlay: (PlayInstrumentRequest) -> Unit,
) {
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by store.items.collectAsState()
    val syncError by store.syncError.collectAsState()
    // iOS `.refreshable`: the spinner shows only while the player's own pull runs, not for the
    // screen's opening sync or the syncs that follow a change.
    var refreshing by remember { mutableStateOf(false) }
    val deviceOnly by store.deviceOnly.collectAsState()
    var failure by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<MyInstrument?>(null) }
    var confirmDelete by remember { mutableStateOf<MyInstrument?>(null) }

    // iOS `.task { await store.sync() }`.
    LaunchedEffect(Unit) { store.sync() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
                    InstrumentFileOpener.readLimited(stream)
                }
                store.importFile(bytes)
                store.syncInBackground()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = InstrumentFileOpener.message(e)
            }
        }
    }

    StudioSheet(
        title = MyInstrumentsText.TITLE,
        onDismiss = onDismiss,
        leadingAction = "Done" to onDismiss,
        trailingAction = "Import" to { importer.launch(MyInstrumentsText.IMPORT_TYPES) },
        trailingTag = "import-instrument",
    ) {
        SocialMaterialTheme {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    refreshing = true
                    scope.launch {
                        try {
                            store.sync()
                        } finally {
                            refreshing = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                    notice?.let {
                        item(key = "notice") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
                                    .semantics(mergeDescendants = true) {}.testTag("my-instruments-notice"),
                            ) {
                                Icon(Icons.Filled.CheckCircle, null, tint = p.muted, modifier = Modifier.size(18.dp))
                                Text(it, color = p.muted, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
                            }
                            HorizontalDivider(color = p.border)
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "empty") {
                            Column(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp)
                                    .semantics(mergeDescendants = true) {}.testTag("my-instruments-empty"),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(MyInstrumentsText.EMPTY_TITLE, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text(MyInstrumentsText.EMPTY_DETAIL, color = p.muted, fontSize = 15.sp)
                            }
                        }
                    }
                    items(items, key = { it.id }) { item ->
                        InstrumentRow(
                            item = item,
                            showsDeviceOnly = store.accountId != null && item.id in deviceOnly,
                            onPlay = { onPlay(PlayInstrumentRequest(item.document, item.sourceVideoId, null)) },
                            onEdit = { editing = item },
                            onExport = {
                                try {
                                    InstrumentExport.share(context, item.document)
                                } catch (e: Exception) {
                                    failure = MyInstrumentsText.EXPORT_FAILED
                                }
                            },
                            onDelete = { confirmDelete = item },
                        )
                        HorizontalDivider(color = p.border)
                    }
                    failure?.let {
                        item(key = "failure") {
                            Text(it, color = p.recording, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp).testTag("my-instruments-error"))
                        }
                    }
                    syncError?.let {
                        item(key = "sync-error") {
                            Text(it, color = p.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp))
                        }
                    }
                }
            }

            confirmDelete?.let { item ->
                AlertDialog(
                    onDismissRequest = { confirmDelete = null },
                    title = { Text(MyInstrumentsText.DELETE_TITLE) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmDelete = null
                            store.delete(item.id)
                            store.syncInBackground()
                        }) { Text(MyInstrumentsText.deleteButton(item.name), color = p.recording) }
                    },
                    dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
                )
            }
        }
    }

    editing?.let { item ->
        InstrumentEditor(
            store = store, itemId = item.id, title = "Edit instrument", onDismiss = { editing = null },
            onPlay = { request -> editing = null; onPlay(request) },
        )
    }
}

@Composable
private fun InstrumentRow(
    item: MyInstrument,
    showsDeviceOnly: Boolean,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val p = LocalStudioPalette.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).semantics(mergeDescendants = true) {}.testTag("my-instrument"),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.name, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (item.document.isAIGenerated) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.AutoAwesome, null, tint = p.accent,
                        modifier = Modifier.size(16.dp).semantics { contentDescription = "Made with AI" },
                    )
                }
            }
            Text(item.origin, color = p.muted, fontSize = 12.sp)
            if (showsDeviceOnly) Text(MyInstrumentsText.DEVICE_ONLY, color = p.muted, fontSize = 11.sp)
        }
        IconButton(onClick = onPlay, modifier = Modifier.size(44.dp).testTag("play-my-instrument")) {
            Icon(Icons.Filled.PlayArrow, MyInstrumentsText.play(item.name), tint = p.accent)
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(44.dp).testTag("my-instrument-menu")) {
                Icon(Icons.Filled.MoreHoriz, MyInstrumentsText.more(item.name), tint = p.accent)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (item.isEditable) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                }
                DropdownMenuItem(
                    text = { Text("Export file") }, onClick = { menu = false; onExport() },
                    modifier = Modifier.testTag("export-my-instrument"),
                )
                DropdownMenuItem(text = { Text("Delete", color = p.recording) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}
