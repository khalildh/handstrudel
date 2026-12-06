package com.handstrudel.ui.social.replies

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.outlined.SportsScore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.theme.LocalStudioPalette

/**
 * iOS `ChallengeCard` (`Social/TakeReplies.swift`): shown on a post opened from a "Challenge a
 * friend" link, with the reply recorder one tap away (1.0.2 #116). Owner: growth.
 *
 * A post without a playable sound (or without a username) can't be answered with a take: the
 * card says so and has no button. [onStart] gets `PerformanceStart.Reply`; the caller pauses,
 * closes its sheet and starts it.
 */
@Composable
fun ChallengeCard(video: Video, modifier: Modifier = Modifier, onStart: (PerformanceStart) -> Unit) {
    val p = LocalStudioPalette.current
    val request = ReplyTakeRequest.from(video)
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.surface).padding(14.dp).testTag("challenge-card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.SportsScore, null, tint = p.ink, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(ReplyText.CHALLENGED_TITLE, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            if (request == null) ReplyText.CHALLENGE_NO_SOUND else ReplyText.challengeBody(video.username),
            color = p.muted, fontSize = 15.sp, lineHeight = 20.sp,
        )
        if (request != null) {
            StudioActionButton(
                ReplyText.REPLY_WITH_TAKE, onClick = { onStart(PerformanceStart.Reply(request)) },
                modifier = Modifier.testTag("challenge-reply-with-take"), icon = Icons.AutoMirrored.Filled.Reply,
            )
        }
    }
}
