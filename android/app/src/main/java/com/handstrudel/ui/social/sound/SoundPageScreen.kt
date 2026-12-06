package com.handstrudel.ui.social.sound

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.Funnel
import com.handstrudel.app.LocalAppServices
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.ProfileImageStore
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.Video
import com.handstrudel.social.sound.SoundPageModel
import com.handstrudel.social.sound.SoundPageRules
import com.handstrudel.social.sound.SoundPageText
import com.handstrudel.social.sound.SoundTakeOrder
import com.handstrudel.ui.slots.GrowthSlots
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.ProfileImage
import com.handstrudel.ui.social.SocialScreen
import com.handstrudel.ui.social.compactCount
import com.handstrudel.ui.social.feed.CreatorVideoSheet
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.playThisSound
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.social.replies.LocalReplySlotPlacement
import com.handstrudel.ui.social.replies.ReplySlotPlacement
import com.handstrudel.ui.studio.common.isAccessibilityTextSize
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.launch

/**
 * iOS `.accessibilityHint`: TalkBack reads [label] as "Double-tap to <label>". For controls
 * whose click is set elsewhere (the shared buttons): the label joins the existing click action.
 */
fun Modifier.clickHint(label: String): Modifier = semantics { onClick(label = label, action = null) }

/**
 * iOS `SoundPageView` (#110): everyone's takes on one sound, with a big "Play this sound" to
 * make your own. [video] is the post the page was opened from.
 *
 * [onStart] hands a start (play this sound, learn, reply, play along) to the caller, which
 * closes its sheets and starts it. Null hides those actions, and [allowsPlayAlong] = false
 * hides "Play along", for the hosts that offer neither (iOS shows the buttons there, but they
 * do nothing).
 */
