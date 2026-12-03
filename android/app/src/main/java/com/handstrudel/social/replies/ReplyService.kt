package com.handstrudel.social.replies

import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.Video
import java.util.UUID

/**
 * iOS `FeedService.replies(to:)` (`Social/TakeReplies.swift`): the takes that answered a post
 * (1.0.2 #116). Owner: growth. `FeedService.kt` is discovery's, so the query lives here.
 */
class ReplyService(private val rest: SupabaseRest) {
    /**
     * Visible replies to a post, newest first. The view already hides moderated, blocked and
     * reported clips and drops links to unavailable originals.
     */
    suspend fun replies(to: UUID, limit: Int = LIMIT): List<Video> =
        rest.from("feed_videos").select()
            .eq("reply_to_id", to)
            .order("created_at", ascending = false).order("id", ascending = false)
            .limit(limit)
            .decodeList()

    companion object {
        const val LIMIT = 30
    }
}
