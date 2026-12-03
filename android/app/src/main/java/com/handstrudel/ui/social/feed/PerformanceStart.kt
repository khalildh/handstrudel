package com.handstrudel.ui.social.feed

import com.handstrudel.models.SoundSetup
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.Video
import com.handstrudel.ui.nav.AppNavigator

/**
 * iOS `PerformanceStart`: what to open in the Music tab after a sheet closes.
 *
 * 1.0.2 adds [Learn] and [Reply]. iOS registers those with a notification and then opens the
 * sound as a `Preset`; here they are cases of their own, so every feed screen that already
 * forwards a `PerformanceStart` carries them without a change.
 */
sealed interface PerformanceStart {
    data class Backing(val video: Video) : PerformanceStart
    data class Preset(val sound: SoundSetup) : PerformanceStart
    /** "Learn to play" (#104): open the post's sound, then teach its notes. */
    data class Learn(val request: LearnToPlayRequest) : PerformanceStart
    /** "Reply with a take" (#116): open the post's sound; the next take answers the post. */
    data class Reply(val request: ReplyTakeRequest) : PerformanceStart
}

/** "Play this sound" → `trySharedSound`; "Play along" → `prepareBacking` (shell/capture seams). */
fun AppNavigator.start(start: PerformanceStart) = when (start) {
    is PerformanceStart.Backing -> prepareBacking(start.video)
    is PerformanceStart.Preset -> trySharedSound(start.sound)
    is PerformanceStart.Learn -> learnToPlay(start.request)
    is PerformanceStart.Reply -> replyWithTake(start.request)
}
