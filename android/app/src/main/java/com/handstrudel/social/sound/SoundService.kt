package com.handstrudel.social.sound

import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.Video
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * The sound-page reads (iOS `FeedService.soundSummary` / `soundTakeCounts` / `soundTakes` in
 * `Social/SoundPageView.swift`). Owner: discovery (1.0.2 #110). Read only.
 */
class SoundService(private val rest: SupabaseRest) {

    companion object {
        /** iOS `FeedService.soundPageSize`. */
        const val PAGE_SIZE = 24

        /** `sound_take_counts` reads at most this many ids per call (`target_videos[1:50]`). */
        const val COUNT_BATCH = 50

        private fun id(u: UUID) = u.toString().lowercase()
    }

    /** No row (null) when [video] isn't visible to the caller. */
    suspend fun summary(video: UUID): SoundSummary? {
        val body = rest.rpc("sound_summary", buildJsonObject { put("target_video", id(video)) })
        return RestJson.decodeFromString<List<SoundSummary>>(body).firstOrNull()
    }

    /** Take counts for a page of feed posts; sent [COUNT_BATCH] ids at a time so none are dropped. */
    suspend fun takeCounts(videos: List<UUID>): List<SoundTakeCount> =
        videos.chunked(COUNT_BATCH).flatMap { batch ->
            val body = rest.rpc("sound_take_counts", buildJsonObject {
                put("target_videos", buildJsonArray { batch.forEach { add(JsonPrimitive(id(it))) } })
            })
            RestJson.decodeFromString<List<SoundTakeCount>>(body)
        }

    /** One page of a sound's visible takes, keyset-paged (no OFFSET). */
    suspend fun takes(sound: UUID, order: SoundTakeOrder, after: Video?): List<Video> {
        val query = rest.from("sound_takes").select().eq("sound_id", sound)
        if (after != null) query.or(SoundPageText.cursor(after, order))
        when (order) {
            SoundTakeOrder.TOP -> query.order("like_count", false).order("id", false)
            SoundTakeOrder.RECENT -> query.order("created_at", false).order("id", false)
        }
        return query.limit(PAGE_SIZE).decodeList()
    }
}