@Composable
fun SoundPageScreen(
    video: Video,
    onDismiss: () -> Unit,
    onStart: ((PerformanceStart) -> Unit)?,
    allowsPlayAlong: Boolean = true,
) {
    val social = rememberSocial() ?: return
    val discovery = rememberDiscovery() ?: return
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(video.id) {
        SoundPageModel(
            video,
            loadSummary = discovery.sounds::summary,
            loadVideo = social.feed::video,
            loadTakes = discovery.sounds::takes,
            recordCount = { count, id -> discovery.takeCounts.record(count, id) },
        )
    }
    val state by model.state.collectAsState()
    var selected by remember { mutableStateOf<Video?>(null) }

    LaunchedEffect(Unit) { Funnel.soundPageOpened() }
    LaunchedEffect(model, state.order) { model.load(reset = true) }

    val reference = SoundPageRules.reference(video, state.original, state.takes)
    val setup = reference.soundSetup
    val title = SoundPageRules.title(reference)
    val locked = rememberSoundLocked(setup)
    val columns = if (isAccessibilityTextSize()) 2 else 3
    val fullWidth: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }

    SocialScreen(
        title = "Sound", onDismiss = onDismiss, dismissOnLeading = true,
        trailing = {
            IconButton(
                onClick = { shareSound(context, reference, title) },
                // iOS `.accessibilityValue(watchURL)`: what the button shares.
                modifier = Modifier.testTag("sound-page-share").semantics { stateDescription = reference.watchUrl },
            ) { Icon(StudioIcons.SquareAndArrowUp, "Share sound", tint = p.accent) }
        },
    ) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                // iOS: content up to 560 pt wide inside 18 pt side padding; 18 pt between sections, 5 pt between tiles.
                modifier = Modifier.widthIn(max = 596.dp).fillMaxHeight()
                    .then(if (state.takes.isNotEmpty()) Modifier.testTag("sound-page-takes") else Modifier),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                item(key = "header", span = fullWidth) {
                    Header(
                        title = title, setup = setup, locked = locked, state = state,
                        openOriginal = { selected = it }, modifier = Modifier.padding(bottom = 13.dp),
                    )
                }
                item(key = "actions", span = fullWidth) {
                    Actions(
                        reference = reference, setup = setup, title = title, locked = locked,
                        onStart = onStart, allowsPlayAlong = allowsPlayAlong, modifier = Modifier.padding(bottom = 13.dp),
                    )
                }
                item(key = "order", span = fullWidth) {
                    OrderPicker(state.order, model::setOrder, Modifier.padding(bottom = 13.dp))
                }
                if (state.takes.isEmpty() && !state.loading) {
                    item(key = "empty", span = fullWidth) {
                        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            Text(
                                if (state.failed) "Couldn't load takes." else "No takes to show yet.",
                                color = p.muted, fontSize = 13.sp, textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            )
                            if (state.failed) {
                                ProfileActionButton("Try again", onClick = { scope.launch { model.load(reset = true) } }, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                } else {
                    itemsIndexed(state.takes, key = { _, take -> take.id }) { index, take ->
                        // The last tile coming on screen asks for the next page. The load outlives
                        // the tile (iOS starts an unstructured Task from `onAppear`).
                        if (index == state.takes.lastIndex) {
                            LaunchedEffect(take.id) { scope.launch { model.load(reset = false) } }
                        }
                        SoundTakeTile(take, isOriginal = take.id == state.summary?.soundId) { selected = take }
                    }
                }
                if (state.loading) {
                    item(key = "loading", span = fullWidth) {
                        Box(Modifier.fillMaxWidth().padding(top = 13.dp).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = p.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }

    selected?.let { take ->
        CreatorVideoSheet(
            take, onDismiss = { selected = null },
            onStart = onStart?.let { start -> { chosen: PerformanceStart -> selected = null; start(chosen) } },
            allowsPlayAlong = allowsPlayAlong,
            playlist = state.takes,
        )
    }
}

@Composable
private fun Header(
    title: String,
    setup: SoundSetup?,
    locked: Boolean,
    state: SoundPageModel.State,
    openOriginal: (Video) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalStudioPalette.current
    val tile = RoundedCornerShape(16.dp)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(84.dp).clip(tile).background(p.surface).border(1.dp, p.border, tile).clearAndSetSemantics { },
            contentAlignment = Alignment.Center,
        ) { Icon(StudioIcons.Waveform, null, tint = p.accent, modifier = Modifier.size(34.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                title, color = p.ink, fontSize = 22.sp, fontFamily = StudioFonts.Serif, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }.testTag("sound-page-title"),
            )
            if (setup != null) Text(setup.presetDetails, color = p.muted, fontSize = 15.sp, fontFamily = StudioFonts.Mono)
            val original = state.original
            val username = original?.username
            if (original != null && username != null) {
                Text(
                    buildAnnotatedString {
                        append("Original sound by ")
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("@$username") }
                    },
                    color = p.accent, fontSize = 15.sp,
                    // iOS hint: "Plays the original post".
                    modifier = Modifier.clickable(onClickLabel = "play the original post", role = Role.Button) { openOriginal(original) }
                        .testTag("sound-page-original"),
                )
            } else if (state.summaryLoaded && state.summary != null) {
                Text("The original post isn't available", color = p.muted, fontSize = 15.sp)
            }
            state.summary?.let { summary ->
                Text(
                    SoundPageText.takes(summary.takeCount), color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("sound-page-take-count"),
                )
            }
            if (locked) ProSoundBadge()
        }
    }
}

@Composable
private fun Actions(
    reference: Video,
    setup: SoundSetup?,
    title: String,
    locked: Boolean,
    onStart: ((PerformanceStart) -> Unit)?,
    allowsPlayAlong: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (onStart != null) {
            if (setup != null) {
                ProfileActionButton(
                    if (locked) "Unlock & play" else "Play this sound",
                    primary = true, icon = if (locked) Icons.Filled.LockOpen else Icons.Filled.PlayArrow,
                    // iOS hints: "Unlock Pro, then open this setup in the Music tab" / "Opens this setup in the Music tab".
                    modifier = Modifier.fillMaxWidth()
                        .clickHint(if (locked) "unlock Pro, then open this setup in the Music tab" else "open this setup in the Music tab")
                        .testTag("play-clip-preset"),
                    onClick = { playThisSound(setup, onStart) },
                )
            }
            // "Reply with a take" (iOS id `reply-with-take`) is growth's, through its slot. Here it is
            // the sound page's outlined button with its hint (iOS `ProfileActionStyle()`), not
            // the post detail's accent one.
            CompositionLocalProvider(LocalReplySlotPlacement provides ReplySlotPlacement.SoundPage) {
                GrowthSlots.ReplyWithTakeButton(reference, Modifier.fillMaxWidth(), onStart = onStart)
            }
            LearnToPlayRequest.from(reference)?.let { learn ->
                ProfileActionButton(
                    "Learn to play", icon = Icons.Outlined.School,
                    // iOS hint: "Teaches the notes from this performance in Learn mode".
                    modifier = Modifier.fillMaxWidth().clickHint("learn the notes from this performance in Learn mode").testTag("learn-clip-notes"),
                    onClick = { onStart(PerformanceStart.Learn(learn)) },
                )
            }
            if (reference.backingEnabled == true && allowsPlayAlong) {
                ProfileActionButton(
                    "Play along", primary = setup == null, icon = StudioIcons.WaveformBadgePlus,
                    // iOS hint: "Uses this clip as a backing track".
                    modifier = Modifier.fillMaxWidth().clickHint("use this clip as a backing track").testTag("play-along"),
                    onClick = { onStart(PerformanceStart.Backing(reference)) },
                )
            }
        }
        if (setup != null) SavePresetButton(setup, SoundPageRules.savedName(title, reference.username))
    }
}

