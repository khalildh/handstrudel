package com.handstrudel.ui.aisong

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.handstrudel.aisong.AISongCopy
import com.handstrudel.aisong.AISongException
import com.handstrudel.aisong.AISongJob
import com.handstrudel.aisong.AISongJobStatus
import com.handstrudel.aisong.AISongServices
import com.handstrudel.aisong.AISongText
import com.handstrudel.aisong.AISongVersion
import com.handstrudel.aisong.pollAISongJob
import com.handstrudel.capture.drafts.DraftExport
import com.handstrudel.ui.studio.common.PickerCategoryChip
import com.handstrudel.ui.studio.common.StudioActionButton
import com.handstrudel.ui.studio.common.StudioSheet
import com.handstrudel.ui.theme.IosBorderedButton
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** The job screen (2.10 waiting, 2.11 result or failure), as a sheet of its own (from the library). */
@Composable
internal fun AISongJobSheet(jobId: UUID, onDismiss: () -> Unit) {
    StudioSheet(title = AISongText.FEATURE, onDismiss = onDismiss, trailingTag = "ai-song-done") {
        AISongJobContent(jobId, onClose = onDismiss)
    }
}

/** The job screen's content: loads the job, polls it while it is being made. */
@Composable
internal fun AISongJobContent(jobId: UUID, onClose: () -> Unit) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val account = center.accountId.collectAsState().value ?: return
    val status by center.status.collectAsState()
    var job by remember { mutableStateOf<AISongJob?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var gone by remember { mutableStateOf(false) }
    var cantCheck by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(jobId, reload) {
        loadFailed = false
        val first = try {
            center.service.get(account, jobId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AISongException) {
            if (e.code == "NOT_FOUND") gone = true else loadFailed = true
            null
        }
        job = first ?: job
        if (first != null && first.status.isActive) {
            val last = pollAISongJob(center.service, account, jobId, status?.pollSeconds ?: 5) { update, failing ->
                if (update != null) job = update
                cantCheck = failing
            }
            if (last == null && job?.status?.isActive == true) gone = true
            center.refreshInBackground()
        }
    }

    val current = job
    when {
        gone -> AISongPage { AnnouncedText(AISongText.messageFor("NOT_FOUND")!!) }
        current == null && loadFailed -> AISongPage {
            AnnouncedText(AISongText.LIBRARY_LOAD_FAILED.replace("Pull to try again.", "Try again."))
            TextButton(onClick = { reload++ }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Try again") }
        }
        current == null -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = LocalStudioPalette.current.accent)
        }
        current.status.isActive || current.status == AISongJobStatus.AWAITING_UPLOAD -> WaitingContent(current, cantCheck, onClose)
        current.status == AISongJobStatus.READY -> ResultContent(current, onClose, onChanged = { job = it })
        else -> FailedContent(current, onClose)
    }
}

@Composable
private fun WaitingContent(job: AISongJob, cantCheck: Boolean, onClose: () -> Unit) {
    val holder = AISongServices.current ?: return
    val status by holder.center.status.collectAsState()
    val copy = status?.copy ?: AISongCopy()
    val context = LocalContext.current
    val palette = LocalStudioPalette.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(job.id) { while (true) { delay(15_000); now = System.currentTimeMillis() } }
    val long = job.createdAt?.let { now - it.toEpochMilli() > 5 * 60_000 } == true
    val pushes = com.handstrudel.push.PushConfig.isConfigured &&
        androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    AISongPage(tag = "ai-song-waiting") {
        AISongPageTitle(AISongText.WAITING_TITLE)
        LinearProgressIndicator(
            Modifier.fillMaxWidth().semantics { contentDescription = AISongText.WAITING_TITLE },
            color = palette.accent,
        )
        SecondaryText("${AISongText.styleName(job)} · ${AISongText.vocalsName(job)}")
        AnnouncedText(if (long) AISongText.WAITING_LONG else copy.waitingNote)
        BodyText(if (pushes) AISongText.WAITING_PUSH else AISongText.WAITING_NO_PUSH)
        if (cantCheck) AnnouncedText(AISongText.WAITING_CANT_CHECK)
        StudioActionButton(Modifier.testTag("ai-song-waiting-done"), onClick = onClose) { ActionLabel(AISongText.DONE) }
    }
}

