package com.handstrudel.ui.social.replies

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SportsScore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.handstrudel.app.Funnel
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ChallengeLink
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.ui.social.StudioActionButton
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * What to run when the share chooser reports a picked target. The chooser only reports a pick:
 * a share sheet closed without one says nothing, so its callback could never be collected.
 * Only the newest share is kept, which drops the callback of any earlier one (the viewer has
 * to close a chooser before another share can start, so an earlier one was given up).
 */
internal class PendingShares {
    private var pending: Pair<String, () -> Unit>? = null

    /** Remembers [onShared] for a share that is about to start; returns the token to send along. */
    @Synchronized fun begin(onShared: () -> Unit): String {
        val token = UUID.randomUUID().toString()
        pending = token to onShared
        return token
    }

    /** The share with [token] did not start (no share target): forget it. */
    @Synchronized fun cancel(token: String) {
        if (pending?.first == token) pending = null
    }

    /**
     * A target was picked for the share with [token]: runs its callback, once. False, and
     * nothing runs, for a token that is not the newest share's or was already used.
     */
    fun complete(token: String?): Boolean {
        val onShared = take(token) ?: return false
        onShared()
        return true
    }

    @Synchronized private fun take(token: String?): (() -> Unit)? {
        val (expected, onShared) = pending ?: return null
        if (token != expected) return null
        pending = null
        return onShared
    }
}

/**
 * Shares a line of text through the system chooser and reports back only once the viewer picked
 * a target, like the completion handler of the iOS activity sheet (`ShareSheet`). Same
 * mechanism as discovery's `VideoShareSheet`, with its own broadcast action.
 */
internal object ChallengeShare {
    private const val ACTION = "com.handstrudel.social.CHALLENGE_SHARE_CHOSEN"
    private const val EXTRA_TOKEN = "token"
    private val pending = PendingShares()
    @Volatile private var registered = false

    fun share(context: Context, text: String, onShared: () -> Unit) {
        val app = context.applicationContext
        register(app)
        val token = pending.begin(onShared)
        val callback = PendingIntent.getBroadcast(
            app, token.hashCode(),
            Intent(ACTION).setPackage(app.packageName).putExtra(EXTRA_TOKEN, token),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            context.startActivity(Intent.createChooser(send, null, callback.intentSender).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // No share target at all: nothing was shared, so nothing is recorded.
            pending.cancel(token)
        }
    }

    private fun register(app: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    pending.complete(intent.getStringExtra(EXTRA_TOKEN))
                }
            }, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
    }
}

/**
 * A challenge share of a post was completed: `challenge_link_shared`, and one more share on the
 * post's counter (`record_video_share`; a failure is ignored, like iOS `try?`).
 */
internal fun challengeShared(videoId: UUID, scope: CoroutineScope, recordShare: suspend (UUID) -> Unit) {
    Funnel.challengeLinkShared()
    scope.launch {
        try {
            recordShare(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}

/**
 * iOS `ChallengeShareSheet`: shares "I challenge you to answer this on <sound> with your own
 * take on HandStrudel" and the post's challenge link. A completed share counts as a share of
 * the post ([challengeShared]).
 */
internal fun shareChallenge(context: Context, video: Video) {
    val growth = GrowthServices.current ?: return
    ChallengeShare.share(context, ChallengeLink.shareText(ChallengeLink.message(video), video.id)) {
        challengeShared(video.id, growth.social.scope) { growth.social.feed.recordShare(it) }
    }
}

/** The feed rail's share glyph already carries this identifier, so the wrapper adds none. */
internal const val FEED_SHARE_TAG = "feed-share"

/**
 * `GrowthSlots.ShareMenu`: wraps a share control (1.0.2 #116). Owner: growth.
 *
 * A post that can't be answered with a take keeps the 1.0.1 behaviour: [anchor]'s click shares
 * the video. Otherwise the click opens the iOS menu: "Share video" and "Challenge a friend".
 * [tag] is `feed-share` on the feed rail, where the glyph already carries the identifier, and
 * `performance-share-menu` on the post detail, where iOS puts it on the menu only.
 */
@Composable
fun ShareMenu(
    video: Video,
    tag: String,
    onShareVideo: () -> Unit,
    anchor: @Composable (onClick: () -> Unit) -> Unit,
) {
    if (GrowthServices.current == null || ReplyTakeRequest.from(video) == null) {
        anchor(onShareVideo)
        return
    }
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box(if (tag == FEED_SHARE_TAG) Modifier else Modifier.testTag(tag)) {
        anchor { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(ReplyText.SHARE_VIDEO) },
                leadingIcon = { Icon(StudioIcons.SquareAndArrowUp, null, modifier = Modifier.size(20.dp)) },
                onClick = { open = false; onShareVideo() },
                modifier = Modifier.testTag("share-video"),
            )
            DropdownMenuItem(
                text = { Text(ReplyText.CHALLENGE_FRIEND) },
                leadingIcon = { Icon(Icons.Outlined.SportsScore, null, modifier = Modifier.size(20.dp)) },
                onClick = { open = false; shareChallenge(context, video) },
                modifier = Modifier.testTag("challenge-friend"),
            )
        }
    }
}

/**
 * `GrowthSlots.DraftChallengeButton`: "Challenge a friend" on a published private draft (iOS
 * `draft-challenge-friend`, `Views/RecordingDraftsView.swift`). The draft only knows the post's
 * id, so the message names no sound and the share is not counted on the post (the iOS sheet
 * there has no completion handler).
 */
@Composable
fun DraftChallengeButton(videoId: UUID, modifier: Modifier = Modifier) {
    if (GrowthServices.current == null) return
    val context = LocalContext.current
    StudioActionButton(
        ReplyText.CHALLENGE_FRIEND,
        onClick = {
            ChallengeShare.share(context, ChallengeLink.shareText(ChallengeLink.DRAFT_MESSAGE, videoId)) { Funnel.challengeLinkShared() }
        },
        modifier = modifier.testTag("draft-challenge-friend"),
        icon = Icons.Outlined.SportsScore,
    )
}
