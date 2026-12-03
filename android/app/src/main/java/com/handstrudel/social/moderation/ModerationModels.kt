package com.handstrudel.social.moderation

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.model.Video
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

// Admin moderation types and copy (1.0.2 #119; iOS `Social/ModerationService.swift` and the
// strings of `Social/ModerationView.swift`). Owner: growth. Pure JVM so the strings and the
// button rules are unit-tested without the UI.

/** One reported or moderated post or comment in the admin queue (`moderation_queue`). */
@Serializable
data class ModerationItem(
    @SerialName("target_kind") val kind: Kind,
    @SerialName("target_id") @Serializable(with = UuidSerializer::class) val targetId: UUID,
    @SerialName("video_id") @Serializable(with = UuidSerializer::class) val videoId: UUID,
    @SerialName("author_id") @Serializable(with = UuidSerializer::class) val authorId: UUID,
    @SerialName("author_username") val authorUsername: String? = null,
    @SerialName("author_banned") val authorBanned: Boolean,
    val body: String = "",
    @SerialName("thumb_key") val thumbKey: String = "",
    @SerialName("video_key") val videoKey: String = "",
    /** Raw timestamptz string. */
    @SerialName("created_at") val createdAt: String,
    @SerialName("open_reports") val openReports: Int,
    @SerialName("total_reports") val totalReports: Int,
    val reasons: List<String> = emptyList(),
    @SerialName("last_reported_at") val lastReportedAt: String? = null,
    val state: State,
) {
    @Serializable
    enum class Kind(val raw: String) {
        @SerialName("post") POST("post"),
        @SerialName("comment") COMMENT("comment"),
    }

    @Serializable
    enum class State(val title: String) {
        @SerialName("visible") VISIBLE("Visible"),
        @SerialName("auto_hidden") AUTO_HIDDEN("Auto-hidden"),
        @SerialName("admin_hidden") ADMIN_HIDDEN("Hidden by admin"),
        @SerialName("banned") BANNED("Hidden by ban");

        val isHidden: Boolean get() = this != VISIBLE
    }

    /** "post-<uuid>" */
    val id: String get() = "${kind.raw}-${targetId.toString().lowercase(Locale.ROOT)}"

    val author: String get() = authorUsername?.let { "@$it" } ?: "Deleted account"

    val createdAtInstant: Instant? get() = Video.parseTimestamp(createdAt)

    /** "post" / "comment" */
    val noun: String get() = kind.raw

    /** The row's and the detail's kind caption. */
    val kindLabel: String get() = if (kind == Kind.POST) "POST" else "COMMENT"

    /** The detail panel's caption above the text. */
    val bodyLabel: String get() = if (kind == Kind.POST) "CAPTION" else "COMMENT"

    val bodyText: String get() = body.ifEmpty { ModerationText.NO_CAPTION }

    /** The queue row's author line. */
    val authorLine: String get() = author + if (authorBanned) " · banned" else ""

    /** The detail's Author fact. */
    val authorFact: String get() = author + if (authorBanned) " (banned)" else ""

    val reportsFact: String get() = "$openReports open of $totalReports"

    /** "2 open reports · spam, harassment" or "1 reviewed report". */
    val reportSummary: String
        get() {
            val count = if (openReports > 0) "$openReports open" else "$totalReports reviewed"
            val noun = if ((if (openReports > 0) openReports else totalReports) == 1) "report" else "reports"
            val reasons = if (reasons.isEmpty()) "" else " · " + reasons.joinToString(", ")
            return "$count $noun$reasons"
        }

    val detailTitle: String get() = if (kind == Kind.POST) "Reported post" else "Reported comment"

    /** Visible posts still play through the public worker if signed URLs aren't available. */
    val publicThumbUrl: String? get() = if (state == State.VISIBLE && thumbKey.isNotEmpty()) SocialConfig.mediaUrl(thumbKey) else null
    val publicVideoUrl: String? get() = if (state == State.VISIBLE && videoKey.isNotEmpty()) SocialConfig.mediaUrl(videoKey) else null

    /** The action buttons the detail shows, top to bottom. */
    val actions: List<ModerationAction>
        get() = buildList {
            if (state.isHidden) add(ModerationAction.RESTORE)
            if (state != State.ADMIN_HIDDEN && state != State.BANNED) add(ModerationAction.HIDE)
            if (openReports > 0) add(ModerationAction.DISMISS)
            add(if (authorBanned) ModerationAction.UNBAN else ModerationAction.BAN)
        }

    /** Restore can't work while the author is banned (the server answers AUTHOR_BANNED). */
    fun isEnabled(action: ModerationAction): Boolean = !(action == ModerationAction.RESTORE && authorBanned)

    /** "Unban the author to restore their posts and comments." */
    val showsUnbanHint: Boolean get() = authorBanned && state.isHidden
}

