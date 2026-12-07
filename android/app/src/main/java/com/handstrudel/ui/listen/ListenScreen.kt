package com.handstrudel.ui.listen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.handstrudel.app.LocalAppServices
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.listen.ListenCloseSignals
import com.handstrudel.social.listen.ListenController
import com.handstrudel.social.listen.ListenListModel
import com.handstrudel.social.listen.ListenMode
import com.handstrudel.social.listen.ListenPlayback
import com.handstrudel.social.listen.ListenRoute
import com.handstrudel.social.listen.ListenSource
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.social.model.PublicCreator
import com.handstrudel.ui.nav.DefaultAppNavigator
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.SocialRefreshBox
import com.handstrudel.ui.social.SocialToast
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.social.auth.SignInSheet
import com.handstrudel.ui.social.feed.CreatorVideoSheet
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Max content width on tablets and unfolded foldables (spec 3.6 "Layout"). */
internal val ListenMaxWidth = 640.dp

/** Things inside Listen that need a sheet or dialog of their own. */
internal class ListenActions(
    val like: (ListenTrack) -> Unit,
    val viewPost: (ListenTrack) -> Unit,
    val report: (ListenTrack) -> Unit,
    val block: (ListenTrack) -> Unit,
    val openCreator: (ListenTrack) -> Unit,
)

