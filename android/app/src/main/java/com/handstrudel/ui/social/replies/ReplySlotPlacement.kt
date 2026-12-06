package com.handstrudel.ui.social.replies

import androidx.compose.runtime.staticCompositionLocalOf
import com.handstrudel.social.model.Video
import com.handstrudel.social.replies.ReplyText
import kotlinx.coroutines.CancellationException

/**
 * The screen a reply slot is drawn on (1.0.2 #116). Owner: growth.
 *
 * Two of growth's slots look different from one iOS screen to the next, and their frozen
 * signatures cannot say which screen they are on:
 * - `GrowthSlots.ReplyCredit` is caption-sized in the media accent over the feed's video and
 *   says why a parent post didn't open; on the post detail it is a 44 pt accent row and a
 *   failed load is silent.
 * - `GrowthSlots.ReplyWithTakeButton` is the full accent button on the post detail and an
 *   outlined one, with its own hint, on the sound page.
 */
enum class ReplySlotPlacement { Feed, PostDetail, SoundPage }

/**
 * How a caller says where it draws growth's reply slots:
 *
 *     CompositionLocalProvider(LocalReplySlotPlacement provides ReplySlotPlacement.SoundPage) {
 *         GrowthSlots.ReplyWithTakeButton(reference, Modifier.fillMaxWidth(), onStart = onStart)
 *     }
 *
 * Unset (null), the button is the post detail's, and the credit works it out from where it is
 * drawn ([ReplyCreditStyle.resolve]).
 */
val LocalReplySlotPlacement = staticCompositionLocalOf<ReplySlotPlacement?> { null }

/** The look and the failure behaviour of the "Reply to @user" credit on one screen. */
internal data class ReplyCreditStyle(
    /** Drawn over the feed's video: the media accent instead of the palette's accent. */
    val overVideo: Boolean,
    val fontSp: Float,
    val minHeightDp: Int,
    /** A parent post that is gone or didn't load is explained with a notice (iOS `openSource`). */
    val explainsFailure: Boolean,
) {
    companion object {
        /** iOS `.font(.caption.weight(.semibold))`, the size of the feed's "Inspired by" line. */
        const val FEED_FONT_SP = 12f

        /** iOS `.font(.subheadline.weight(.semibold))` with `.frame(minHeight: 44)`. */
        val PostDetail = ReplyCreditStyle(overVideo = false, fontSp = 15f, minHeightDp = 44, explainsFailure = false)

        /**
         * [declared] is `LocalReplySlotPlacement`; it wins when a caller set it.
         *
         * Otherwise the credit is the feed's when it is drawn in the app's main window: every
         * other place that shows a post's details is a full-screen sheet, which is a dialog
         * window of its own ([insideDialog]). That is also where a notice can be seen at all,
         * since the app's notice is drawn in the main window, behind any sheet.
         *
         * A caller can also ask for the feed look the Compose way, with a small ambient text
         * style ([ambientFontSp] under the post detail's 15 sp); the credit then takes that size.
         */
        fun resolve(declared: ReplySlotPlacement?, ambientFontSp: Float?, insideDialog: Boolean): ReplyCreditStyle {
            val small = ambientFontSp?.takeIf { it > 0f && it < PostDetail.fontSp }
            val placement = declared ?: if (small != null || !insideDialog) ReplySlotPlacement.Feed else ReplySlotPlacement.PostDetail
            return when (placement) {
                ReplySlotPlacement.Feed ->
                    ReplyCreditStyle(overVideo = true, fontSp = small ?: FEED_FONT_SP, minHeightDp = 28, explainsFailure = true)
                ReplySlotPlacement.PostDetail, ReplySlotPlacement.SoundPage -> PostDetail
            }
        }
    }
}

/**
 * Loads the post a take answers and hands it to [open]. Returns the notice to show when it
 * could not be opened and [explainsFailure] is set (the feed, iOS `FeedView.openSource`), else
 * null (the post detail, iOS `try?`: nothing happens).
 */
internal suspend fun openReplyParent(load: suspend () -> Video?, explainsFailure: Boolean, open: (Video) -> Unit): String? {
    val parent = try {
        load()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return ReplyText.PARENT_FAILED.takeIf { explainsFailure }
    }
    if (parent == null) return ReplyText.PARENT_UNAVAILABLE.takeIf { explainsFailure }
    open(parent)
    return null
}

/** `GrowthSlots.ReplyWithTakeButton`: the full accent button everywhere but on the sound page. */
internal fun replyButtonIsProminent(declared: ReplySlotPlacement?): Boolean = declared != ReplySlotPlacement.SoundPage