@Serializable
data class ModerationReport(
    @SerialName("reporter_username") val reporterUsername: String? = null,
    val reason: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("reviewed_at") val reviewedAt: String? = null,
) {
    val id: String get() = "${reporterUsername ?: "?"}-$reason-$createdAt"

    val reporter: String get() = reporterUsername?.let { "@$it" } ?: "Deleted account"

    /** Foundation `reason.capitalized`: every word starts with a capital, the rest is lowercase. */
    val reasonTitle: String get() = ModerationText.capitalized(reason)

    val createdAtInstant: Instant? get() = Video.parseTimestamp(createdAt)

    val isReviewed: Boolean get() = reviewedAt != null
}

@Serializable
data class ModerationLogEntry(
    val id: Long,
    @SerialName("admin_username") val adminUsername: String? = null,
    val action: String,
    @SerialName("target_kind") val targetKind: String,
    @SerialName("target_id") @Serializable(with = UuidSerializer::class) val targetId: UUID,
    @SerialName("target_username") val targetUsername: String? = null,
    val note: String? = null,
    @SerialName("created_at") val createdAt: String,
) {
    /** "hid a post by @someone" */
    val summary: String
        get() {
            val verb = when (action) {
                "hide" -> "hid"
                "restore" -> "restored"
                "dismiss" -> "dismissed reports on"
                "ban" -> "banned"
                "unban" -> "unbanned"
                else -> action
            }
            val who = targetUsername?.let { "@$it" } ?: "a deleted account"
            return if (targetKind == "user") "$verb $who" else "$verb a $targetKind by $who"
        }

    /** "@admin hid a post by @someone" */
    val line: String get() = "${adminUsername?.let { "@$it" } ?: "An admin"} $summary"

    val createdAtInstant: Instant? get() = Video.parseTimestamp(createdAt)
}

/** Signed URLs that play a post even while hidden (Edge Function `moderation-media`). */
@Serializable
data class ModerationMedia(val video: String, val thumb: String)

enum class ModerationFilter(val raw: String, val title: String) {
    OPEN("open", "Open"),
    HIDDEN("hidden", "Hidden"),
    ALL("all", "All"),
}

enum class ModerationSort(val raw: String, val title: String) {
    NEWEST("newest", "Newest reports"),
    MOST("most", "Most reported");

    val label: String get() = "Sort: $title"
}

enum class ModerationAction(val raw: String) {
    HIDE("hide"), RESTORE("restore"), DISMISS("dismiss"), BAN("ban"), UNBAN("unban");

    /** The RPC behind the action. */
    val rpc: String
        get() = when (this) {
            HIDE -> "moderation_hide"
            RESTORE -> "moderation_restore"
            DISMISS -> "moderation_dismiss_reports"
            BAN -> "moderation_ban_user"
            UNBAN -> "moderation_unban_user"
        }

    /** Ban and unban act on the author's account; the others on the post or comment. */
    val targetsUser: Boolean get() = this == BAN || this == UNBAN

    /** iOS `role: .destructive` on the confirmation button. */
    val isDestructive: Boolean get() = this == BAN || this == HIDE

