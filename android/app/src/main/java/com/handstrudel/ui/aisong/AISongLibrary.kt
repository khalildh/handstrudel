package com.handstrudel.ui.aisong

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.handstrudel.aisong.AISongCopy
import com.handstrudel.aisong.AISongException
import com.handstrudel.aisong.AISongJob
import com.handstrudel.aisong.AISongServices
import com.handstrudel.aisong.AISongText
import com.handstrudel.aisong.pollAISongJob
import com.handstrudel.capture.CaptureControllerImpl
import com.handstrudel.ui.social.EmptyCard
import com.handstrudel.ui.social.SocialRefreshBox
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.theme.GroupedCell
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** The AI songs library (2.12): a full-screen page titled "AI songs" with Done. */
@Composable
internal fun AISongLibraryScreen(onDismiss: () -> Unit) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val account = center.accountId.collectAsState().value
    val status by center.status.collectAsState()
    val changes by AISongLibraryEvents.version.collectAsState()
    val palette = LocalStudioPalette.current
    val scope = rememberCoroutineScope()
    val jobs = remember { mutableStateListOf<AISongJob>() }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<UUID?>(null) }
    var privacy by remember { mutableStateOf(false) }
    val drafts = (holder.services.capture as? CaptureControllerImpl)?.drafts

    suspend fun load() {
        val id = account ?: run { failed = true; loading = false; return }
        try {
            val page = center.service.list(id, before = null)
            jobs.clear()
            jobs.addAll(page.jobs)
            next = page.next
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: AISongException) {
            failed = true
        } finally {
            loading = false
        }
    }

    suspend fun loadMore() {
        val id = account ?: return
        val cursor = next ?: return
        if (loadingMore) return
        loadingMore = true
        try {
            val page = center.service.list(id, before = cursor)
            val known = jobs.map { it.id }.toSet()
            jobs.addAll(page.jobs.filter { it.id !in known })
            next = page.next
        } catch (e: CancellationException) {
            throw e
        } catch (_: AISongException) {
        } finally {
            loadingMore = false
        }
    }

    LaunchedEffect(account, changes) { load() }

    // Coming back to the foreground refreshes the list (2.10).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var paused = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) paused = true
            if (event == Lifecycle.Event.ON_START && paused) {
                paused = false
                scope.launch { load() }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // While the library is open, poll the active row (2.12, 2.10).
    val active = jobs.firstOrNull { it.status.isActive }?.id
    LaunchedEffect(active, account) {
        val id = account ?: return@LaunchedEffect
        val jobId = active ?: return@LaunchedEffect
        val last = pollAISongJob(center.service, id, jobId, status?.pollSeconds ?: 5) { update, _ ->
            if (update != null) {
                val index = jobs.indexOfFirst { it.id == update.id }
                if (index >= 0) jobs[index] = update
            }
        }
        // Null only on NOT_FOUND (deleted elsewhere or removed): 2.15 removes it from the list.
        if (last == null) jobs.removeAll { it.id == jobId }
        center.refreshInBackground()
    }

    SocialScreen(title = AISongText.FEATURE, onDismiss = onDismiss) {
        SocialRefreshBox(onRefresh = { load(); center.refresh() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().testTag("ai-song-library"), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                val current = status
                if (current != null && current.available) {
                    current.allowance?.let { allowance ->
                        item {
                            Text(AISongText.allowanceLine(allowance), color = palette.muted, fontSize = 15.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp).testTag("ai-song-allowance"))
                        }
                    }
                }
                when {
                    loading -> item {
                        Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = palette.accent)
                        }
                    }
                    failed && jobs.isEmpty() -> item {
                        Box(Modifier.padding(20.dp)) { AnnouncedText(AISongText.LIBRARY_LOAD_FAILED, Modifier.testTag("ai-song-library-failed")) }
                    }
                    jobs.isEmpty() -> item {
                        Box(Modifier.padding(20.dp).testTag("ai-song-library-empty")) {
                            EmptyCard(AISongText.LIBRARY_EMPTY, if (current?.available == true) AISongText.LIBRARY_EMPTY_HINT else "")
                        }
                    }
                    else -> itemsIndexed(jobs, key = { _, job -> job.id }) { index, job ->
                        if (index == jobs.lastIndex && next != null) LaunchedEffect(next) { loadMore() }
                        LibraryRow(job, index, jobs.size, draftTitle = job.source?.id?.let { drafts?.draft(it)?.displayTitle },
                            copy = current?.copy ?: AISongCopy()) { opened = job.id }
                    }
                }
                if (loadingMore) item {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = palette.accent)
                    }
                }
                item {
                    TextButton(onClick = { privacy = true }, modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp).heightIn(min = 48.dp).testTag("ai-song-privacy")) {
                        Text(AISongText.PRIVACY, color = palette.accent, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    opened?.let { id ->
        AISongJobSheet(id, onDismiss = {
            opened = null
            scope.launch { load() }
        })
    }
    if (privacy) AISongPrivacyScreen(onDismiss = { privacy = false })
}

@Composable
private fun LibraryRow(job: AISongJob, index: Int, count: Int, draftTitle: String?, copy: AISongCopy, onOpen: () -> Unit) {
    val palette = LocalStudioPalette.current
    GroupedCell(index, count, Modifier.clickable(onClick = onOpen).testTag("ai-song-library-row-${job.id.toString().lowercase()}")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Suno's cover art for an embed song (4.5); decorative, the row's text names it.
            job.coverImageUrl?.let { cover ->
                coil3.compose.AsyncImage(
                    model = cover, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.padding(end = 12.dp).size(44.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                        .background(palette.accent.copy(alpha = 0.10f))
                        .testTag("ai-song-library-row-${job.id.toString().lowercase()}-cover"),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(AISongText.libraryRowTitle(job, draftTitle), color = palette.ink, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(AISongText.libraryRowSubtitle(job, copy), color = palette.muted, fontSize = 13.sp,
                    modifier = Modifier.testTag("ai-song-library-row-${job.id.toString().lowercase()}-label"))
            }
            Text(AISongText.shortDate(job.createdAt), color = palette.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** "AI songs and privacy" (2.13): the consent text, read-only, and Withdraw permission. */
@Composable
internal fun AISongPrivacyScreen(onDismiss: () -> Unit) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val status by center.status.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalStudioPalette.current
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val consent = status?.consent
    SocialScreen(title = AISongText.PRIVACY_TITLE, onDismiss = onDismiss) {
        AISongPage(tag = "ai-song-privacy-page") {
            if (consent == null) {
                SecondaryText(AISongText.STATUS_FAILED)
            } else {
                Text(consent.title, color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                consent.body.forEach { BodyText(it) }
                consent.links.filter { it.isOpenable }.forEach { link -> AISongBrowserLink(link.label) { openHttps(context, link.url) } }
                if (consent.accepted) {
                    SecondaryText(AISongText.agreedOn(consent.acceptedAt))
                    message?.let { AnnouncedText(it, error = true) }
                    TextButton(onClick = { confirm = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-withdraw")) {
                        Text(AISongText.WITHDRAW, color = palette.recording, fontSize = 17.sp)
                    }
                }
            }
        }
    }
    if (confirm) {
        AISongConfirm(AISongText.WITHDRAW_TITLE, AISongText.WITHDRAW_MESSAGE, AISongText.WITHDRAW, "ai-song-withdraw-confirm", onConfirm = {
            scope.launch {
                try {
                    center.service.withdrawConsent()
                    center.refresh()
                    onDismiss()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: AISongException) {
                    message = AISongText.GENERIC
                }
            }
        }, onDismiss = { confirm = false })
    }
}

/**
 * The root host (2.3 item 3): the library sheet, the link's alert, and the refresh triggers of
 * 2.2 (foreground return). Nothing when the holder does not exist.
 */
@Composable
fun AISongRootHost() {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> { stopped = true; center.isForeground = false }
                Lifecycle.Event.ON_START -> if (stopped) { stopped = false; center.foregroundReturned() } else center.isForeground = true
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // The flag lives in the holder, so a request made before the host was composed (a push that
    // launched the app) still opens, and a host composed again does not reopen a closed library.
    val libraryOpen by center.libraryOpen.collectAsState()
    if (libraryOpen) AISongLibraryScreen(onDismiss = { center.libraryClosed() })
    val alert by center.alert.collectAsState()
    alert?.let { AISongAlert(it, title = AISongText.FEATURE) { center.dismissAlert() } }
}
