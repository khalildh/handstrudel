package com.handstrudel.ui.social.replies

import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ReplyText
import com.handstrudel.social.video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * Which look growth's two screen-dependent reply slots take (1.0.2 #116): the "Reply to @user"
 * credit on the feed and on the post detail (iOS `FeedView.swift` `FeedCell` and
 * `PerformanceDetail`), and "Reply with a take" on the post detail and the sound page (iOS
 * `SoundPageView.swift`). Owner: growth.
 */
class ReplySlotPlacementTest {
    /** Material's default body size: what the credit finds around it when no caller set a text style. */
    private val body = 16f
    private val feedLook = ReplyCreditStyle(overVideo = true, fontSp = 12f, minHeightDp = 28, explainsFailure = true)
    private val detailLook = ReplyCreditStyle(overVideo = false, fontSp = 15f, minHeightDp = 44, explainsFailure = false)

    // ---- The credit's look ------------------------------------------------------------------

    @Test fun theFeedCellGetsTheFeedCreditWithoutSayingAnything() {
        // The feed cell is drawn in the app's main window and calls the slot as it is.
        assertEquals(feedLook, ReplyCreditStyle.resolve(declared = null, ambientFontSp = body, insideDialog = false))
        assertEquals(feedLook, ReplyCreditStyle.resolve(declared = null, ambientFontSp = null, insideDialog = false))
    }

    @Test fun thePostDetailSheetGetsThePostDetailCredit() {
        assertEquals(detailLook, ReplyCreditStyle.resolve(declared = null, ambientFontSp = body, insideDialog = true))
        assertEquals(detailLook, ReplyCreditStyle.resolve(declared = null, ambientFontSp = null, insideDialog = true))
        assertSame(ReplyCreditStyle.PostDetail, ReplyCreditStyle.resolve(null, body, insideDialog = true))
    }

    @Test fun aDeclaredPlacementWinsOverWhereTheCreditIsDrawn() {
        assertEquals(feedLook, ReplyCreditStyle.resolve(ReplySlotPlacement.Feed, body, insideDialog = true))
        assertEquals(detailLook, ReplyCreditStyle.resolve(ReplySlotPlacement.PostDetail, body, insideDialog = false))
        assertEquals("a small text style around it does not undo it", detailLook, ReplyCreditStyle.resolve(ReplySlotPlacement.PostDetail, 12f, insideDialog = false))
        assertEquals("the sound page shows no credit; if it did, it is a sheet", detailLook, ReplyCreditStyle.resolve(ReplySlotPlacement.SoundPage, body, insideDialog = true))
    }

    @Test fun aSmallTextStyleAroundTheCallAsksForTheFeedCreditAtThatSize() {
        // `ProvideTextStyle(TextStyle(fontSize = 12.sp)) { GrowthSlots.ReplyCredit(…) }`
        assertEquals(feedLook, ReplyCreditStyle.resolve(null, 12f, insideDialog = false))
        assertEquals(feedLook, ReplyCreditStyle.resolve(null, 12f, insideDialog = true))
        assertEquals(feedLook.copy(fontSp = 13f), ReplyCreditStyle.resolve(null, 13f, insideDialog = true))
        assertEquals(feedLook.copy(fontSp = 13f), ReplyCreditStyle.resolve(ReplySlotPlacement.Feed, 13f, insideDialog = true))
        // The post detail's own size and anything larger is not a request for the feed look.
        assertEquals(detailLook, ReplyCreditStyle.resolve(null, 15f, insideDialog = true))
        assertEquals(detailLook, ReplyCreditStyle.resolve(null, 17f, insideDialog = true))
        assertEquals("an unset size is not a small one", detailLook, ReplyCreditStyle.resolve(null, 0f, insideDialog = true))
        assertEquals(detailLook, ReplyCreditStyle.resolve(null, Float.NaN, insideDialog = true))
    }

    @Test fun onlyTheFeedExplainsAParentThatDidNotOpen() {
        // iOS: the feed's `openSource` shows a notice; the post detail's `try?` shows nothing.
        // The notice is drawn in the main window, so it is the one place it can be seen.
        for (declared in listOf(null, ReplySlotPlacement.Feed, ReplySlotPlacement.PostDetail, ReplySlotPlacement.SoundPage)) {
            for (insideDialog in listOf(false, true)) {
                val style = ReplyCreditStyle.resolve(declared, body, insideDialog)
                assertEquals("$declared, dialog=$insideDialog", style.overVideo, style.explainsFailure)
            }
        }
    }

    // ---- Opening the parent post ------------------------------------------------------------

    private val parent: Video = video()

    @Test fun aLoadedParentIsOpenedAndNothingIsSaid() = runTest {
        for (explains in listOf(true, false)) {
            val opened = mutableListOf<Video>()
            assertNull(openReplyParent(load = { parent }, explainsFailure = explains, open = { opened += it }))
            assertEquals(listOf(parent), opened)
        }
    }

    @Test fun aParentThatIsGoneIsExplainedOnTheFeedOnly() = runTest {
        val opened = mutableListOf<Video>()
        assertEquals("The original performance is unavailable.", openReplyParent(load = { null }, explainsFailure = true, open = { opened += it }))
        assertNull(openReplyParent(load = { null }, explainsFailure = false, open = { opened += it }))
        assertTrue(opened.isEmpty())
        assertEquals(ReplyText.PARENT_UNAVAILABLE, "The original performance is unavailable.")
    }

    @Test fun aParentThatDidNotLoadIsExplainedOnTheFeedOnly() = runTest {
        val opened = mutableListOf<Video>()
        val offline: suspend () -> Video? = { throw IOException("offline") }
        assertEquals("Couldn't open the original performance.", openReplyParent(offline, explainsFailure = true, open = { opened += it }))
        assertNull(openReplyParent(offline, explainsFailure = false, open = { opened += it }))
        assertTrue(opened.isEmpty())
    }

    @Test fun leavingTheScreenWhileItLoadsIsNotAFailure() = runTest {
        try {
            openReplyParent(load = { throw CancellationException("left") }, explainsFailure = true, open = { fail("nothing to open") })
            fail("cancellation must reach the caller")
        } catch (e: CancellationException) {
            assertEquals("left", e.message)
        }
    }

    // ---- "Reply with a take" ----------------------------------------------------------------

    @Test fun theReplyButtonIsOutlinedOnlyOnTheSoundPage() {
        assertTrue("the post detail calls the slot as it is", replyButtonIsProminent(null))
        assertTrue(replyButtonIsProminent(ReplySlotPlacement.PostDetail))
        assertTrue(replyButtonIsProminent(ReplySlotPlacement.Feed))
        assertFalse(replyButtonIsProminent(ReplySlotPlacement.SoundPage))
    }
}
