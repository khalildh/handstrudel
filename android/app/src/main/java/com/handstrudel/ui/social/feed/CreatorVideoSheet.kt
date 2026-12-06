package com.handstrudel.ui.social.feed

import com.handstrudel.ui.theme.StudioIcons

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.handstrudel.app.LocalAppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.model.CreatorActivity
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.Video
import com.handstrudel.social.sound.SoundPageRules
import com.handstrudel.ui.slots.GrowthSlots
import com.handstrudel.ui.slots.SharingSlots
import com.handstrudel.ui.social.FeedVideoIcon
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.social.SocialToast
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.social.comments.CommentsSheet
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.social.sound.ProSoundBadge
import com.handstrudel.ui.social.sound.SavePresetButton
import com.handstrudel.ui.social.sound.SoundPageScreen
import com.handstrudel.ui.social.sound.rememberSoundLocked
import com.handstrudel.ui.social.viewsLabel
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.launch

/**
 * iOS `CreatorVideoView`: one post (deep link `watch`, profile tiles, search
 * results, saved list) with swipe through the creator's [playlist].
 *
 * [onStart] hands a start (play this sound, play along, and in 1.0.2 learn / reply) to the
 * caller, which closes its sheet and starts it; null hides those actions. One callback instead
 * of one per action, so new actions need no change in the callers. [allowsPlayAlong] = false
 * is for callers that never offered "Play along" (the activity inbox, a challenge link).
 * [challenged]: opened from a "Challenge a friend" link (the card shows on that post only, not
 * on the others reached by swiping through [playlist]).
 */
@Composable
fun CreatorVideoSheet(
    video: Video,
    onDismiss: () -> Unit,
    onStart: ((PerformanceStart) -> Unit)? = null,
    allowsPlayAlong: Boolean = true,
    challenged: Boolean = false,
    allowsSharing: Boolean = true,
    playlist: List<Video> = emptyList(),
    notification: CreatorActivity? = null,
    onNotificationRead: () -> Unit = {},
) {
    var playing by remember(video.id) { mutableStateOf<Video?>(null) }
    val current = playing ?: video
    val clips = playlist.filter { it.userId == current.userId && it.hidden != true }
    var isFullscreen by remember { mutableStateOf(false) }

    fun move(step: Int): Boolean {
        if (clips.isEmpty()) return false
        val index = clips.indexOfFirst { it.id == current.id }.takeIf { it >= 0 }?.let { (it + step + clips.size) % clips.size }
            ?: if (step > 0) 0 else clips.size - 1
        val next = clips[index]
        if (next.id == current.id) return false
        playing = next
        return true
    }

    val social = rememberSocial()
    SocialScreen(
        title = "@${current.username ?: social?.auth?.profile?.value?.username ?: "creator"}",
        onDismiss = { if (isFullscreen) isFullscreen = false else onDismiss() },
        dismissOnLeading = true,
        background = if (isFullscreen) Color.Black else null,
    ) {
        key(current.id) {
            PerformanceDetail(
                video = current,
                isFullscreen = isFullscreen,
                setFullscreen = { isFullscreen = it },
                notification = notification,
                onNotificationRead = onNotificationRead,
                onStart = onStart,
                allowsPlayAlong = allowsPlayAlong,
                challenged = challenged && current.id == video.id,
                allowsSharing = allowsSharing && current.hidden != true,
                onSwipe = if (clips.any { it.id != current.id }) { step -> move(step) } else null,
                advance = { move(1) },
            )
        }
    }
}

/**
 * iOS `PerformanceDetail`: player + details (views, preset card, caption, actions).
 * [onStart], [allowsPlayAlong] and [challenged] as in [CreatorVideoSheet].
 *
 * 1.0.2: the sound card opens the sound page (#110) and shows the Pro badge (#105); "Learn to
 * play" on posts with a note track (#104); growth's reply and challenge pieces (#116) sit in
 * their iOS places through `GrowthSlots`.
 */
