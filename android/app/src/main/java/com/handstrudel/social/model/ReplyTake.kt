package com.handstrudel.social.model

import com.handstrudel.common.UuidSerializer
import com.handstrudel.models.SoundSetup
import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * iOS `ReplyTarget` (`Social/TakeReplies.swift`): the post a take answers. Kept with a private
 * draft so the reply link survives until posting (1.0.2 #116, seams S3 and S5). Owner: growth.
 *
 * JSON keys are the property names (`videoId`, `username`), as iOS `Codable` writes them.
 */
@Serializable
data class ReplyTarget(
    @Serializable(with = UuidSerializer::class) val videoId: UUID,
    val username: String,
)

/**
 * iOS `ReplyTakeRequest`: asks the Music tab to open a post's sound and record the next take as
 * a reply to it. The caller starts `PerformanceStart.Reply(request)`; the navigator opens the
 * sound and sets the reply target once that session is running.
 */
data class ReplyTakeRequest(val target: ReplyTarget, val setup: SoundSetup) {
    companion object {
        /** Null unless the post has a playable sound setup and a non-empty username. */
        fun from(video: Video): ReplyTakeRequest? {
            val setup = video.soundSetup?.takeIf { it.isValid } ?: return null
            val username = video.username?.takeIf { it.isNotEmpty() } ?: return null
            return ReplyTakeRequest(ReplyTarget(video.id, username), setup)
        }
    }
}
