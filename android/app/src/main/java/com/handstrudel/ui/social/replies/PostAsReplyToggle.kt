package com.handstrudel.ui.social.replies

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * The composer's "Reply to @user" toggle (iOS `PostComposerView`, id `post-as-reply`; 1.0.2
 * #116). Owner: growth. Nothing when the draft was not recorded as a reply. Drawn like the
 * composer's other switch rows ("Allow comments"): a 15 sp label and the iOS-style switch.
 */
@Composable
fun PostAsReplyToggle(replyTo: ReplyTarget?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    replyTo ?: return
    val palette = LocalStudioPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Outlined.Reply, null, tint = palette.ink, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            ReplyText.replyTo(replyTo.username), fontSize = 15.sp, color = palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IosSwitch(checked, onChange, enabled = enabled, modifier = Modifier.testTag("post-as-reply"))
    }
}