/**
 * The Listen surface (spec 3.1, 3.6): a full-screen dialog with the mode lists or a creator's
 * tracks, the docked mini player and, on demand, the full player. Report, block, sign-in and
 * "View post" are hosted here so they show above it. It closes itself when the app routes
 * elsewhere (a root sheet, a destination change, the engine starting).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ListenScreen(onStart: ((PerformanceStart) -> Unit)?) {
    val social = rememberSocial() ?: return
    val auth = social.auth
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val services = LocalAppServices.current
    val navigator = LocalAppNavigator.current

    val stack by ListenController.stack.collectAsState()
    val queue by ListenController.queue.collectAsState()
    val off by ListenController.off.collectAsState()
    val userId by auth.userId.collectAsState()
    val route = stack.lastOrNull() ?: ListenRoute.Home

    // ---- Close rules (spec 3.6) -------------------------------------------------------------
    // Leaving the host's composition also closes Listen (ListenSlots.Host).
    val sheet = (navigator as? DefaultAppNavigator)?.sheet?.collectAsState()?.value
    val rootError = (navigator as? DefaultAppNavigator)?.error?.collectAsState()?.value
    val destination by navigator.destination.collectAsState()
    val running by services.engine.isRunning.collectAsState()
    val signals = ListenCloseSignals(sheet, destination, running, rootError)
    var baseline by remember { mutableStateOf(signals) }
    LaunchedEffect(signals) {
        if (ListenController.shouldClose(baseline, signals)) ListenController.close() else baseline = signals
    }

    // ---- Lifecycle: pause on ON_STOP, never resume ---------------------------------------------
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) ListenController.dispatch { it.background() }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // ---- Position (250 ms, like AISongJobScreen) ------------------------------------------------
    var position by remember { mutableStateOf(0.0 to (null as Double?)) }
    LaunchedEffect(Unit) {
        while (true) {
            position = ListenController.position()
            delay(250)
        }
    }

    var showPlayer by remember { mutableStateOf(false) }
    var showSignIn by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf<ListenTrack?>(null) }
    var blocking by remember { mutableStateOf<ListenTrack?>(null) }
    var post by remember { mutableStateOf<com.handstrudel.social.model.Video?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    val pendingLikes = remember { mutableSetOf<UUID>() }

    fun show(message: String) {
        toast = message
        scope.launch { delay(2_500); if (toast == message) toast = null }
    }

    fun requireSignIn(action: (UUID) -> Unit) {
        val uid = auth.userId.value
        if (uid == null || auth.needsProfileSetup) { showSignIn = true; return }
        action(uid)
    }

    val actions = ListenActions(
        like = { track ->
            requireSignIn { uid ->
                if (!pendingLikes.add(track.id)) return@requireSignIn
                val liked = !track.likedByMe
                val count = maxOf(0, track.likeCount + if (liked) 1 else -1)
                ListenController.applyLike(track.id, liked, count) // optimistic
                scope.launch {
                    try {
                        social.feed.setLiked(liked, track.id, uid)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ListenController.applyLike(track.id, track.likedByMe, track.likeCount)
                        show("Couldn't do that — ${e.message ?: "try again."}")
                    } finally { pendingLikes.remove(track.id) }
                }
            }
        },
        viewPost = { track ->
            ListenController.dispatch { it.setPlaying(false) }
            scope.launch {
                try {
                    val video = social.feed.video(track.id)
                    if (video == null) ListenController.trackGone(track.id) else { showPlayer = false; post = video }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    show("Couldn't open this post.")
                }
            }
        },
        report = { track -> requireSignIn { reporting = track } },
        block = { track -> requireSignIn { blocking = track } },
        openCreator = { track ->
            showPlayer = false
            ListenController.push(ListenRoute.Creator(track.userId, track.username))
        },
    )

    Dialog(
        onDismissRequest = { ListenController.back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SocialMaterialTheme {
            Column(
                Modifier.fillMaxSize().background(p.background)
                    .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)
                    .semantics { testTagsAsResourceId = true },
            ) {
                // Title bar: back (pushed screens), title, Close.
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(72.dp)) {
                        if (stack.size > 1) {
                            IconButton(onClick = { ListenController.back() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = p.accent)
                            }
                        }
                    }
                    val title = when (val r = route) {
                        is ListenRoute.Creator -> r.username?.let { "@$it" } ?: ListenStrings.TITLE
                        ListenRoute.Home -> ListenStrings.TITLE
                    }
                    Text(title, color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).semantics { heading() })
                    TextButton(onClick = { ListenController.close() }, modifier = Modifier.width(72.dp).testTag(ListenTags.CLOSE)) {
                        Text(ListenStrings.CLOSE, color = p.accent, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.widthIn(max = ListenMaxWidth).fillMaxSize()) {
                        if (off) {
                            OffState()
                        } else {
                            when (val r = route) {
                                ListenRoute.Home -> HomeLists(context, queue.current?.id, queue.failedIds, userId, onSignIn = { showSignIn = true })
                                is ListenRoute.Creator -> CreatorTracks(
                                    r.id, r.username, queue.current?.id, queue.failedIds, userId,
                                    onSignIn = { showSignIn = true }, openSettings = { showSettings = true },
                                )
                            }
                        }
                    }
                    SocialToast(toast, topPadding = 4)
                }
                if (!off) {
                    queue.error?.let { message ->
                        Row(
                            Modifier.widthIn(max = ListenMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally)
                                .padding(horizontal = 16.dp, vertical = 6.dp).testTag(ListenTags.ERROR),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(message, color = p.ink, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { ListenController.dispatch { it.setPlaying(true) } }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(ListenStrings.TRY_AGAIN, color = p.accent)
                            }
                        }
                    }
                    queue.current?.let { track ->
                        MiniPlayer(
                            track = track, playing = queue.playing, waiting = queue.waitingAtEnd, progress = position,
                            onOpen = { showPlayer = true },
                            onToggle = { ListenController.dispatch { it.toggle() } },
                            onNext = { ListenController.dispatch { it.next() } },
                            modifier = Modifier.widthIn(max = ListenMaxWidth).fillMaxWidth().align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }
        }

        // Hosted inside Listen so each shows above it.
        val current = queue.current
        if (showPlayer && current != null && !off) {
            ListenPlayerSheet(
                track = current, playing = queue.playing, waiting = queue.waitingAtEnd, position = position, canGoBack = (queue.index ?: 0) > 0,
                failed = current.id in queue.failedIds, actions = actions,
                onDismiss = { showPlayer = false },
            )
        }
        post?.let { video ->
            CreatorVideoSheet(
                video, onDismiss = { post = null },
                onStart = onStart?.let { start -> { s: PerformanceStart -> post = null; ListenController.close(); start(s) } },
            )
        }
        if (showSignIn) SignInSheet(onDismiss = { showSignIn = false }, reason = "Sign in to save performances and join the community.")
        if (showSettings) ListenSettingsScreen(onDismiss = { showSettings = false })
        SocialMaterialTheme {
            reporting?.let { track ->
                AlertDialog(onDismissRequest = { reporting = null }, title = { Text("Report this post") },
                    text = {
                        Column {
                            Text("Reports are anonymous. Posts with several reports are hidden while we review them.")
                            com.handstrudel.social.model.ReportReason.entries.forEach { reason ->
                                TextButton(onClick = {
                                    reporting = null
                                    requireSignIn { uid ->
                                        scope.launch {
                                            try {
                                                social.feed.report(track.id, reason, uid)
                                                ListenController.removeTrack(track.id)
                                                show("Thanks — we'll review it within 24 hours")
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                show("Couldn't do that — ${e.message ?: "try again."}")
                                            }
                                        }
                                    }
                                }, modifier = Modifier.fillMaxWidth().testTag("report-${reason.name.lowercase()}")) { Text(reason.raw) }
                            }
                        }
                    },
                    confirmButton = {}, dismissButton = { TextButton(onClick = { reporting = null }) { Text("Cancel") } })
            }
            blocking?.let { track ->
                AlertDialog(onDismissRequest = { blocking = null }, title = { Text("Block ${track.handle}?") },
                    text = { Text("You won't see each other's posts.") },
                    confirmButton = {
                        TextButton(onClick = {
                            blocking = null
                            requireSignIn { uid ->
                                scope.launch {
                                    try {
                                        social.feed.block(track.userId, uid)
                                        ListenController.removeCreator(track.userId)
                                        show("Blocked ${track.handle}")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        show("Couldn't do that — ${e.message ?: "try again."}")
                                    }
                                }
                            }
                        }) { Text("Block", color = p.recording) }
                    },
                    dismissButton = { TextButton(onClick = { blocking = null }) { Text("Cancel") } })
            }
        }
    }
}

private const val PREFS = "listen"
private const val SEGMENT_KEY = "segment"

private fun readSegment(context: Context): ListenMode = runCatching {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SEGMENT_KEY, null)
    ListenMode.segments.firstOrNull { it.raw == raw }
}.getOrNull() ?: ListenMode.TOP

private fun writeSegment(context: Context, mode: ListenMode) {
    runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(SEGMENT_KEY, mode.raw).apply() }
}

/** Top / Latest / Following. The first open shows Top; the last segment is remembered per device. */
@Composable
private fun HomeLists(context: Context, currentId: UUID?, failedIds: Set<UUID>, viewer: UUID?, onSignIn: () -> Unit) {
    val p = LocalStudioPalette.current
    var mode by remember { mutableStateOf(readSegment(context)) }
    fun select(m: ListenMode) { mode = m; writeSegment(context, m) }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(10.dp)).background(p.surface).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ListenMode.segments.forEach { m ->
            val selected = m == mode
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (selected) p.background else Color.Transparent)
                    .clickable(role = Role.Tab) { select(m) }
                    .semantics { this.selected = selected }
                    .testTag(ListenTags.mode(m)),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.title, color = p.ink, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, fontSize = 15.sp, maxLines = 1)
            }
        }
    }
    if (mode == ListenMode.FOLLOWING && viewer == null) {
        Message(ListenStrings.SIGNED_OUT_FOLLOWING, null, ListenTags.EMPTY) {
            StudioActionButton(ListenStrings.SIGN_IN, onClick = onSignIn)
        }
        return
    }
    val source = ListenSource(mode)
    val model = remember(source) { ListenController.list(source) }
    TrackList(model, viewer, currentId, failedIds, empty = { noFollows ->
        when (mode) {
            ListenMode.TOP -> Message(ListenStrings.EMPTY_TOP_TITLE, null, ListenTags.EMPTY) {
                ProfileActionButton(ListenStrings.SEE_LATEST, onClick = { select(ListenMode.LATEST) }, modifier = Modifier.fillMaxWidth())
            }
            ListenMode.FOLLOWING -> if (noFollows) {
                Message(ListenStrings.FOLLOWING_NONE_BODY, null, ListenTags.EMPTY)
            } else {
                Message(ListenStrings.EMPTY_FOLLOWING_TITLE, null, ListenTags.EMPTY) {
                    ProfileActionButton(ListenStrings.BROWSE_TOP, onClick = { select(ListenMode.TOP) }, modifier = Modifier.fillMaxWidth())
                }
            }
            else -> Message(ListenStrings.EMPTY_TITLE, ListenStrings.EMPTY_BODY, ListenTags.EMPTY)
        }
    })
}