@Composable
fun PerformanceDetail(
    video: Video,
    isFullscreen: Boolean,
    setFullscreen: (Boolean) -> Unit,
    notification: CreatorActivity? = null,
    onNotificationRead: () -> Unit = {},
    onStart: ((PerformanceStart) -> Unit)? = null,
    allowsPlayAlong: Boolean = true,
    challenged: Boolean = false,
    allowsSharing: Boolean = true,
    onSwipe: ((Int) -> Unit)? = null,
    advance: () -> Boolean = { false },
) {
    val social = rememberSocial() ?: return
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val prefs = LocalAppServices.current.prefs
    val muted by prefs.feedMuted.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var showComments by remember { mutableStateOf(false) }
    var canDownloadAudio by remember { mutableStateOf(false) }
    var preparingAudio by remember { mutableStateOf(false) }
    var audioMessage by remember { mutableStateOf<String?>(null) }
    var showsFullscreenControls by remember { mutableStateOf(true) }
    var showSoundPage by remember { mutableStateOf(false) }
    // The post this take answers, or a take from the reply strip, opened on top of this one.
    var nestedPost by remember { mutableStateOf<Video?>(null) }
    // 1.0.3 #121: this post's instrument sheet (iOS `showInstrument`).
    var showInstrument by remember { mutableStateOf(false) }

    val clip = remember(video.id) { FeedClip.standalone(context, social.http, video, scope, social.feed) }
    DisposableEffect(clip) { onDispose { clip.release() } }
    clip.onEnded = advance
    val isCurrent = lifecycle.isAtLeast(Lifecycle.State.RESUMED) && !showComments && !preparingAudio &&
        !showSoundPage && nestedPost == null && !showInstrument
    // A start from this post or from a page opened on top of it: close those, pause, hand it up.
    val start: ((PerformanceStart) -> Unit)? = onStart?.let { handOff ->
        { chosen: PerformanceStart ->
            showSoundPage = false
            nestedPost = null
            showInstrument = false
            clip.setPaused(true)
            handOff(chosen)
        }
    }
    LaunchedEffect(isCurrent, muted) { clip.configure(isCurrent = true, allowed = isCurrent, muted = muted) }
    LaunchedEffect(video.id) {
        canDownloadAudio = runCatching { social.feed.audioDownloadsAllowed(listOf(video.id)) }.getOrDefault(emptySet()).contains(video.id)
    }
    LaunchedEffect(notification?.id) {
        val item = notification ?: return@LaunchedEffect
        if (item.readAt == null && runCatching { social.feed.markActivityRead(item) }.isSuccess) onNotificationRead()
    }
    LaunchedEffect(isFullscreen) { if (isFullscreen) showsFullscreenControls = true }

    fun downloadAudio() {
        if (preparingAudio) return
        preparingAudio = true
        scope.launch {
            try {
                if (video.id !in social.feed.audioDownloadsAllowed(listOf(video.id))) {
                    throw com.handstrudel.social.data.SocialException("The creator hasn't allowed audio downloads for this clip.")
                }
                val file = PerformanceAudio.export(context, social.http, video)
                PerformanceAudio.share(context, file)
            } catch (e: com.handstrudel.social.data.SocialException) {
                audioMessage = e.message
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                audioMessage = "Couldn't prepare the audio. Try again."
            } finally {
                preparingAudio = false
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val playerHeight = if (isFullscreen) maxHeight else minOf(430.dp, maxWidth * 1.19f)
        Column(
            Modifier.fillMaxSize().then(if (isFullscreen) Modifier else Modifier.verticalScroll(rememberScrollState()).padding(16.dp)),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(playerHeight).clip(RoundedCornerShape(if (isFullscreen) 0.dp else 16.dp)).testTag("performance-video")) {
                ClipSurface(
                    clip, isCurrent = true, aspectFit = true,
                    onToggleFullscreenControls = if (isFullscreen) ({ showsFullscreenControls = !showsFullscreenControls }) else null,
                    onSwipe = onSwipe,
                    showsFullscreenControls = showsFullscreenControls,
                )
                if (!isFullscreen || showsFullscreenControls) {
                    PlaybackControls(clip, showsPause = isFullscreen, muted = muted, toggleMute = { prefs.setFeedMuted(!muted) },
                        durationHint = video.durationS,
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).padding(10.dp))
                }
                IconButton(onClick = { setFullscreen(!isFullscreen) }, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).testTag("profile-video-fullscreen")) {
                    FeedVideoIcon(if (isFullscreen) StudioIcons.ArrowDownRightAndArrowUpLeft else StudioIcons.ArrowUpLeftAndArrowDownRight, if (isFullscreen) "Exit full screen" else "Full screen")
                }
            }
            if (!isFullscreen) {
                if (challenged) GrowthSlots.ChallengeCard(video, onStart = { chosen -> start?.invoke(chosen) })
                val liveViews by clip.viewCount.collectAsState()
                (liveViews?.let { maxOf(it, video.viewCount ?: 0) } ?: video.viewCount)?.let { count ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Visibility, null, tint = p.muted, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(viewsLabel(count), color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("video-view-count"))
                    }
                }
                GrowthSlots.ReplyCredit(video, onOpenParent = { parent -> nestedPost = parent })
                val setup = video.soundSetup
                if (setup != null) {
                    ClipPresetCard(
                        setup, video.username ?: social.auth.profile.value?.username,
                        // `playThisSound` also counts the tap (iOS counts it on the button).
                        onPlay = start?.let { play -> { s: SoundSetup -> playThisSound(s, play) } },
                        openSound = if (video.hidden == true) null else ({ showSoundPage = true }),
                    )
                } else if (video.instrument != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(StudioIcons.Waveform, null, tint = p.muted, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp)); Text(video.instrument, color = p.muted, fontSize = 12.sp)
                    }
                }
                // 1.0.3 #121 (sharing's): the instrument the post was played on; nothing without one.
                SharingSlots.PostInstrumentChip(video, onMedia = false) { showInstrument = true }
                if (video.caption.isNotEmpty()) Text(video.caption, color = p.ink, fontSize = 16.sp)
                notification?.let { NotificationCard(it) { showComments = true } }
                val learn = LearnToPlayRequest.from(video)
                if (learn != null && start != null) {
                    StudioActionButton("Learn to play", icon = Icons.Outlined.School,
                        modifier = Modifier.testTag("learn-clip-notes"),
                        onClick = { start(PerformanceStart.Learn(learn)) })
                }
                if (video.backingEnabled == true && start != null && allowsPlayAlong) {
                    StudioActionButton("Play along", icon = StudioIcons.Waveform,
                        onClick = { start(PerformanceStart.Backing(video)) })
                }
                if (!challenged && start != null) GrowthSlots.ReplyWithTakeButton(video, onStart = start)
                if ((video.replyCount ?: 0) > 0) GrowthSlots.ReplyStrip(video, onOpen = { reply, _ -> nestedPost = reply })
                if (allowsSharing && canDownloadAudio) {
                    TextButton(onClick = ::downloadAudio, modifier = Modifier.heightIn(min = 44.dp)) {
                        Icon(Icons.Outlined.Download, null, tint = p.accent); Spacer(Modifier.width(6.dp)); Text("Download audio", color = p.accent)
                    }
                }
                if (notification?.commentId == null && video.commentsEnabled == true) {
                    TextButton(onClick = { showComments = true }, modifier = Modifier.heightIn(min = 44.dp).testTag("detail-comments")) {
                        Icon(Icons.Outlined.ChatBubbleOutline, null, tint = p.accent); Spacer(Modifier.width(6.dp)); Text("Comments", color = p.accent)
                    }
                }
                if (allowsSharing) {
                    // Growth turns this into "Share video" / "Challenge a friend" when the post can be replied to.
                    GrowthSlots.ShareMenu(
                        video, tag = "performance-share-menu",
                        onShareVideo = { VideoShareSheet.share(context, video) { scope.launch { runCatching { social.feed.recordShare(video.id) } } } },
                    ) { onClick ->
                        TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 44.dp)) {
                            Icon(Icons.Filled.Share, null, tint = p.accent); Spacer(Modifier.width(6.dp)); Text("Share video", color = p.accent)
                        }
                    }
                }
            }
        }
        if (preparingAudio) SocialToast("Preparing audio…")
    }

    if (showComments) CommentsSheet(video, onDismiss = { showComments = false }, targetComment = notification?.commentId)
    if (showSoundPage) {
        SoundPageScreen(video, onDismiss = { showSoundPage = false }, onStart = start, allowsPlayAlong = allowsPlayAlong)
    }
    nestedPost?.let { post ->
        key(post.id) { CreatorVideoSheet(post, onDismiss = { nestedPost = null }, onStart = start, allowsPlayAlong = allowsPlayAlong) }
    }
    // 1.0.3 #121 (sharing's). `start` closes it with the other pages before handing a play request up.
    if (showInstrument) SharingSlots.PostInstrumentSheet(video, onDismiss = { showInstrument = false }, onStart = start)
    audioMessage?.let { message ->
        AlertDialog(onDismissRequest = { audioMessage = null }, confirmButton = { TextButton(onClick = { audioMessage = null }) { Text("OK") } },
            title = { Text("Download audio") }, text = { Text(message) })
    }
}

