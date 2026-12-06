package com.handstrudel.ui.social.replies

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.theme.StudioIcons

/**
 * iOS `ReplyingToPill` (`Social/TakeReplies.swift`): the pill on the stage while the next take
 * will be posted as a reply (1.0.2 #116). Owner: growth. White on a 62 % black capsule, with
 * the ✕ that turns the session back into an ordinary one.
 */
@Composable
fun ReplyingToPill(target: ReplyTarget, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.62f)).testTag("replying-to"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false).heightIn(min = 44.dp).padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.Reply, null, tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                ReplyText.replyingTo(target.username), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClick = onCancel)
                .semantics { contentDescription = ReplyText.STOP_REPLYING }
                .testTag("cancel-reply"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(StudioIcons.XMark, null, tint = Color.White, modifier = Modifier.size(13.dp))
        }
    }
}

/**
 * `GrowthSlots.ReplyingToPill`: reads the running session's reply target from the navigator
 * and renders nothing without one. The caller (the stage overlay) only shows it while nothing
 * is being counted in, recorded or saved.
 */
@Composable
fun ReplyingToPill(modifier: Modifier = Modifier) {
    val navigator = LocalAppNavigator.current
    val target by navigator.replyTarget.collectAsState()
    target?.let { ReplyingToPill(it, onCancel = { navigator.cancelReply() }, modifier = modifier) }
}
