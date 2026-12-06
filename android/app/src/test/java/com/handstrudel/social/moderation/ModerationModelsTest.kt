package com.handstrudel.social.moderation

import com.handstrudel.social.SocialConfig
import com.handstrudel.social.data.RestJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * The moderation types and their copy (1.0.2 #119; iOS `Social/ModerationService.swift` and the
 * strings of `Social/ModerationView.swift`). Owner: growth.
 */
class ModerationModelsTest {
    // ---- Queue rows ----

    @Test fun queueRowsDecodeInAllFourStates() {
        val rows = RestJson.decodeFromString(
            ListSerializer(ModerationItem.serializer()),
            "[" + listOf("visible", "auto_hidden", "admin_hidden", "banned").mapIndexed { index, state ->
                queueRow(target = numbered(index), state = state)
            }.joinToString(",") + "]",
        )
        assertEquals(
            listOf(ModerationItem.State.VISIBLE, ModerationItem.State.AUTO_HIDDEN, ModerationItem.State.ADMIN_HIDDEN, ModerationItem.State.BANNED),
            rows.map { it.state },
        )
        assertEquals(listOf("Visible", "Auto-hidden", "Hidden by admin", "Hidden by ban"), rows.map { it.state.title })
        assertEquals(listOf(false, true, true, true), rows.map { it.state.isHidden })
    }

    @Test fun aQueueRowCarriesEveryColumn() {
        val item = queueItem(open = 2, total = 5, reasons = listOf("spam", "harassment"))
        assertEquals(ModerationItem.Kind.POST, item.kind)
        assertEquals(MOD_TARGET, item.targetId)
        assertEquals(MOD_VIDEO, item.videoId)
        assertEquals(MOD_AUTHOR, item.authorId)
        assertEquals("maker", item.authorUsername)
        assertFalse(item.authorBanned)
        assertEquals("A take", item.body)
        assertEquals("thumbs/t.jpg", item.thumbKey)
        assertEquals("videos/v.mp4", item.videoKey)
        assertEquals(Instant.parse("2026-11-28T14:22:00Z"), item.createdAtInstant)
        assertEquals(2, item.openReports)
        assertEquals(5, item.totalReports)
        assertEquals(listOf("spam", "harassment"), item.reasons)
        assertEquals("2026-11-29T09:00:00+00:00", item.lastReportedAt)
        // "post-<uuid lowercase>": the list key, and how the detail finds its row again.
        assertEquals("post-aaaaaaaa-0000-4000-8000-000000000001", item.id)
        assertEquals("comment-aaaaaaaa-0000-4000-8000-000000000001", queueItem(kind = "comment").id)
    }

    @Test fun aRowModeratedWithoutReportsStillDecodes() {
        val item = RestJson.decodeFromString(
            ModerationItem.serializer(),
            """{"target_kind":"comment","target_id":"$MOD_TARGET","video_id":"$MOD_VIDEO","author_id":"$MOD_AUTHOR",
                "author_username":null,"author_banned":true,"body":"","thumb_key":"t.jpg","video_key":"v.mp4",
                "created_at":"2026-11-28T14:22:00Z","open_reports":0,"total_reports":0,"reasons":[],
                "last_reported_at":null,"state":"banned","a_new_column":1}""",
        )
        assertEquals(ModerationItem.Kind.COMMENT, item.kind)
        assertNull(item.authorUsername)
        assertNull(item.lastReportedAt)
        assertTrue(item.reasons.isEmpty())
    }

    @Test fun kindDecidesTheNounsAndTitles() {
        val post = queueItem()
        val comment = queueItem(kind = "comment")
        assertEquals("post", post.noun)
        assertEquals("comment", comment.noun)
        assertEquals("POST", post.kindLabel)
        assertEquals("COMMENT", comment.kindLabel)
        assertEquals("CAPTION", post.bodyLabel)
        assertEquals("COMMENT", comment.bodyLabel)
        assertEquals("Reported post", post.detailTitle)
        assertEquals("Reported comment", comment.detailTitle)
    }

    @Test fun anEmptyBodyReadsNoCaption() {
        assertEquals("A take", queueItem().bodyText)
        assertEquals("No caption", queueItem(body = "").bodyText)
    }

    @Test fun theAuthorIsAHandleOrADeletedAccount() {
        assertEquals("@maker", queueItem().author)
        assertEquals("Deleted account", queueItem(username = null).author)
        // The row and the detail mark a banned author differently, like iOS.
        assertEquals("@maker", queueItem().authorLine)
        assertEquals("@maker · banned", queueItem(banned = true).authorLine)
        assertEquals("@maker", queueItem().authorFact)
        assertEquals("@maker (banned)", queueItem(banned = true).authorFact)
        assertEquals("Deleted account (banned)", queueItem(username = null, banned = true).authorFact)
    }

