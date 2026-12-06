package com.handstrudel.social.invite

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.model.Video
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

// Server types and every user-facing string of invites and the intro tracker (1.0.2 #113;
// iOS `Social/InviteRewards.swift`, `Social/SignInView.swift`). Owner: growth. The strings sit
// here, next to the values they describe, so they can be unit-tested without the UI.

/** `my_invite()`: the caller's code and how many friends joined with it. */
@Serializable
data class InviteSummary(
    val code: String,
    @SerialName("friends_joined") val friendsJoined: Int,
    @SerialName("friends_rewarded") val friendsRewarded: Int,
    @SerialName("reward_limit") val rewardLimit: Int,
) {
    val url: String get() = InviteCode.url(code)

    val reachedLimit: Boolean get() = friendsRewarded >= rewardLimit

    /**
     * What the Invite button shares: the pitch, the code, and the link, as one string so that
     * Copy and every share target keep the URL.
     */
    val shareText: String
        get() {
            val pitch = if (reachedLimit) {
                "Play music with your hands on HandStrudel. Use my invite code $code when you sign up to get a week of HandStrudel+."
            } else {
                "Play music with your hands on HandStrudel. Use my invite code $code when you sign up and we both get a week of HandStrudel+."
            }
            return "$pitch $url"
        }

    /** "3 friends joined"; null before anyone has. */
    val joinedText: String?
        get() = when (friendsJoined) {
            0 -> null
            1 -> "1 friend joined"
            else -> "$friendsJoined friends joined"
        }

    /** The invite card's headline and body. */
    val headline: String
        get() = if (reachedLimit) "Invite friends to HandStrudel" else "Invite friends: you both get a week of HandStrudel+"

    val body: String
        get() = if (reachedLimit) {
            "You've earned the most invite rewards ($rewardLimit weeks). New friends still get their own week and still count as your intros."
        } else {
            "Free when a new friend signs up with your link and posts their first take."
        }

    /** Spoken form of the code: "Your invite code, A B C …". */
    val spokenCode: String get() = "Your invite code, ${code.toList().joinToString(" ")}"
}

/** `unseen_invite_rewards()`: a reward that landed and has not been celebrated yet. */
@Serializable
data class InviteCelebration(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    val role: String,
    @SerialName("friend_username") val friendUsername: String? = null,
    /** Raw timestamptz string. */
    @SerialName("expires_at") val expiresAt: String? = null,
) {
    val isInviter: Boolean get() = role == "inviter"

    val expiresAtInstant: Instant? get() = expiresAt?.let(Video::parseTimestamp)

    val message: String
        get() {
            val friend = friendUsername?.let { "@$it" }
            return if (isInviter) {
                "${friend ?: "Your friend"} posted their first take. You both get 7 days of HandStrudel+."
            } else {
                "Your first take is live. You and ${friend ?: "the friend who invited you"} each get 7 days of HandStrudel+."
            }
        }

    /** "Free until Dec 10, 2026 at 3:45 PM. …", or null without an expiry date. */
    fun expiryText(zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
        val expires = expiresAtInstant ?: return null
        return "Free until ${InviteText.abbreviatedDateTime(expires, zone, locale)}. It won't renew, and there's nothing to cancel."
    }
}

/** `my_intros()`: someone who joined with your invite (only you can list them). */
@Serializable
data class IntroPerson(
    @SerialName("user_id") @Serializable(with = UuidSerializer::class) val id: UUID,
    val username: String? = null,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_key") val avatarKey: String? = null,
    @SerialName("joined_at") val joinedAt: String,
    @SerialName("posted_first_take") val postedFirstTake: Boolean,
) {
    val status: String get() = if (postedFirstTake) "Posted their first take" else "Joined"

    /** "@username", or "New member" before they picked one. */
    val handle: String get() = username?.let { "@$it" } ?: "New member"

    /** The avatar placeholder's letter. */
    val initial: String get() = (username ?: "?").take(1).uppercase(Locale.ROOT)
}

/** `intro_stats(profile_id)`: a profile's public intro count and highest milestone badge. */
@Serializable
data class IntroStats(
    val intros: Int,
    val milestone: Int? = null,
    val badge: String? = null,
) {
    /** "Connector · 12 intros", or null before the first intro. */
    val badgeText: String?
        get() {
            val badge = badge ?: return null
            if (intros <= 0) return null
            return "$badge · $intros ${if (intros == 1) "intro" else "intros"}"
        }

    /** "You've introduced 7 people" */
    val headline: String
        get() = if (intros == 1) "You've introduced 1 person" else "You've introduced $intros people"

    /** The next badge to aim for, e.g. "3 more for the 10-intro badge". */
    val nextMilestoneText: String?
        get() {
            val next = MILESTONES.firstOrNull { it > intros } ?: return null
            return "${next - intros} more for the $next-intro badge"
        }

    companion object {
        val MILESTONES = listOf(1, 5, 10, 25)
    }
}