/** iOS `ClipPlaybackControls`: optional pause button, scrubber, mute. */
@Composable
fun PlaybackControls(clip: FeedClip, showsPause: Boolean, muted: Boolean, toggleMute: () -> Unit, durationHint: Double?,
                     modifier: Modifier = Modifier, onVerticalSwipe: ((Float) -> Unit)? = null) {
    val paused by clip.paused.collectAsState()
    val failed by clip.failed.collectAsState()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (showsPause) {
            Box(Modifier.clickable(enabled = !failed) { clip.togglePause() }.testTag("fullscreen-playback-toggle")) {
                FeedVideoIcon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (paused) "Play video" else "Pause video")
            }
        }
        FeedProgressStrip(clip, durationHint, Modifier.weight(1f), onVerticalSwipe)
        Box(Modifier.clickable(onClick = toggleMute).testTag("video-playback-mute")) {
            FeedVideoIcon(if (muted) StudioIcons.SpeakerSlash else StudioIcons.SpeakerWave2, if (muted) "Unmute" else "Mute")
        }
    }
}

/**
 * iOS `ClipPresetCard`: the shared sound with "Play this sound" and a private save. With
 * [openSound] the sound's name opens its sound page (#110); a sound the viewer hasn't unlocked
 * shows the Pro badge and "Unlock & play" (#105; Music then offers the paywall).
 */