    @Test fun theReportSummaryCountsOpenReportsFirst() {
        assertEquals("2 open reports · spam, harassment", queueItem(open = 2, total = 5, reasons = listOf("spam", "harassment")).reportSummary)
        assertEquals("1 open report · spam", queueItem(open = 1, total = 4).reportSummary)
        // Nothing open: the reviewed total, singular only at one.
        assertEquals("1 reviewed report · spam", queueItem(open = 0, total = 1).reportSummary)
        assertEquals("3 reviewed reports · spam", queueItem(open = 0, total = 3).reportSummary)
        assertEquals("0 reviewed reports", queueItem(open = 0, total = 0, reasons = emptyList()).reportSummary)
        assertEquals("2 open of 5", queueItem(open = 2, total = 5).reportsFact)
    }

    @Test fun onlyVisibleItemsFallBackToThePublicMedia() {
        val visible = queueItem()
        assertEquals(SocialConfig.mediaUrl("thumbs/t.jpg"), visible.publicThumbUrl)
        assertEquals(SocialConfig.mediaUrl("videos/v.mp4"), visible.publicVideoUrl)
        for (state in listOf("auto_hidden", "admin_hidden", "banned")) {
            assertNull(state, queueItem(state = state).publicThumbUrl)
            assertNull(state, queueItem(state = state).publicVideoUrl)
        }
    }

    // ---- Actions ----

    @Test fun theButtonsFollowTheStateTheReportsAndTheBan() {
        // Visible with open reports: hide, dismiss, ban.
        assertEquals(
            listOf(ModerationAction.HIDE, ModerationAction.DISMISS, ModerationAction.BAN),
            queueItem(state = "visible", open = 1).actions,
        )
        // Auto-hidden: can be restored, or hidden for good by an admin.
        assertEquals(
            listOf(ModerationAction.RESTORE, ModerationAction.HIDE, ModerationAction.DISMISS, ModerationAction.BAN),
            queueItem(state = "auto_hidden", open = 3, total = 3).actions,
        )
        // Hidden by an admin: no second hide; no dismiss without open reports.
        assertEquals(listOf(ModerationAction.RESTORE, ModerationAction.BAN), queueItem(state = "admin_hidden", open = 0).actions)
        // Hidden by a ban: restore is offered but can't work, and the account can be unbanned.
        val banned = queueItem(state = "banned", banned = true, open = 0)
        assertEquals(listOf(ModerationAction.RESTORE, ModerationAction.UNBAN), banned.actions)
        assertFalse(banned.isEnabled(ModerationAction.RESTORE))
        assertTrue(banned.isEnabled(ModerationAction.UNBAN))
        assertTrue(banned.showsUnbanHint)
        // A visible item never shows the hint, banned author or not; a hidden one only with a banned author.
        assertFalse(queueItem(state = "visible", banned = true).showsUnbanHint)
        assertFalse(queueItem(state = "admin_hidden").showsUnbanHint)
        assertTrue(queueItem(state = "admin_hidden").isEnabled(ModerationAction.RESTORE))
        for (action in ModerationAction.entries.filter { it != ModerationAction.RESTORE }) assertTrue(banned.isEnabled(action))
    }

    @Test fun actionTitlesNameTheItemOrTheAuthor() {
        val post = queueItem()
        val comment = queueItem(kind = "comment", username = null)
        assertEquals("Restore post", ModerationAction.RESTORE.title(post))
        assertEquals("Hide post", ModerationAction.HIDE.title(post))
        assertEquals("Dismiss reports", ModerationAction.DISMISS.title(post))
        assertEquals("Ban @maker", ModerationAction.BAN.title(post))
        assertEquals("Unban @maker", ModerationAction.UNBAN.title(post))
        assertEquals("Restore comment", ModerationAction.RESTORE.title(comment))
        assertEquals("Hide comment", ModerationAction.HIDE.title(comment))
        assertEquals("Ban Deleted account", ModerationAction.BAN.title(comment))
    }

