package com.handstrudel.social.sound

import com.handstrudel.common.UuidSerializer
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.compactCount
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * iOS `SoundSummary` (`Social/SoundPageView.swift`): header facts for a sound page — which sound
 * a post belongs to, how many visible takes it has, and its original post when the viewer can
 * still see it. A row of the `sound_summary` RPC. Owner: discovery (1.0.2 #110).
 */
@Serializable
data class SoundSummary(
    @SerialName("sound_id") @Serializable(with = UuidSerializer::class) val soundId: UUID,
    @SerialName("take_count") val takeCount: Int,
    @SerialName("original_video_id") @Serializable(with = UuidSerializer::class) val originalVideoId: UUID? = null,
)

/** iOS `SoundTakeCount`: a row of the `sound_take_counts` RPC. */
@Serializable
data class SoundTakeCount(
    @SerialName("video_id") @Serializable(with = UuidSerializer::class) val videoId: UUID,
    @SerialName("take_count") val takeCount: Int,
)

/** iOS `SoundTakeOrder`. */
enum class SoundTakeOrder(val title: String) { TOP("Top"), RECENT("Recent") }

/** iOS `SoundPageText`: the sound row and take-count copy, and the takes cursor. */
object SoundPageText {
    /** "1 take", "23 takes", "1.2K takes". */
    fun takes(count: Int): String = if (count == 1) "1 take" else "${compactCount(count)} takes"

    /**
     * The feed's sound row, e.g. "Rhodes · C Minor · 23 takes". The count shows once a sound
     * has more than one take.
     */
    fun row(title: String, keyAndScale: String?, takes: Int?): String {
        val parts = mutableListOf(title)
        if (keyAndScale != null) parts += keyAndScale
        if (takes != null && takes > 1) parts += takes(takes)
        return parts.joinToString(" · ")
    }

    /** Cursor for the next page of a sound's takes, matching the view's sort order. */
    fun cursor(after: Video, order: SoundTakeOrder): String {
        val id = after.id.toString().lowercase()
        return when (order) {
            SoundTakeOrder.TOP -> "like_count.lt.${after.likeCount},and(like_count.eq.${after.likeCount},id.lt.$id)"
            SoundTakeOrder.RECENT -> {
                val ts = after.feedCursorTimestamp
                "created_at.lt.$ts,and(created_at.eq.$ts,id.lt.$id)"
            }
        }
    }
}

/** What a sound page shows about its sound (iOS `SoundPageView`'s computed properties). */
object SoundPageRules {
    /**
     * Whose setup the page describes: the original when visible, else the post it was opened
     * from (or, when that post has no setup, the first loaded take that has one).
     */
    fun reference(opened: Video, original: Video?, takes: List<Video>): Video {
        if (original != null) return original
        if (opened.soundSetup == null) takes.firstOrNull { it.soundSetup != null }?.let { return it }
        return opened
    }

    fun title(reference: Video): String = reference.soundSetup?.instrumentName ?: reference.instrument ?: "Sound"

    /** "<instrument> by @<creator>": the name a sound is saved under (the engine keeps 40 characters). */
    fun savedName(title: String, username: String?): String = username?.let { "$title by @$it" } ?: title

    /** TalkBack label of a take tile: "Original by @ana, 3 likes, caption". */
    fun tileLabel(video: Video, isOriginal: Boolean): String {
        val user = video.username ?: "user"
        val parts = mutableListOf(if (isOriginal) "Original by @$user" else "Take by @$user")
        parts += if (video.likeCount == 1) "1 like" else "${video.likeCount} likes"
        if (video.caption.isNotEmpty()) parts += video.caption
        return parts.joinToString(", ")
    }
}
