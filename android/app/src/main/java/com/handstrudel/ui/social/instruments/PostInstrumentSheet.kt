package com.handstrudel.ui.social.instruments

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SubdirectoryArrowLeft
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.social.instruments.SharingServices
import com.handstrudel.social.model.PostInstrumentSummary
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.sound.clickHint
import com.handstrudel.ui.social.sound.rememberSoundLocked
import com.handstrudel.ui.studio.common.StudioSheet
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioIcons

// Owner: sharing (docs/android-1.0.3-parity.md 1.4 "Post instrument sheet"). iOS `PostInstrumentSheet`.

/**
 * Play, keep or remix the instrument a post was played on. [onStart] null hides the two play
 * buttons (and the editor's Play): the host has no start handoff (docs/android-1.0.3-parity.md
 * 0.2). The host closes its own sheets inside [onStart].
 */
@Composable
fun PostInstrumentSheet(
    video: Video,
    summary: PostInstrumentSummary,
    onDismiss: () -> Unit,
    onStart: ((PerformanceStart) -> Unit)?,
) {
    val sharing = SharingServices.current ?: return
    val posts = sharing.posts ?: return
    val store = sharing.store
    val scope = rememberCoroutineScope()
    val model = remember(video.id) {
        PostInstrumentModel(
            video, summary, store, load = posts::instrument, loadChain = posts::chain, scope = scope, keepScope = sharing.scope,
        )
    }
    val state by model.state.collectAsState()
    val items by store.items.collectAsState()
    val hasSaved = remember(items) { store.hasSaved(video.id) }
    val locked = rememberSoundLocked(video.soundSetup)
    val p = LocalStudioPalette.current

    LaunchedEffect(video.id) { model.loadChain() }

    StudioSheet(title = PostInstrumentModel.TITLE, onDismiss = onDismiss, mediumDetent = true) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Header
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("post-instrument-name")) {
                        Icon(StudioIcons.CircleCircle, null, tint = p.ink, modifier = Modifier.size(22.dp))
                        Text(
                            summary.name, color = p.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    if (summary.aiGenerated) {
                        IconLine(Icons.Filled.AutoAwesome, "Made with AI", p.accent, 12, FontWeight.SemiBold, "post-instrument-ai")
                    }
                    summary.credit(video.username)?.let {
                        Text(it, color = p.ink, fontSize = 15.sp, modifier = Modifier.testTag("post-instrument-credit"))
                    }
                    summary.remixLine?.let { Text(it, color = p.muted, fontSize = 15.sp) }
                    summary.remixCountLine?.let {
                        IconLine(Icons.AutoMirrored.Filled.CallSplit, it, p.muted, 15, FontWeight.Normal, "post-instrument-remix-count")
                    }
                    Text(PostInstrumentModel.ABOUT, color = p.muted, fontSize = 13.sp)
                }

                // Remix chain
                if (state.chain.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Remix chain", color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        for (link in state.chain) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.semantics(mergeDescendants = true) {}.testTag("post-instrument-chain-link"),
                            ) {
                                Icon(
                                    if (PostInstrumentModel.isLast(link, state.chain)) Icons.Filled.Star else Icons.Filled.SubdirectoryArrowLeft,
                                    null, tint = p.muted, modifier = Modifier.size(16.dp),
                                )
                                Text(PostInstrumentModel.chainUser(link), color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    link.instrumentName ?: "", color = p.muted, fontSize = 15.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                                )
                                if (PostInstrumentModel.isOriginal(link, state.chain)) {
                                    Text("Original", color = p.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                // Actions
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onStart != null) {
                        val play = model.playButton(state)
                        ProfileActionButton(
                            play.title, onClick = { model.play(exactly = false) { onStart(PerformanceStart.Instrument(it)) } },
                            primary = true, enabled = play.enabled, icon = Icons.Filled.PlayArrow,
                            modifier = Modifier.fillMaxWidth().clickHint(PostInstrumentModel.PLAY_HINT).testTag(play.tag),
                        )
                        model.playExactlyButton(locked, state)?.let { exactly ->
                            ProfileActionButton(
                                exactly.title, onClick = { model.play(exactly = true) { onStart(PerformanceStart.Instrument(it)) } },
                                enabled = exactly.enabled, icon = if (locked) Icons.Filled.LockOpen else Icons.AutoMirrored.Outlined.PlaylistPlay,
                                modifier = Modifier.fillMaxWidth().clickHint(PostInstrumentModel.PLAY_EXACTLY_HINT).testTag(exactly.tag),
                            )
                        }
                    }
                    val save = model.saveButton(hasSaved, state)
                    ProfileActionButton(
                        save.title, onClick = model::save, enabled = save.enabled,
                        icon = if (hasSaved) Icons.Filled.Check else Icons.Outlined.Download,
                        modifier = Modifier.fillMaxWidth().testTag(save.tag),
                    )
                    val remix = model.remixButton(state)
                    ProfileActionButton(
                        remix.title, onClick = model::remix, enabled = remix.enabled, icon = Icons.Filled.Tune,
                        modifier = Modifier.fillMaxWidth().clickHint(PostInstrumentModel.REMIX_HINT).testTag(remix.tag),
                    )
                    model.remixesOffNote?.let {
                        Text(it, color = p.muted, fontSize = 13.sp, modifier = Modifier.testTag("post-instrument-remixes-off"))
                    }
                }

                state.message?.let {
                    IconLine(Icons.Filled.CheckCircle, it, p.muted, 13, FontWeight.Normal, "post-instrument-message")
                }
                state.failure?.let {
                    Text(it, color = p.recording, fontSize = 13.sp, modifier = Modifier.testTag("post-instrument-error"))
                }
            }
        }
    }

    state.remixing?.let { item ->
        InstrumentEditor(
            store = store, itemId = item.id, title = "Remix", onDismiss = model::closeEditor,
            onPlay = remixEditorPlay(onStart, model::closeEditor),
        )
    }
}

/**
 * The remix editor's Play: hidden (null) when the sheet has no start handoff; otherwise it closes
 * the editor, then hands the request to the host.
 */
internal fun remixEditorPlay(
    onStart: ((PerformanceStart) -> Unit)?,
    closeEditor: () -> Unit,
): ((PlayInstrumentRequest) -> Unit)? = onStart?.let { start ->
    { request ->
        closeEditor()
        start(PerformanceStart.Instrument(request))
    }
}

@Composable
private fun IconLine(icon: ImageVector, text: String, color: androidx.compose.ui.graphics.Color, size: Int, weight: FontWeight, tag: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {}.testTag(tag),
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size((size + 2).dp))
        Text(text, color = color, fontSize = size.sp, fontWeight = weight, modifier = Modifier.padding(start = 5.dp))
    }
}
