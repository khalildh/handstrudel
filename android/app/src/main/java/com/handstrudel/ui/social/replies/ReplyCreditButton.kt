package com.handstrudel.ui.social.replies

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * iOS `ReplyCreditButton` (`Social/TakeReplies.swift`): the "Reply to @handle" credit shown on
 * a reply wherever a post's details appear (1.0.2 #116). Owner: growth.
 */
@Composable
fun ReplyCreditButton(
    username: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LocalStudioPalette.current.accent,
    fontSize: TextUnit = 15.sp,
    minHeight: Dp = 44.dp,
    enabled: Boolean = true,
) {
    Row(
        modifier.heightIn(min = minHeight)
            // iOS hint "Opens the post this take answers".
            .clickable(enabled = enabled, onClickLabel = "open the post this take answers", role = Role.Button, onClick = onClick)
            .testTag("reply-credit"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Outlined.Reply, null, tint = color, modifier = Modifier.size((fontSize.value + 2).dp))
        Spacer(Modifier.width(4.dp))
        Text(
            ReplyText.replyTo(username), color = color, fontSize = fontSize, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * `GrowthSlots.ReplyCredit`: nothing unless the post is a reply with a known parent author.
 * Tapping loads the parent post, then hands it to [onOpenParent].
 *
 * It draws in the post detail's style (accent, 15 sp, 44 dp row). A caller that draws over
 * video asks for the compact style the Compose way, by providing a small text style: the feed
 * cell wraps the call in `ProvideTextStyle(TextStyle(fontSize = 12.sp))` and gets the iOS feed
 * look (caption size, media accent, or its own `LocalContentColor` when it provides one).
 *
 * A parent that is gone or didn't load: the feed says so with the notices it shows for
 * "Inspired by" (iOS `openSource`); the post detail stays as it is (iOS `try?`).
 */
@Composable
fun ReplyCredit(video: Video, modifier: Modifier = Modifier, onOpenParent: (Video) -> Unit) {
    val parentId = video.replyToId ?: return
    val username = video.replyToUsername ?: return
    val feed = GrowthServices.current?.social?.feed ?: return
    val navigator = LocalAppNavigator.current
    val scope = rememberCoroutineScope()
    var loading by remember(video.id) { mutableStateOf(false) }
    val palette = LocalStudioPalette.current
    val compactSize = LocalTextStyle.current.fontSize.takeIf { it.isSpecified && it.value < 15f }
    val color = if (compactSize == null) palette.accent
    else LocalContentColor.current.takeUnless { it == Color.Black || it == Color.Unspecified } ?: palette.mediaAccent
    ReplyCreditButton(
        username = username,
        modifier = modifier,
        color = color,
        fontSize = compactSize ?: 15.sp,
        minHeight = if (compactSize != null) 28.dp else 44.dp,
        enabled = !loading,
        onClick = {
            loading = true
            scope.launch {
                try {
                    val parent = feed.video(parentId)
                    when {
                        parent != null -> onOpenParent(parent)
                        compactSize != null -> navigator.showNotice(ReplyText.PARENT_UNAVAILABLE, 2500)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (compactSize != null) navigator.showNotice(ReplyText.PARENT_FAILED, 2500)
                } finally {
                    loading = false
                }
            }
        },
    )
}

/**
 * `GrowthSlots.ReplyCount`: "N takes in reply" on a feed cell (iOS `feed-reply-count`); nothing
 * when the post has no replies. White on video, like iOS.
 */
@Composable
fun ReplyCount(video: Video, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val text = ReplyText.feedReplyCount(video.replyCount) ?: return
    val color = Color.White.copy(alpha = 0.9f)
    Row(
        modifier.heightIn(min = 28.dp)
            // iOS hint "Opens this post with its replies".
            .clickable(onClickLabel = "open this post with its replies", role = Role.Button, onClick = onOpen)
            .padding(vertical = 4.dp).testTag("feed-reply-count"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(StudioIcons.SquareStack, null, tint = color, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * "Reply with a take" (iOS `reply-with-take`): nothing when the post has no playable sound or
 * no username. [onStart] gets `PerformanceStart.Reply`; the caller pauses and closes its sheet,
 * then starts it. [prominent] is the post detail's full-width accent button (iOS
 * `StudioActionStyle`); false is the sound page's outlined one (iOS `ProfileActionStyle`), which
 * also carries the sound page's hint.
 */
@Composable
fun ReplyWithTakeButton(
    video: Video,
    modifier: Modifier = Modifier,
    prominent: Boolean = true,
    tag: String = "reply-with-take",
    onStart: (PerformanceStart) -> Unit,
) {
    val request = ReplyTakeRequest.from(video) ?: return
    val start = { onStart(PerformanceStart.Reply(request)) }
    if (prominent) {
        StudioActionButton(ReplyText.REPLY_WITH_TAKE, onClick = start, modifier = modifier.testTag(tag), icon = Icons.AutoMirrored.Outlined.Reply)
    } else {
        ProfileActionButton(
            ReplyText.REPLY_WITH_TAKE, onClick = start, icon = Icons.AutoMirrored.Outlined.Reply,
            // iOS hint "Opens this sound and posts your next take as a reply".
            modifier = modifier.testTag(tag).semantics { onClick(label = "open this sound and post your next take as a reply") { start(); true } },
        )
    }
}
