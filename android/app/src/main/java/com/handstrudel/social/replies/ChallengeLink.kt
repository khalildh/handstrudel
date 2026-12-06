package com.handstrudel.social.replies

import com.handstrudel.social.SocialConfig
import com.handstrudel.social.model.Video
import java.util.Locale
import java.util.UUID

/**
 * iOS `ChallengeLink` (`Social/TakeReplies.swift`): "Challenge a friend" shares the post's
 * universal link plus a marker that opens the reply recorder (1.0.2 #116). Owner: growth.
 */
object ChallengeLink {
    /** `https://handstrudel.com/watch?v=<uuid lowercase>&reply=1` */
    fun url(videoId: UUID): String = "${SocialConfig.WATCH_URL}?v=${videoId.toString().lowercase(Locale.ROOT)}&reply=1"

    /** "I challenge you to answer this on Marimba with your own take on HandStrudel" */
    fun message(video: Video): String {
        val sound = video.soundSetup?.instrumentName?.let { " on $it" } ?: ""
        return "I challenge you to answer this$sound with your own take on HandStrudel"
    }

    /** The private-drafts button has no post at hand, so no sound name (iOS `RecordingDraftsView`). */
    const val DRAFT_MESSAGE = "I challenge you to answer this with your own take on HandStrudel"

    /**
     * What Android puts in the share intent: iOS hands the share sheet the message and the URL
     * as two items; a `text/plain` share carries one string, so they are joined like the invite
     * share text (pitch, a space, the link).
     */
    fun shareText(message: String, videoId: UUID): String = "$message ${url(videoId)}"
}

/** The copy of replies and challenges, kept next to the values it describes (unit-tested). */
object ReplyText {
    const val REPLY_WITH_TAKE = "Reply with a take"
    const val CHALLENGE_FRIEND = "Challenge a friend"
    const val SHARE_VIDEO = "Share video"
    const val CHALLENGED_TITLE = "You've been challenged"
    const val CHALLENGE_NO_SOUND = "This post doesn't share a playable sound, so it can't be answered with a take."
    const val REPLY_CREDIT_HINT = "Opens the post this take answers"
    const val REPLY_COUNT_HINT = "Opens this post with its replies"
    const val REPLY_SOUND_HINT = "Opens this sound and posts your next take as a reply"

    /** The feed's notices when the post a take answers can't be opened (the ones "Inspired by" shows). */
    const val PARENT_UNAVAILABLE = "The original performance is unavailable."
    const val PARENT_FAILED = "Couldn't open the original performance."
    const val STOP_REPLYING = "Stop replying"

    /** "Reply to @user": the credit on a reply and the composer's toggle. */
    fun replyTo(username: String): String = "Reply to @$username"

    fun replyingTo(username: String): String = "Replying to @$username"

    fun challengeBody(username: String?): String =
        "Play @${username ?: "this creator"}'s sound and post your take as a reply."

    /** "1 take in reply" / "12 takes in reply" (iOS `count.formatted()`: grouped digits). */
    fun takesInReply(count: Int, locale: Locale = Locale.getDefault()): String =
        if (count == 1) "1 take in reply" else "${String.format(locale, "%,d", count)} takes in reply"

    /** The strip's title counts whichever is larger: the post's counter or the loaded replies. */
    fun stripTitle(replyCount: Int?, loaded: Int, locale: Locale = Locale.getDefault()): String =
        takesInReply(maxOf(replyCount ?: 0, loaded), locale)

    /** The feed cell's line; null when the post has no replies. */
    fun feedReplyCount(replyCount: Int?, locale: Locale = Locale.getDefault()): String? {
        val count = replyCount ?: return null
        if (count <= 0) return null
        return takesInReply(count, locale)
    }

    fun tileCaption(username: String?): String = "@${username ?: "creator"}"

    fun tileLabel(username: String?): String = "Take by @${username ?: "creator"}"
}