/** iOS `Picker("Sort takes")` with the segmented style. */
@Composable
private fun OrderPicker(order: SoundTakeOrder, select: (SoundTakeOrder) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalStudioPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(p.surface).padding(2.dp)
            .semantics { contentDescription = "Sort takes" }.testTag("sound-take-order"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (option in SoundTakeOrder.entries) {
            val isSelected = option == order
            val shape = RoundedCornerShape(7.dp)
            Box(
                Modifier.weight(1f).heightIn(min = 36.dp).clip(shape)
                    .background(if (isSelected) p.background else Color.Transparent)
                    .then(if (isSelected) Modifier.border(1.dp, p.border, shape) else Modifier)
                    .clickable(role = Role.Tab) { select(option) }
                    .semantics { selected = isSelected }
                    .testTag("sound-take-order-${option.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(option.title, color = if (isSelected) p.ink else p.muted, fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** iOS `SoundTakeTile`: a 9:16 thumbnail with likes and the creator, and a chip on the original. */
@Composable
private fun SoundTakeTile(video: Video, isOriginal: Boolean, open: () -> Unit) {
    val p = LocalStudioPalette.current
    val overVideo = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.7f), Offset.Zero, blurRadius = 6f))
    Box(
        Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(8.dp)).background(p.surface)
            .clickable(role = Role.Button, onClick = open)
            .semantics { contentDescription = SoundPageRules.tileLabel(video, isOriginal) }
            .testTag("sound-take"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(StudioIcons.Waveform, null, tint = p.accent.copy(alpha = 0.8f))
        ProfileImage(ProfileImageStore.Resource(video.thumbUrl, ProfileImageStore.Kind.THUMBNAIL), Modifier.fillMaxSize())
        if (isOriginal) {
            Text(
                "Original", color = p.mediaOnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(50)).background(p.mediaAccent)
                    .padding(horizontal = 6.dp, vertical = 3.dp).clearAndSetSemantics { },
            )
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(6.dp).clearAndSetSemantics { },
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Favorite, null, tint = Color.White, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text(compactCount(video.likeCount), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, style = overVideo)
            }
            Text("@${video.username ?: "user"}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = overVideo)
        }
    }
}

/** iOS `ShareLink(item: watchURL, subject: title, message: "Play this sound on HandStrudel")`. */
private fun shareSound(context: Context, reference: Video, title: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, "Play this sound on HandStrudel\n${reference.watchUrl}")
    }
    runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * Saves a shared sound privately as a preset (iOS: `PersistenceManager.addPreset(setup, named:)`
 * behind "Save preset privately"). [compact] is the icon-only button of the post detail's sound
 * card. The engine keeps the first 40 characters of [name].
 */
@Composable
fun SavePresetButton(setup: SoundSetup, name: String, compact: Boolean = false) {
    val engine = LocalAppServices.current.engine
    val presets by engine.presets.collectAsState()
    val saved = presets.any { it.sound == setup && it.name == name.take(40) }
    ProfileActionButton(
        if (compact) "" else if (saved) "Preset saved" else "Save preset privately",
        icon = if (saved) Icons.Filled.Check else Icons.Outlined.BookmarkBorder,
        enabled = !saved,
        contentDescription = if (saved) "Preset saved" else "Save preset privately",
        modifier = (if (compact) Modifier.size(44.dp) else Modifier.fillMaxWidth()).testTag("save-clip-preset"),
        onClick = { engine.addPreset(setup, name) },
    )
}
