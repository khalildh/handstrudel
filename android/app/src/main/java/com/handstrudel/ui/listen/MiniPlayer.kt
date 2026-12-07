package com.handstrudel.ui.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.ListenTrack
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * The docked mini player (spec 3.1): thumbnail, title, @username, play/pause, next and a thin
 * progress line. Tapping the body opens the full player.
 */
@Composable
internal fun MiniPlayer(
    track: ListenTrack,
    playing: Boolean,
    /** The queue is waiting at its end for the next page: nothing is audible yet. */
    waiting: Boolean,
    progress: Pair<Double, Double?>,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalStudioPalette.current
    val total = progress.second ?: track.durationS
    val fraction = if (total != null && total > 0) (progress.first / total).toFloat().coerceIn(0f, 1f) else 0f
    Column(modifier.background(p.surface).testTag(ListenTags.MINI)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(p.border)) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(p.accent))
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 56.dp)
                    .clickable(onClickLabel = ListenStrings.OPEN_PLAYER_HINT, role = Role.Button, onClick = onOpen)
                    .semantics(mergeDescendants = true) { contentDescription = "${track.title}, by ${track.handle}" },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Thumb(track, Modifier.size(44.dp))
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(track.title, color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.handle, color = p.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            IconButton(onClick = onToggle, modifier = Modifier.size(48.dp).testTag(ListenTags.MINI_PLAY)) {
                PlayPauseIcon(playing, waiting, p.ink, iconSize = 24.dp)
            }
            IconButton(onClick = onNext, modifier = Modifier.size(48.dp).testTag(ListenTags.MINI_NEXT)) {
                Icon(Icons.Filled.SkipNext, ListenStrings.NEXT, tint = p.ink)
            }
        }
    }
}

/**
 * Play/pause glyph. While a playing queue waits for its next page nothing is audible, so a
 * spinner shows instead of the Pause glyph; the control still pauses and keeps its label.
 */
@Composable
internal fun PlayPauseIcon(playing: Boolean, waiting: Boolean, tint: Color, iconSize: Dp) {
    val label = if (playing) ListenStrings.PAUSE else ListenStrings.PLAY
    if (playing && waiting) {
        CircularProgressIndicator(
            color = tint, strokeWidth = 2.dp,
            modifier = Modifier.size(iconSize * 0.8f).semantics { contentDescription = label },
        )
    } else {
        Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, label, tint = tint, modifier = Modifier.size(iconSize))
    }
}
