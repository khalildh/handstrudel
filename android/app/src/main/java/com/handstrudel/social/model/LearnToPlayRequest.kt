package com.handstrudel.social.model

import com.handstrudel.models.SoundSetup
import java.util.UUID

/**
 * iOS `LearnToPlayRequest` (`Social/SocialModels.swift`): asks the Music tab to teach a post's
 * notes in Learn mode (1.0.2 #104, seam S3). Owner: discovery (model); the lesson itself is
 * stage's, behind `AppNavigator.learnToPlay`.
 *
 * iOS posts a notification and then opens the sound; here the caller starts
 * `PerformanceStart.Learn(request)` and the navigator does both.
 */
data class LearnToPlayRequest(val videoId: UUID, val setup: SoundSetup, val title: String) {
    companion object {
        /**
         * Null unless the post has notes and a playable sound setup.
         * Title: `@<username>'s part`, or `This performance` when the row has no username.
         */
        fun from(video: Video): LearnToPlayRequest? {
            if (!video.hasNotes) return null
            val setup = video.soundSetup?.takeIf { it.isValid } ?: return null
            val title = video.username?.let { "@$it's part" } ?: "This performance"
            return LearnToPlayRequest(video.id, setup, title)
        }
    }
}
