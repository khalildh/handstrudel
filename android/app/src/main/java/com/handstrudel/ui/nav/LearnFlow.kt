package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.social.model.LearnToPlayRequest
import kotlinx.coroutines.CoroutineScope

/**
 * The navigator's "Learn to play" half (1.0.2 #104, seam S3; iOS `ContentView.beginLearnToPlay`).
 * Owner: stage. `DefaultAppNavigator` is frozen and only delegates here, so stage edits this
 * file and nothing else in `ui/nav/`. Keep the two members' signatures.
 *
 * The navigator's `learnToPlay(request)` is `trySharedSound(request.setup) { learn.begin(request) }`:
 * [begin] runs once the session opened with the post's sound is running, and never when that
 * session does not start.
 *
 * Stub: nothing happens, so "Learn to play" just opens the post's sound.
 */
@Suppress("unused") // The constructor parameters are for stage's implementation.
class LearnFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    private val scope: CoroutineScope,
) {
    /**
     * The session is running: load the post's notes and teach them. Stage: fetch the note
     * track, build the lesson, switch to Learn mode and load it; on failure
     * `navigator.showError(DefaultAppNavigator.ALERT_TITLE, <one of the two iOS texts>)`.
     */
    fun begin(request: LearnToPlayRequest) = Unit

    /** The session stopped (iOS `learnLoad?.cancel()`): cancel a load that is still running. */
    fun onSessionEnded() = Unit
}