/** Creator mode: header with Follow, then the creator's tracks, newest first. */
@Composable
private fun CreatorTracks(
    creator: UUID, username: String?, currentId: UUID?, failedIds: Set<UUID>, viewer: UUID?,
    onSignIn: () -> Unit, openSettings: () -> Unit,
) {
    val social = rememberSocial() ?: return
    val p = LocalStudioPalette.current
    val scope = rememberCoroutineScope()
    var profile by remember(creator) { mutableStateOf<PublicCreator?>(null) }
    var following by remember(creator) { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var followError by remember { mutableStateOf(false) }
    LaunchedEffect(creator, viewer) {
        profile = runCatching { social.feed.creator(creator) }.getOrNull()
        following = viewer != null && viewer != creator && social.feed.isFollowing(creator, viewer)
    }
    val own = viewer == creator
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(profile?.avatarKey, profile?.username ?: username)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(profile?.displayName?.takeIf { it.isNotBlank() } ?: (profile?.username ?: username ?: ""), color = p.ink,
                fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            (profile?.username ?: username)?.let { Text("@$it", color = p.muted, fontSize = 14.sp, maxLines = 1) }
        }
        if (!own) {
            ProfileActionButton(
                if (following) ListenStrings.FOLLOWING_BUTTON else ListenStrings.FOLLOW, primary = !following,
                icon = if (following) Icons.Filled.Check else Icons.Filled.Add, enabled = !changing,
                onClick = {
                    val user = social.auth.userId.value
                    if (user == null || social.auth.needsProfileSetup) { onSignIn(); return@ProfileActionButton }
                    changing = true
                    followError = false
                    scope.launch {
                        try {
                            social.feed.setFollowing(!following, creator, user)
                            following = !following
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            followError = true
                        } finally { changing = false }
                    }
                },
                modifier = Modifier.testTag(ListenTags.CREATOR_FOLLOW),
            )
        }
    }
    if (followError) Text("Couldn't update your follows.", color = p.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
    val source = ListenSource(ListenMode.CREATOR, creator)
    val model = remember(source) { ListenController.list(source) }
    TrackList(model, viewer, currentId, failedIds, empty = {
        if (own) {
            Message(ListenStrings.CREATOR_EMPTY_OWN, null, ListenTags.EMPTY) {
                ProfileActionButton(ListenStrings.OPEN_SETTINGS, onClick = openSettings, modifier = Modifier.fillMaxWidth())
            }
        } else {
            Message(ListenStrings.CREATOR_EMPTY, null, ListenTags.EMPTY)
        }
    })
}

/** A list with paging, pull to refresh and its empty / error states. */
@Composable
private fun TrackList(
    model: ListenListModel,
    viewer: UUID?,
    currentId: UUID?,
    failedIds: Set<UUID>,
    empty: @Composable (confirmedNoFollows: Boolean) -> Unit,
) {
    val p = LocalStudioPalette.current
    val scope = rememberCoroutineScope()
    val tracks by model.tracks.collectAsState()
    val loading by model.loading.collectAsState()
    val loaded by model.loaded.collectAsState()
    val error by model.error.collectAsState()
    val hasMore by model.hasMore.collectAsState()
    val noFollows by model.confirmedNoFollows.collectAsState()
    LaunchedEffect(model, viewer) { if (!loaded || model.source.mode == ListenMode.FOLLOWING) model.refresh(viewer) }

    // One scroll position per list: switching Top → Latest must not open Latest scrolled down.
    val listState = remember(model) { LazyListState() }
    val nearEnd by remember(model, listState) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && last >= total - 1 - ListenPlayback.LOAD_MORE_WITHIN_ROWS
        }
    }
    LaunchedEffect(nearEnd, hasMore, tracks.size) { if (nearEnd && hasMore) model.loadMore() }

    SocialRefreshBox(onRefresh = { model.refresh(viewer) }, modifier = Modifier.fillMaxSize()) {
        when {
            tracks.isEmpty() && (!loaded || (loading && error == null)) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = p.accent)
            }
            tracks.isEmpty() && error != null -> Message(ListenStrings.ERROR_TITLE, ListenStrings.ERROR_BODY, ListenTags.ERROR) {
                ProfileActionButton(ListenStrings.TRY_AGAIN, onClick = { scope.launch { model.refresh(viewer) } }, modifier = Modifier.fillMaxWidth())
            }
            tracks.isEmpty() -> empty(noFollows)
            else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
                    TrackRow(
                        track, playing = track.id == currentId, noSound = track.id in failedIds,
                        onClick = {
                            ListenController.dispatch {
                                it.play(model.tracks.value, index, model.source, model.hasMore.value, model.nextCursor)
                            }
                        },
                    )
                }
                if (loading) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = p.accent, modifier = Modifier.size(20.dp)) } }
            }
        }
    }
}

