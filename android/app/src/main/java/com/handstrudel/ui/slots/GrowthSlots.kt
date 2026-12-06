package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.invite.InviteRootHost
import com.handstrudel.ui.social.replies.LocalReplySlotPlacement
import com.handstrudel.ui.social.replies.replyButtonIsProminent
import java.util.UUID

/**
 * Places in other owners' screens where growth's 1.0.2 features appear (seam S2,
 * docs/android-1.0.2-parity.md 3.2). Owner: growth, which fills the bodies by delegating to its
 * own files. The signatures are frozen.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` / `LocalAppNavigator` / growth's own holder, and never throws.
 * Without a configured backend (`GrowthServices.current == null`) every slot is empty and
 * [ShareMenu] and [shareUrl] behave as 1.0.1.
 */
object GrowthSlots {
    // Replies and challenges (#116). Callers: discovery's feed files and sound page; discovery
    // places these calls itself.

    /**
     * "Reply to @user" credit; nothing when the post is not a reply. Loads the parent, then [onOpenParent].
     *
     * iOS draws it caption-sized in the media accent on the feed, where a parent that can't be
     * opened is explained with a notice, and as a 44 pt accent row on the post detail. No
     * caller has to say which: the credit is the feed's in the app's main window and the post
     * detail's inside a sheet. A caller that wants to be explicit provides
     * [LocalReplySlotPlacement] around the call.
     */
    @Composable
    fun ReplyCredit(video: Video, modifier: Modifier = Modifier, onOpenParent: (Video) -> Unit) {
        com.handstrudel.ui.social.replies.ReplyCredit(video, modifier, onOpenParent)
    }

    /** "N takes in reply" on a feed cell; nothing at 0. */
    @Composable
    fun ReplyCount(video: Video, modifier: Modifier = Modifier, onOpen: () -> Unit) {
        com.handstrudel.ui.social.replies.ReplyCount(video, modifier, onOpen)
    }

    /**
     * "Reply with a take"; nothing when `ReplyTakeRequest.from(video)` is null. Calls [onStart]
     * with `PerformanceStart.Reply`; the caller closes its sheet and starts it.
     *
     * The post detail's full accent button, unless the caller provides
     * `LocalReplySlotPlacement provides ReplySlotPlacement.SoundPage` around the call: then it
     * is the sound page's outlined button with the hint "Opens this sound and posts your next
     * take as a reply" (iOS `SoundPageView`).
     */
    @Composable
    fun ReplyWithTakeButton(video: Video, modifier: Modifier = Modifier, onStart: (PerformanceStart) -> Unit) {
        // TODO(discovery): ui/social/sound/SoundPageScreen.kt (Actions) calls this slot between
        // its outlined buttons without saying it is the sound page, so it still gets the accent
        // button and no hint. Wrap that call in
        // CompositionLocalProvider(LocalReplySlotPlacement provides ReplySlotPlacement.SoundPage) { … }.
        com.handstrudel.ui.social.replies.ReplyWithTakeButton(
            video, modifier,
            prominent = replyButtonIsProminent(LocalReplySlotPlacement.current),
            onStart = onStart,
        )
    }

    /** Strip of replies on the post detail. [onOpen] gets the tapped reply and the loaded list. */
    @Composable
    fun ReplyStrip(video: Video, modifier: Modifier = Modifier, onOpen: (Video, List<Video>) -> Unit) {
        com.handstrudel.ui.social.replies.ReplyStrip(video, modifier, onOpen)
    }

    /** "You've been challenged" card on a post opened from a challenge link. */
    @Composable
    fun ChallengeCard(video: Video, modifier: Modifier = Modifier, onStart: (PerformanceStart) -> Unit) {
        com.handstrudel.ui.social.replies.ChallengeCard(video, modifier, onStart)
    }

    /**
     * Wraps a share control. Default: [anchor] gets [onShareVideo] as its click (1.0.1
     * behaviour). Growth: the click opens a menu with "Share video" and, when the post can be
     * replied to, "Challenge a friend". [tag] is `feed-share` or `performance-share-menu`.
     */
    @Composable
    fun ShareMenu(
        video: Video,
        tag: String,
        onShareVideo: () -> Unit,
        anchor: @Composable (onClick: () -> Unit) -> Unit,
    ) {
        com.handstrudel.ui.social.replies.ShareMenu(video, tag, onShareVideo, anchor)
    }

    /** URL used by "Share video". Growth adds `&invite=<CODE>` for the viewer's own posts under the limit. */
    fun shareUrl(video: Video): String = GrowthServices.current?.invites?.shareUrl(video) ?: video.watchUrl

    /** Public profile: the intro badge chip. Caller: discovery's `PublicCreatorScreen.kt`. */
    @Composable
    fun PublicIntroBadge(userId: UUID, modifier: Modifier = Modifier) {
        com.handstrudel.ui.social.invite.PublicIntroBadge(userId, modifier)
    }

    // Callers below are stage's files; the calls are already placed and must not move.

    /**
     * Composer toggle "Reply to @user" (iOS id `post-as-reply`), above "Allow comments";
     * nothing when [replyTo] is null (`ui/capture/PostComposerSheet.kt`).
     */
    @Composable
    fun PostAsReplyToggle(replyTo: ReplyTarget?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        com.handstrudel.ui.social.replies.PostAsReplyToggle(replyTo, checked, enabled, onChange)
    }

    /**
     * Stage overlay pill "Replying to @user" with its cancel button, under the backing controls
     * (`ui/capture/StageOverlays.kt`). The caller only shows it while nothing is being recorded;
     * the slot reads `LocalAppNavigator.current.replyTarget` and renders nothing when it is null.
     */
    @Composable
    fun ReplyingToPill(modifier: Modifier = Modifier) {
        com.handstrudel.ui.social.replies.ReplyingToPill(modifier)
    }

    /**
     * Private drafts, published row, after "View post": "Challenge a friend"
     * (iOS id `draft-challenge-friend`; `ui/capture/DraftEditor.kt`).
     */
    @Composable
    fun DraftChallengeButton(videoId: UUID, modifier: Modifier = Modifier) {
        com.handstrudel.ui.social.replies.DraftChallengeButton(videoId, modifier)
    }

    /**
     * Root of `HandStrudelApp`, composed for the whole life of the UI: the Invite alert, the
     * reward sheet, refresh on foreground, the moderator check.
     */
    @Composable
    fun RootHost() {
        InviteRootHost()
    }
}
