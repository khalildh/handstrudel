package com.handstrudel.ui.social.replies

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.CancellationException

/**
 * iOS `ReplyStrip` (`Social/TakeReplies.swift`): the horizontal strip of the takes that
 * answered a post (1.0.2 #116). Owner: growth. Tapping one asks the host to play it ([onOpen]
 * gets the tapped reply and the loaded list), so the host can pause its own clip first.
 */
@Composable
fun ReplyStrip(video: Video, modifier: Modifier = Modifier, onOpen: (Video, List<Video>) -> Unit) {
    val service = GrowthServices.current?.replies ?: return
    val p = LocalStudioPalette.current
    var replies by remember(video.id) { mutableStateOf<List<Video>>(emptyList()) }
    var loaded by remember(video.id) { mutableStateOf(false) }
    LaunchedEffect(video.id) {
        val rows = try {
            service.replies(video.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        replies = rows
        loaded = true
    }

    Column(modifier.fillMaxWidth().testTag("reply-strip"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            ReplyText.stripTitle(video.replyCount, replies.size), color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("reply-count"),
        )
        LazyRow(Modifier.fillMaxWidth().height(132.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(replies, key = { it.id }) { reply ->
                Column(
                    // The tag goes first: semantics set after `clearAndSetSemantics` on the same node are dropped.
                    Modifier.width(72.dp).testTag("reply-clip")
                        .clickable(role = Role.Button) { onOpen(reply, replies) }
                        .clearAndSetSemantics { contentDescription = ReplyText.tileLabel(reply.username) },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier.size(width = 72.dp, height = 108.dp).clip(RoundedCornerShape(9.dp)).background(p.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(StudioIcons.Waveform, null, tint = p.accent, modifier = Modifier.size(22.dp))
                        AsyncImage(model = reply.thumbUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Text(
                        ReplyText.tileCaption(reply.username), color = p.ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!loaded) {
                item(key = "loading") {
                    Box(Modifier.size(width = 72.dp, height = 112.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = p.accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    }
                }
            }
        }
    }
}