@Composable
private fun TrackRow(track: ListenTrack, playing: Boolean, noSound: Boolean, onClick: () -> Unit) {
    val p = LocalStudioPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = track.rowLabel(playing, noSound) }
            .testTag(ListenTags.row(track.id))
            .alpha(if (noSound) 0.45f else 1f)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(track, Modifier.size(48.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(track.title, color = if (playing) p.accent else p.ink, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (noSound) "${track.handle} · ${ListenStrings.NO_SOUND}" else track.handle, color = p.muted, fontSize = 14.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        // A static indicator: no motion, so it already respects reduced motion.
        if (playing) Icon(Icons.Filled.GraphicEq, null, tint = p.accent, modifier = Modifier.size(20.dp).padding(end = 4.dp))
        track.durationLabel?.let { Text(it, color = p.muted, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp)) }
    }
}

@Composable
internal fun Thumb(track: ListenTrack, modifier: Modifier) {
    val p = LocalStudioPalette.current
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(p.surface), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Headphones, null, tint = p.muted, modifier = Modifier.size(20.dp))
        track.thumbUrl?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Avatar(key: String?, username: String?) {
    val p = LocalStudioPalette.current
    Box(Modifier.size(48.dp).clip(CircleShape).background(p.surface), contentAlignment = Alignment.Center) {
        Text(username?.firstOrNull()?.uppercase() ?: "", color = p.ink, fontWeight = FontWeight.SemiBold)
        key?.let { AsyncImage(model = SocialConfig.mediaUrl(it), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Message(title: String, body: String?, tag: String, action: (@Composable () -> Unit)? = null) {
    val p = LocalStudioPalette.current
    Box(Modifier.fillMaxSize().testTag(tag), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Headphones, null, tint = p.accent, modifier = Modifier.size(40.dp))
            Text(title, color = p.ink, fontWeight = FontWeight.Bold, fontSize = 19.sp, textAlign = TextAlign.Center)
            body?.let { Text(it, color = p.muted, fontSize = 15.sp, textAlign = TextAlign.Center) }
            action?.invoke()
        }
    }
}

/** The server said `LISTEN_OFF` (spec 3.1 "Switch turned off while open"). */
@Composable
private fun OffState() {
    Message(ListenStrings.OFF_TITLE, null, ListenTags.OFF) {
        StudioActionButton(ListenStrings.CLOSE, onClick = { ListenController.close() })
    }
    Spacer(Modifier.size(0.dp))
}