    @Test fun everyActionAsksFirst() {
        val post = queueItem(open = 1)
        val comment = queueItem(kind = "comment", open = 2, total = 2)
        assertEquals("Hide this post?", ModerationAction.HIDE.confirmTitle(post))
        assertEquals("Hide this comment?", ModerationAction.HIDE.confirmTitle(comment))
        assertEquals("Restore this post?", ModerationAction.RESTORE.confirmTitle(post))
        assertEquals("Dismiss this report?", ModerationAction.DISMISS.confirmTitle(post))
        assertEquals("Dismiss these reports?", ModerationAction.DISMISS.confirmTitle(comment))
        assertEquals("Ban @maker?", ModerationAction.BAN.confirmTitle(post))
        assertEquals("Unban @maker?", ModerationAction.UNBAN.confirmTitle(post))

        assertEquals(
            listOf("Hide", "Restore", "Dismiss", "Ban account", "Unban account"),
            ModerationAction.entries.map { it.confirmButton },
        )
        assertEquals(
            "It leaves the feed, profiles, sound pages and counts for everyone except its author.",
            ModerationAction.HIDE.confirmMessage,
        )
        assertEquals("It becomes public again and its open reports are marked reviewed.", ModerationAction.RESTORE.confirmMessage)
        assertEquals("The reports are marked reviewed. Whether it's visible doesn't change.", ModerationAction.DISMISS.confirmMessage)
        assertEquals(
            "Every post and comment by this account is hidden, and it can't post or comment until unbanned.",
            ModerationAction.BAN.confirmMessage,
        )
        assertEquals(
            "The account can post again, and what the ban hid comes back. Items hidden for other reasons stay hidden.",
            ModerationAction.UNBAN.confirmMessage,
        )
        // Hide and Ban are the destructive ones.
        assertEquals(setOf(ModerationAction.HIDE, ModerationAction.BAN), ModerationAction.entries.filter { it.isDestructive }.toSet())
    }

    @Test fun everyActionConfirmsWhatItDid() {
        assertEquals(
            listOf("Hidden", "Restored", "Reports dismissed", "Account banned", "Account unbanned"),
            ModerationAction.entries.map { it.doneText },
        )
        assertEquals(listOf("hide", "restore", "dismiss", "ban", "unban"), ModerationAction.entries.map { it.raw })
    }

    // ---- Reports ----

    @Test fun reportsShowTheReasonTheReporterAndTheReview() {
        val (open, reviewed) = reportRows(REPORT_OPEN, REPORT_REVIEWED)
        assertEquals("Spam", open.reasonTitle)
        assertEquals("@viewer", open.reporter)
        assertFalse(open.isReviewed)
        assertEquals(Instant.parse("2026-11-29T09:00:00Z"), open.createdAtInstant)
        // Foundation `capitalized`: every word.
        assertEquals("Hate Speech", reviewed.reasonTitle)
        assertEquals("Deleted account", reviewed.reporter)
        assertTrue(reviewed.isReviewed)
        assertFalse(open.id == reviewed.id)
    }

    @Test fun capitalizedMatchesFoundation() {
        // The reasons the apps send: one word for comments, a sentence for posts.
        assertEquals("Spam", ModerationText.capitalized("spam"))
        assertEquals("Harassment", ModerationText.capitalized("harassment"))
        assertEquals("Nudity Or Sexual Content", ModerationText.capitalized("Nudity or sexual content"))
        assertEquals("Violence Or Self-Harm", ModerationText.capitalized("Violence or self-harm"))
        assertEquals("Not Their Content", ModerationText.capitalized("Not their content"))
        assertEquals("Not Ok", ModerationText.capitalized("NOT OK"))
        assertEquals("It's Spam", ModerationText.capitalized("it's spam"))
        assertEquals("", ModerationText.capitalized(""))
    }

    // ---- Audit log ----

    @Test fun logSummariesCoverEveryActionOnAPost() {
        assertEquals("hid a post by @maker", logEntry(action = "hide").summary)
        assertEquals("restored a post by @maker", logEntry(action = "restore").summary)
        assertEquals("dismissed reports on a post by @maker", logEntry(action = "dismiss").summary)
        assertEquals("banned a post by @maker", logEntry(action = "ban").summary)
        assertEquals("unbanned a post by @maker", logEntry(action = "unban").summary)
        // An action this build doesn't know reads as the server named it.
        assertEquals("flagged a post by @maker", logEntry(action = "flagged").summary)
    }

    @Test fun logSummariesNameCommentsAndAccounts() {
        assertEquals("hid a comment by @maker", logEntry(action = "hide", targetKind = "comment").summary)
        assertEquals("dismissed reports on a comment by @maker", logEntry(action = "dismiss", targetKind = "comment").summary)
        assertEquals("banned @maker", logEntry(action = "ban", targetKind = "user").summary)
        assertEquals("unbanned @maker", logEntry(action = "unban", targetKind = "user").summary)
        assertEquals("banned a deleted account", logEntry(action = "ban", targetKind = "user", target = null).summary)
        assertEquals("hid a post by a deleted account", logEntry(action = "hide", target = null).summary)
    }

    @Test fun aLogLineStartsWithTheAdmin() {
        val entry = logEntry(id = 42, action = "hide", note = "Spam link")
        assertEquals(42L, entry.id)
        assertEquals("@admin hid a post by @maker", entry.line)
        assertEquals("Spam link", entry.note)
        assertEquals(Instant.parse("2026-11-28T14:22:00Z"), entry.createdAtInstant)
        assertEquals("An admin banned @maker", logEntry(action = "ban", targetKind = "user", admin = null).line)
        assertNull(logEntry().note)
    }