/** A `profiles` row offered when picking who introduced you by @username. */
@Serializable
data class IntroducerCandidate(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    val username: String,
    @SerialName("display_name") val displayName: String? = null,
    @SerialName("avatar_key") val avatarKey: String? = null,
)

/** `my_introducer()`: who introduced the caller. */
@Serializable
data class Introducer(
    @SerialName("user_id") @Serializable(with = UuidSerializer::class) val userId: UUID,
    val username: String? = null,
)

/** What `redeem_invite_code` answered. */
sealed interface InviteRedeemOutcome {
    data class Accepted(val inviter: String?, val inviterRewarded: Boolean) : InviteRedeemOutcome
    data class Rejected(val message: String) : InviteRedeemOutcome

    companion object {
        /** Turns the server's `{"ok": false, "reason": …}` into something a person can act on. */
        fun message(reason: String?): String = when (reason) {
            "not_found" -> "We couldn't find that invite code or account. Check it and try again."
            "self_invite" -> "That's your own invite code. Share it with a friend instead."
            "already_redeemed" -> "You've already used an invite code."
            "already_posted" -> "Invite codes need to be entered before your first post."
            else -> "Couldn't check that invite code. Try again."
        }

        /** The request itself failed. */
        const val REQUEST_FAILED = "Couldn't check that intro. Check your connection and try again."
    }
}

/** The two ways to answer "Did someone introduce you?" at sign-up (iOS `IntroducerEntry.Mode`). */
enum class IntroducerMode(val title: String) {
    CODE("Invite code"),
    USERNAME("@username");

    companion object {
        /** The section stays open once expanded, and whenever there is an answer in it. */
        fun isOpen(expanded: Boolean, code: String, picked: IntroducerCandidate?): Boolean =
            expanded || code.isNotEmpty() || picked != null
    }
}

/** The fixed copy of the invite screens. */
object InviteText {
    const val ALERT_TITLE = "Invite"
    const val INVITE_BUTTON = "Invite"
    const val INTROS_FOOTNOTE = "Only you can see who joined through you. Others see your intro count and badge."

    // Sign-up (iOS `IntroducerEntry`, `ProfileSetupView.finish`).
    const val ENTRY_TOGGLE = "Did someone introduce you?"
    const val ENTRY_HEADER = "Who introduced you?"
    const val MODE_CODE = "Invite code"
    const val MODE_USERNAME = "@username"
    const val CODE_PLACEHOLDER = "Invite code"
    const val SEARCH_PLACEHOLDER = "Search @username"
    const val CHANGE = "Change"
    const val ENTRY_FOOTER =
        "When you post your first take, you and your friend each get 7 days of HandStrudel+, free. Optional: leave it empty to skip."
    const val REJECTION_SUFFIX = " Clear it to continue without it."

    // Reward sheet (iOS `InviteRewardSheet`).
    const val REWARD_TITLE = "A week of HandStrudel+ is yours"
    const val REWARD_DONE = "Start playing"

    /** Shown when a signed-out (or not yet set up) person opens an invite-only link. */
    fun savedNotice(code: String): String =
        "Invite code $code saved. Create an account and post your first take: you and your friend each get 7 days of HandStrudel+."

    /** Shown when a set-up account opened an invite link and the server accepted it. */
    fun acceptedMessage(inviter: String?, inviterRewarded: Boolean): String {
        val with = inviter?.let { " with @$it" } ?: ""
        return if (inviterRewarded) {
            "You're in$with. Post your first take and you each get 7 days of HandStrudel+."
        } else {
            "You're in$with. Post your first take to get 7 days of HandStrudel+. Your friend has already earned the most invite rewards, but you still count as their intro."
        }
    }

    fun introducedBy(username: String): String = "Introduced by @$username"

    fun introducedByHint(username: String): String = "Only you and @$username can see this."

    fun showAll(count: Int): String = "Show all $count"

    /** Foundation `date.formatted(date: .abbreviated, time: .shortened)` in en: "Nov 28, 2026 at 2:22 PM". */
    fun abbreviatedDateTime(instant: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val local = instant.atZone(zone)
        val date = DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(local)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(local)
        return "$date at $time"
    }
}