@Composable
private fun ClipPresetCard(setup: SoundSetup, username: String?, onPlay: ((SoundSetup) -> Unit)?, openSound: (() -> Unit)? = null) {
    val p = LocalStudioPalette.current
    val title = setup.instrumentName ?: "Performance preset"
    val locked = rememberSoundLocked(setup)
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.7f)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                (if (openSound != null) {
                    Modifier.heightIn(min = 28.dp)
                        // iOS hint: "Opens the sound page".
                        .clickable(onClickLabel = "open the sound page", role = Role.Button, onClick = openSound)
                        .semantics(mergeDescendants = true) { contentDescription = "Sound: $title" }.testTag("clip-sound-page")
                } else Modifier).weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(StudioIcons.Waveform, null, tint = p.mediaAccent, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp))
                Text(title, color = p.mediaAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (openSound != null) {
                    Spacer(Modifier.width(4.dp)); Icon(StudioIcons.ChevronRight, null, tint = p.mediaAccent, modifier = Modifier.size(10.dp))
                }
            }
            if (locked) ProSoundBadge()
        }
        Text(setup.presetDetails, color = Color.White, fontSize = 12.sp, maxLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onPlay != null) {
                Row(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(9.dp)).background(p.mediaAccent)
                        // iOS hint: "Opens this setup in the Music tab".
                        .clickable(onClickLabel = "open this setup in the Music tab", role = Role.Button) { onPlay(setup) }
                        .padding(horizontal = 11.dp).testTag("play-clip-preset"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (locked) Icons.Filled.LockOpen else Icons.Filled.PlayArrow, null, tint = p.mediaOnAccent, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                    Text(if (locked) "Unlock & play" else "Play this sound", color = p.mediaOnAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
            SavePresetButton(setup, SoundPageRules.savedName(title, username), compact = true)
        }
    }
}

@Composable
private fun NotificationCard(item: CreatorActivity, openComments: () -> Unit) {
    val p = LocalStudioPalette.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.surface).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(item.title, color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        if (item.commentId != null) {
            Text(item.body, color = p.muted, fontSize = 15.sp, maxLines = 3)
            TextButton(onClick = openComments, modifier = Modifier.heightIn(min = 44.dp).testTag("notification-view-comment")) {
                Icon(Icons.Outlined.ChatBubbleOutline, null, tint = p.accent); Spacer(Modifier.width(6.dp))
                Text(item.kind.commentAction, color = p.accent, fontWeight = FontWeight.Bold)
            }
        }
    }
}
