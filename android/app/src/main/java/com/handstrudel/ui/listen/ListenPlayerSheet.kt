package com.handstrudel.ui.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.handstrudel.social.listen.ListenController
import com.handstrudel.social.listen.ListenPlayback
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.social.listen.formatListenTime
import com.handstrudel.ui.social.compactCount
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * The full player (spec 3.1): artwork over a blurred copy, title, @username (pushes creator
 * mode), instrument, scrubber, previous / play-pause / next, like, View post and More (Report,
 * Block). Hosted in the Listen dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenPlayerSheet(
    track: ListenTrack,
    playing: Boolean,
    /** The queue is waiting at its end for the next page ([MiniPlayer]). */
    waiting: Boolean,
    position: Pair<Double, Double?>,
    canGoBack: Boolean,
    failed: Boolean,
    actions: ListenActions,
    onDismiss: () -> Unit,
) {
    val p = LocalStudioPalette.current
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = p.background, modifier = Modifier.testTag(ListenTags.PLAYER)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                track.thumbUrl?.let {
                    AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().blur(24.dp).alpha(0.6f))
                }
                Thumb(track, Modifier.fillMaxSize(0.82f))
            }
            Text(track.title, color = p.ink, fontWeight = FontWeight.Bold, fontSize = 22.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            TextButton(onClick = { actions.openCreator(track) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(track.handle, color = p.accent, fontSize = 16.sp)
            }
            (track.instrumentSpecName ?: track.instrument)?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = p.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (failed) Text(ListenStrings.NO_SOUND, color = p.muted, fontSize = 14.sp)
            Scrubber(track, position)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                IconButton(
                    onClick = { val at = ListenController.position().first; ListenController.dispatch { it.previous(at) } },
                    modifier = Modifier.size(56.dp).testTag(ListenTags.PLAYER_PREVIOUS),
                ) { Icon(Icons.Filled.SkipPrevious, ListenStrings.PREVIOUS, tint = p.ink.copy(alpha = if (canGoBack) 1f else 0.7f), modifier = Modifier.size(32.dp)) }
                IconButton(
                    onClick = { ListenController.dispatch { it.toggle() } },
                    modifier = Modifier.size(72.dp).clip(RoundedCornerShape(36.dp)).background(p.accent).testTag(ListenTags.PLAYER_PLAY),
                ) {
                    PlayPauseIcon(playing, waiting, p.onAccent, iconSize = 40.dp)
                }
                IconButton(onClick = { ListenController.dispatch { it.next() } }, modifier = Modifier.size(56.dp).testTag(ListenTags.PLAYER_NEXT)) {
                    Icon(Icons.Filled.SkipNext, ListenStrings.NEXT, tint = p.ink, modifier = Modifier.size(32.dp))
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(
                    onClick = { actions.like(track) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag(ListenTags.PLAYER_LIKE)
                        .clearAndSetSemantics {
                            contentDescription = "${if (track.likedByMe) ListenStrings.UNLIKE else ListenStrings.LIKE}, ${track.likeCount}"
                        },
                ) {
                    Icon(if (track.likedByMe) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, null,
                        tint = if (track.likedByMe) p.accent else p.ink)
                    Text("  ${compactCount(track.likeCount)}", color = p.ink)
                }
                TextButton(onClick = { actions.viewPost(track) }, modifier = Modifier.heightIn(min = 48.dp).testTag(ListenTags.PLAYER_VIEW_POST)) {
                    Text(ListenStrings.VIEW_POST, color = p.accent, fontWeight = FontWeight.SemiBold)
                }
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.MoreHoriz, "More", tint = p.ink) }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text("Report post") }, onClick = { more = false; actions.report(track) })
                        DropdownMenuItem(text = { Text("Block ${track.handle}", color = p.recording) }, onClick = { more = false; actions.block(track) })
                    }
                }
            }
        }
    }
}

/** Adjustable scrubber: ±5 s steps for TalkBack, value "0:12 of 0:42" (spec 3.7). */
@Composable
private fun Scrubber(track: ListenTrack, position: Pair<Double, Double?>) {
    val p = LocalStudioPalette.current
    val total = (position.second ?: track.durationS)?.takeIf { it > 0 }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val elapsed = (dragging?.toDouble() ?: position.first).coerceIn(0.0, total ?: Double.MAX_VALUE)
    val step = ListenPlayback.SCRUBBER_STEP_S
    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = elapsed.toFloat(),
            onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { ListenController.seekTo(it.toDouble()) }; dragging = null },
            valueRange = 0f..(total?.toFloat() ?: 1f),
            enabled = total != null,
            colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent, inactiveTrackColor = p.border),
            modifier = Modifier.fillMaxWidth().testTag(ListenTags.PLAYER_SCRUBBER).clearAndSetSemantics {
                contentDescription = "Position"
                stateDescription = if (total != null) "${formatListenTime(elapsed)} of ${formatListenTime(total)}" else formatListenTime(elapsed)
                if (total != null) {
                    progressBarRangeInfo = ProgressBarRangeInfo(elapsed.toFloat(), 0f..total.toFloat(), steps = 0)
                    // TalkBack's adjust (swipe up/down, volume keys) asks for a percentage step;
                    // spec 3.7 wants ±5 s, so the request only gives the direction.
                    setProgress { target ->
                        val delta = target.toDouble() - elapsed
                        val seconds = when {
                            delta > 0 -> (elapsed + step).coerceAtMost(total)
                            delta < 0 -> (elapsed - step).coerceAtLeast(0.0)
                            else -> elapsed
                        }
                        ListenController.seekTo(seconds)
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction("Forward 5 seconds") { ListenController.seekTo((elapsed + step).coerceAtMost(total)); true },
                        CustomAccessibilityAction("Back 5 seconds") { ListenController.seekTo((elapsed - step).coerceAtLeast(0.0)); true },
                    )
                }
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(formatListenTime(elapsed), color = p.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(if (total != null) "-" + formatListenTime((total - elapsed).coerceAtLeast(0.0)) else "", color = p.muted, fontSize = 13.sp)
        }
    }
}