@Composable
private fun FailedContent(job: AISongJob, onClose: () -> Unit) {
    val holder = AISongServices.current ?: return
    val status by holder.center.status.collectAsState()
    @Suppress("UNUSED_VARIABLE") val storeRead = holder.services.store.state.collectAsState().value // recompose on purchases
    val scope = rememberCoroutineScope()
    val palette = LocalStudioPalette.current
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    AISongPage(tag = "ai-song-failed") {
        AISongPageTitle(AISongText.FAILED_TITLE)
        AnnouncedText(AISongText.failureText(job.failure, job.isFake))
        val current = status
        if (current != null && current.available) AllowanceOrFreeLine(current, hasPlus = holder.services.store.hasPlusFeatures)
        message?.let { AnnouncedText(it, error = true) }
        TextButton(onClick = { confirm = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-remove")) {
            Text(AISongText.REMOVE, color = palette.recording, fontSize = 17.sp)
        }
    }
    if (confirm) {
        AISongConfirm(AISongText.REMOVE_TITLE, null, AISongText.REMOVE, "ai-song-remove-confirm", onConfirm = {
            scope.launch {
                message = deleteJob(job)
                if (message == null) onClose()
            }
        }, onDismiss = { confirm = false })
    }
}

/** `delete`, then refresh `status` and the library. Returns the error copy, or null. */
private suspend fun deleteJob(job: AISongJob): String? {
    val holder = AISongServices.current ?: return AISongText.GENERIC
    val account = holder.center.accountId.value ?: return AISongText.GENERIC
    return try {
        holder.center.service.delete(account, job.id)
        holder.center.refreshInBackground()
        AISongLibraryEvents.changed()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: AISongException) {
        AISongText.messageFor(e.code, e.serverMessage)
    }
}

/** The library listens to this to reload after a delete or report. */
internal object AISongLibraryEvents {
    val version = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun changed() { version.value += 1 }
}

@Composable
private fun ResultContent(job: AISongJob, onClose: () -> Unit, onChanged: (AISongJob) -> Unit) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val status by center.status.collectAsState()
    val copy = status?.copy ?: AISongCopy()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalStudioPalette.current
    val draftTitle = remember(job.source?.id) {
        job.source?.id?.let { id -> (holder.services.capture as? com.handstrudel.capture.CaptureControllerImpl)?.drafts?.draft(id)?.displayTitle }
    }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // One player, one version at a time (2.11); paused when the screen closes.
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    var playing by remember { mutableStateOf<Int?>(null) }
    var position by remember { mutableStateOf(0.0) }
    var length by remember { mutableStateOf<Double?>(null) }
    val loading = remember { mutableStateMapOf<Int, Boolean>() }
    // The embed players (Suno versions) take part in "one version at a time" too (15.11).
    val embeds = remember { EmbedPlayers() }
    // `playing` follows what the player will do, not only what it is doing: a transient focus
    // loss (a call) suspends playback but keeps playWhenReady, and the player resumes by itself,
    // so the button keeps offering Pause; anything that stops it for good clears it.
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) playing = null // paused, or focus lost for good, or headphones out
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) playing = null
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playing = null
                message = AISongText.DOWNLOAD_FAILED
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    // Nothing plays with the app in the background: there is no notification or control for it.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing) {
        while (playing != null) {
            position = player.currentPosition / 1000.0
            length = player.duration.takeIf { it > 0 }?.let { it / 1000.0 }
            delay(250)
        }
    }

    // The downloaded file's path survives the activity being recreated while the picker is up.
    var pendingSave by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = pendingSave?.let(::File)?.takeIf { it.isFile }
        pendingSave = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        val resolver = context.applicationContext.contentResolver
        // The picker has already made the document: never leave it empty in the player's folder.
        if (source == null) {
            runCatching { android.provider.DocumentsContract.deleteDocument(resolver, uri) }
            showToast(context, AISongText.SAVE_FAILED)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val copied = runCatching {
                    resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out) } }
                }.isSuccess
                if (!copied) runCatching { android.provider.DocumentsContract.deleteDocument(resolver, uri) }
                copied
            }
            showToast(context, if (ok) AISongText.SAVED else AISongText.SAVE_FAILED)
        }
    }

    /** Fresh URLs from `get`, then the version downloaded to the exports cache (2.11). */
    suspend fun fetch(version: AISongVersion): File? {
        val account = center.accountId.value ?: return null
        loading[version.n] = true
        try {
            val fresh = center.service.get(account, job.id)
            onChanged(fresh)
            val url = fresh.versions.firstOrNull { it.n == version.n }?.url ?: return null
            val file = File(DraftExport.exportsDir(context), AISongText.fileName(fresh, version, copy))
            center.service.download(url, file)
            return file
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            loading[version.n] = false
        }
    }

    fun act(version: AISongVersion, action: (File) -> Unit) {
        if (loading[version.n] == true) return
        message = null
        scope.launch {
            val file = fetch(version)
            if (file == null) message = AISongText.DOWNLOAD_FAILED else action(file)
        }
    }

    AISongPage(tag = "ai-song-result") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AISongPageTitle(AISongText.RESULT_TITLE, Modifier.weight(1f))
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp).testTag("ai-song-menu")) {
                    Icon(Icons.Filled.MoreVert, AISongText.MORE, tint = palette.accent)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(AISongText.REPORT) }, onClick = { menu = false; report = true },
                        modifier = Modifier.testTag("ai-song-report"))
                    DropdownMenuItem(text = { Text(AISongText.DELETE, color = palette.recording) }, onClick = { menu = false; confirmDelete = true },
                        modifier = Modifier.testTag("ai-song-delete"))
                }
            }
        }
        val label = AISongText.label(job, copy)
        Text(label, color = palette.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("ai-song-label").clearAndSetSemantics { contentDescription = label.replace(" · ", ", ") })
        SecondaryText("${AISongText.styleName(job)} · ${AISongText.vocalsName(job)}")
        SecondaryText(AISongText.inspiredBy(draftTitle))
        message?.let { AnnouncedText(it, error = true) }

        job.versions.forEach { version ->
            AISongCard(Modifier.testTag("ai-song-version-${version.n}")) {
                Text(AISongText.versionTitle(version.n), color = palette.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(label, color = palette.muted, fontSize = 13.sp,
                    modifier = Modifier.testTag("ai-song-version-${version.n}-label").clearAndSetSemantics { contentDescription = label.replace(" · ", ", ") })
                AISongText.duration(version.seconds)?.let { SecondaryText(it) }
                if (version.reported) {
                    SecondaryText(AISongText.REPORTED_VERSION)
                } else if (version.isUnavailable) {
                    SecondaryText(AISongText.VERSION_UNAVAILABLE, Modifier.testTag("ai-song-version-${version.n}-unavailable"))
                } else if (version.playsInEmbed) {
                    // Suno's player inside the app (4.5, 15.10): no file, so no Save, and Share
                    // sends the song's public page.
                    EmbedVersion(job, version, copy, embeds, onTouched = { player.pause(); playing = null },
                        share = status?.share == true, onShare = { text ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    })
                } else {
                    val isPlaying = playing == version.n
                    val busy = loading[version.n] == true
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val value = if (isPlaying) AISongText.progressValue(position, length ?: version.seconds) else null
                        Box(
                            Modifier.size(48.dp).clip(CircleShape).background(palette.accent)
                                .clickable(enabled = !busy, role = Role.Button) {
                                    if (isPlaying) {
                                        player.pause(); playing = null
                                    } else {
                                        act(version) { file ->
                                            embeds.pauseOthers()
                                            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                                            player.prepare()
                                            player.play()
                                            playing = version.n
                                        }
                                    }
                                }
                                .testTag("ai-song-version-${version.n}-play")
                                .semantics {
                                    contentDescription = "${if (isPlaying) "Pause" else "Play"} version ${version.n}"
                                    if (value != null) stateDescription = value
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = palette.onAccent)
                            else Icon(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, tint = palette.onAccent)
                        }
                        Column(Modifier.weight(1f)) {
                            if (busy) SecondaryText(AISongText.LOADING)
                            val total = length ?: version.seconds
                            val fraction = if (isPlaying && total != null && total > 0) (position / total).toFloat().coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics { }, color = palette.accent)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (status?.save == true) IosBorderedButton(
                            onClick = {
                                act(version) { file ->
                                    pendingSave = file.absolutePath
                                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                        .setType(version.contentType).putExtra(Intent.EXTRA_TITLE, file.name)
                                    runCatching { saveLauncher.launch(intent) }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-version-${version.n}-save")
                                .semantics { contentDescription = "Save version ${version.n}" },
                        ) { ink -> Text(AISongText.SAVE, color = ink, fontSize = 17.sp) }
                        if (status?.share == true) IosBorderedButton(
                            onClick = {
                                act(version) { file ->
                                    runCatching { DraftExport.sweep(context) }
                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = version.contentType
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_TEXT, AISongText.shareText(job, copy))
                                        clipData = ClipData.newRawUri(null, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-version-${version.n}-share")
                                .semantics { contentDescription = "Share version ${version.n}" },
                        ) { ink -> Text(AISongText.SHARE, color = ink, fontSize = 17.sp) }
                    }
                }
            }
        }
        SecondaryText(copy.rightsNote)
    }

    if (confirmDelete) {
        AISongConfirm(AISongText.DELETE_TITLE, AISongText.DELETE_MESSAGE, AISongText.DELETE, "ai-song-delete-confirm", onConfirm = {
            scope.launch {
                player.pause()
                message = deleteJob(job)
                if (message == null) onClose()
            }
        }, onDismiss = { confirmDelete = false })
    }
    if (report) {
        AISongReportSheet(job, onDismiss = { report = false }, onSent = {
            report = false
            showToast(context, AISongText.REPORT_THANKS)
            scope.launch {
                val account = center.accountId.value ?: return@launch
                runCatching { center.service.get(account, job.id) }.getOrNull()?.let(onChanged)
                AISongLibraryEvents.changed()
            }
        })
    }
}

/**
 * An embed version's card body (4.5, 15.10): Suno's cover art, title and style shown natively,
 * Suno's player, the "Plays from Suno" note where Save would be, and Share with the song's page.
 */
@Composable
private fun EmbedVersion(
    job: AISongJob,
    version: AISongVersion,
    copy: AISongCopy,
    embeds: EmbedPlayers,
    onTouched: () -> Unit,
    share: Boolean,
    onShare: (String) -> Unit,
) {
    val palette = LocalStudioPalette.current
    val embedUrl = version.embedUrl ?: return
    if (version.coverImageUrl != null || version.title != null || version.style != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            version.coverImageUrl?.let { cover ->
                coil3.compose.AsyncImage(
                    model = cover, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .background(palette.accent.copy(alpha = 0.10f)).testTag("ai-song-version-${version.n}-cover"),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                version.title?.let {
                    Text(it, color = palette.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ai-song-version-${version.n}-title"))
                }
                version.style?.let {
                    Text(it, color = palette.muted, fontSize = 13.sp, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ai-song-version-${version.n}-style"))
                }
            }
        }
    }
    SunoEmbedPlayer(embedUrl, version.n, embeds, onTouched)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SecondaryText(AISongText.PLAYS_FROM_SUNO, Modifier.weight(1f).testTag("ai-song-version-${version.n}-plays-from-suno"))
        val songUrl = version.songUrl
        if (share && songUrl != null) IosBorderedButton(
            onClick = { onShare(AISongText.embedShareText(job, copy, songUrl)) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-version-${version.n}-share")
                .semantics { contentDescription = "Share version ${version.n}" },
        ) { ink -> Text(AISongText.SHARE, color = ink, fontSize = 17.sp) }
    }
}

/** "Report a problem" (2.14). */
@Composable
private fun AISongReportSheet(job: AISongJob, onDismiss: () -> Unit, onSent: () -> Unit) {
    val holder = AISongServices.current ?: return
    val scope = rememberCoroutineScope()
    val palette = LocalStudioPalette.current
    var version by remember { mutableStateOf(job.versions.firstOrNull()?.n ?: 1) }
    var reason by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    StudioSheet(title = AISongText.REPORT, onDismiss = onDismiss, leadingAction = AISongText.CANCEL to onDismiss, trailingAction = null) {
        AISongPage(tag = "ai-song-report-sheet") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                job.versions.forEach { v ->
                    PickerCategoryChip(AISongText.versionTitle(v.n), version == v.n,
                        Modifier.semantics { selected = version == v.n; role = Role.RadioButton }) { version = v.n }
                }
            }
            AISongText.REPORT_REASONS.forEach { (value, text) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { reason = value }
                        .testTag("ai-song-report-$value"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = reason == value, onClick = null)
                    BodyText(text, Modifier.weight(1f))
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(AISongText.REPORT_NOTE_LIMIT) },
                label = { Text("Note (optional)") },
                keyboardOptions = KeyboardOptions.Default,
                modifier = Modifier.fillMaxWidth().testTag("ai-song-report-note"),
            )
            message?.let { AnnouncedText(it, error = true) }
            StudioActionButton(Modifier.testTag("ai-song-report-send"), enabled = reason != null && !sending, onClick = {
                val chosen = reason ?: return@StudioActionButton
                val account = holder.center.accountId.value ?: return@StudioActionButton
                sending = true
                scope.launch {
                    try {
                        holder.center.service.report(account, job.id, version, chosen, note.trim().ifEmpty { null })
                        onSent()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AISongException) {
                        message = AISongText.messageFor(e.code, e.serverMessage)
                    } finally {
                        sending = false
                    }
                }
            }) { ActionLabel(AISongText.REPORT_SEND) }
            Text("", color = palette.muted)
        }
    }
}