    // ---- Filters, sorts and fixed copy ----

    @Test fun filtersAndSortsCarryTheServerValuesAndTheTitles() {
        assertEquals(listOf("open", "hidden", "all"), ModerationFilter.entries.map { it.raw })
        assertEquals(listOf("Open", "Hidden", "All"), ModerationFilter.entries.map { it.title })
        assertEquals(listOf("newest", "most"), ModerationSort.entries.map { it.raw })
        assertEquals(listOf("Newest reports", "Most reported"), ModerationSort.entries.map { it.title })
        assertEquals("Sort: Newest reports", ModerationSort.NEWEST.label)
        assertEquals("Sort: Most reported", ModerationSort.MOST.label)
    }

    @Test fun theEmptyStateDependsOnTheFilter() {
        assertEquals("Nothing to review", ModerationText.emptyTitle(ModerationFilter.OPEN))
        assertEquals("New reports on posts and comments show up here.", ModerationText.emptyBody(ModerationFilter.OPEN))
        for (filter in listOf(ModerationFilter.HIDDEN, ModerationFilter.ALL)) {
            assertEquals("Nothing here", ModerationText.emptyTitle(filter))
            assertEquals("No posts or comments match this filter.", ModerationText.emptyBody(filter))
        }
    }

    @Test fun fixedCopyMatchesIos() {
        assertEquals("Moderation", ModerationText.MENU_ROW)
        assertEquals("Moderation", ModerationText.TITLE)
        assertEquals("Audit log", ModerationText.AUDIT_LOG)
        assertEquals("Done", ModerationText.DONE)
        assertEquals("HANDSTRUDEL / MODERATION", ModerationText.EYEBROW)
        assertEquals("Reported content", ModerationText.HEADING)
        assertEquals(
            "Three reports hide a post or comment automatically. Review it, then restore, hide or dismiss.",
            ModerationText.INTRO,
        )
        assertEquals("Couldn't load the queue. Check your connection and try again.", ModerationText.QUEUE_FAILED)
        assertEquals("Try again", ModerationText.TRY_AGAIN)
        assertEquals("Preview unavailable", ModerationText.PREVIEW_UNAVAILABLE)
        assertEquals("Reports", ModerationText.REPORTS)
        assertEquals("No reports. This item was moderated directly.", ModerationText.NO_REPORTS)
        assertEquals("Reviewed", ModerationText.REVIEWED)
        assertEquals("Actions", ModerationText.ACTIONS)
        assertEquals("Note for the audit log (optional)", ModerationText.NOTE_PLACEHOLDER)
        assertEquals("Unban the author to restore their posts and comments.", ModerationText.UNBAN_HINT)
        assertEquals("Couldn't moderate", ModerationText.FAILURE_TITLE)
        assertEquals("OK", ModerationText.OK)
        assertEquals("Every moderation action, newest first.", ModerationText.LOG_INTRO)
        assertEquals("Couldn't load the audit log.", ModerationText.LOG_FAILED)
        assertEquals("No moderation actions yet.", ModerationText.LOG_EMPTY)
    }

    @Test fun datesReadLikeTheAbbreviatedIosFormat() {
        val text = ModerationText.abbreviatedDateTime(Instant.parse("2026-11-28T14:22:00Z"), ZoneOffset.UTC, Locale.US)
        // Newer CLDR data puts a narrow no-break space before AM/PM, as iOS does.
        assertEquals("Nov 28, 2026 at 2:22 PM", text.replace(' ', ' '))
        assertEquals("", ModerationText.abbreviatedDateTime(null, ZoneOffset.UTC, Locale.US))
    }

    // ---- Errors and notes (iOS `ModerationService.message(for:)`, `perform`) ----

    @Test fun everyServerCodeHasAMessageAModeratorCanActOn() {
        assertEquals("This account isn't a moderator.", ModerationService.message("NOT_ADMIN"))
        assertEquals("The author is banned. Unban them to bring their posts back.", ModerationService.message("AUTHOR_BANNED"))
        assertEquals("Moderators can't be banned.", ModerationService.message("CANNOT_BAN_ADMIN"))
        assertEquals("This account isn't banned.", ModerationService.message("NOT_BANNED"))
        assertEquals("This item was deleted.", ModerationService.message("MODERATION_TARGET_NOT_FOUND"))
        val generic = "Couldn't complete that. Check your connection and try again."
        assertEquals(generic, ModerationService.message("SOMETHING_ELSE"))
        assertEquals(generic, ModerationService.message(null))
    }

    @Test fun notesAreTrimmedAndAnEmptyOneIsNothing() {
        assertEquals("Spam link", ModerationService.trimmedNote("  Spam link \n"))
        assertNull(ModerationService.trimmedNote(""))
        assertNull(ModerationService.trimmedNote("  \n\t "))
    }
}