    /** The button in the Actions panel. */
    fun title(item: ModerationItem): String = when (this) {
        RESTORE -> "Restore ${item.noun}"
        HIDE -> "Hide ${item.noun}"
        DISMISS -> "Dismiss reports"
        UNBAN -> "Unban ${item.author}"
        BAN -> "Ban ${item.author}"
    }

    fun confirmTitle(item: ModerationItem): String = when (this) {
        HIDE -> "Hide this ${item.noun}?"
        RESTORE -> "Restore this ${item.noun}?"
        DISMISS -> "Dismiss ${if (item.openReports == 1) "this report" else "these reports"}?"
        BAN -> "Ban ${item.author}?"
        UNBAN -> "Unban ${item.author}?"
    }

    val confirmButton: String
        get() = when (this) {
            HIDE -> "Hide"
            RESTORE -> "Restore"
            DISMISS -> "Dismiss"
            BAN -> "Ban account"
            UNBAN -> "Unban account"
        }

    val confirmMessage: String
        get() = when (this) {
            HIDE -> "It leaves the feed, profiles, sound pages and counts for everyone except its author."
            RESTORE -> "It becomes public again and its open reports are marked reviewed."
            DISMISS -> "The reports are marked reviewed. Whether it's visible doesn't change."
            BAN -> "Every post and comment by this account is hidden, and it can't post or comment until unbanned."
            UNBAN -> "The account can post again, and what the ban hid comes back. Items hidden for other reasons stay hidden."
        }

    /** The confirmation line shown after the action went through. */
    val doneText: String
        get() = when (this) {
            HIDE -> "Hidden"
            RESTORE -> "Restored"
            DISMISS -> "Reports dismissed"
            BAN -> "Account banned"
            UNBAN -> "Account unbanned"
        }
}

/** The fixed copy of the moderation screens. */
object ModerationText {
    const val MENU_ROW = "Moderation"
    const val TITLE = "Moderation"
    const val AUDIT_LOG = "Audit log"
    const val DONE = "Done"
    const val EYEBROW = "HANDSTRUDEL / MODERATION"
    const val HEADING = "Reported content"
    const val INTRO = "Three reports hide a post or comment automatically. Review it, then restore, hide or dismiss."
    const val QUEUE_FAILED = "Couldn't load the queue. Check your connection and try again."
    const val TRY_AGAIN = "Try again"
    const val NO_CAPTION = "No caption"
    const val PREVIEW_UNAVAILABLE = "Preview unavailable"
    const val REPORTS = "Reports"
    const val NO_REPORTS = "No reports. This item was moderated directly."
    const val REVIEWED = "Reviewed"
    const val ACTIONS = "Actions"
    const val NOTE_PLACEHOLDER = "Note for the audit log (optional)"
    const val UNBAN_HINT = "Unban the author to restore their posts and comments."
    const val FAILURE_TITLE = "Couldn't moderate"
    const val OK = "OK"
    const val LOG_INTRO = "Every moderation action, newest first."
    const val LOG_FAILED = "Couldn't load the audit log."
    const val LOG_EMPTY = "No moderation actions yet."

    fun emptyTitle(filter: ModerationFilter): String = if (filter == ModerationFilter.OPEN) "Nothing to review" else "Nothing here"

    fun emptyBody(filter: ModerationFilter): String =
        if (filter == ModerationFilter.OPEN) "New reports on posts and comments show up here." else "No posts or comments match this filter."

    /** Foundation `String.capitalized` for the report reasons the server sends ("spam", "hate speech"). */
    fun capitalized(text: String): String = buildString {
        var startOfWord = true
        for (c in text) {
            append(if (startOfWord) c.titlecaseChar() else c.lowercaseChar())
            startOfWord = !c.isLetterOrDigit() && c != '\''
        }
    }

    /** Foundation `date.formatted(date: .abbreviated, time: .shortened)` in en: "Nov 28, 2026 at 2:22 PM". */
    fun abbreviatedDateTime(instant: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        instant ?: return ""
        val local = instant.atZone(zone)
        val date = DateTimeFormatter.ofPattern("MMM d, yyyy", locale).format(local)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(local)
        return "$date at $time"
    }
}
