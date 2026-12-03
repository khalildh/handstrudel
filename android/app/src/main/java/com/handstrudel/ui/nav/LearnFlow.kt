package com.handstrudel.ui.nav

import android.util.Log
import com.handstrudel.app.AppServices
import com.handstrudel.engine.notes.LearnFromPost
import com.handstrudel.models.NoteTrack
import com.handstrudel.social.SocialServices
import com.handstrudel.social.model.LearnToPlayRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The navigator's "Learn to play" half (1.0.2 #104, seam S3; iOS `ContentView.beginLearnToPlay`).
 * Owner: stage. `DefaultAppNavigator` is frozen and only delegates here, so stage edits this
 * file and nothing else in `ui/nav/`. Keep the two members' signatures.
 *
 * The navigator's `learnToPlay(request)` is `trySharedSound(request.setup) { learn.begin(request) }`:
 * [begin] runs once the session opened with the post's sound is running, and never when that
 * session does not start.
 */
class LearnFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    private val scope: CoroutineScope,
) {
    /**
     * iOS `FeedService.noteTrack(for:)`. No track without a configured backend (the button only
     * exists on posts read from it). Replaceable so `LearnFlowTest` can answer without a network.
     */
    internal var fetchTrack: suspend (UUID) -> NoteTrack? = { videoId ->
        SocialServices.current?.rest?.let { LearnFromPost.fetchNoteTrack(it, videoId) }
    }

    /** iOS `learnLoad`: the lesson load in flight, if any. */
    private var load: Job? = null

    /**
     * The session is running: load the post's notes and teach them (fetch the note track, build
     * the lesson, switch to Learn mode and load it). A failure shows the alert titled
     * `HandStrudel` with the text [LearnFromPost.message] picks: one of the two iOS lesson
     * texts, the server's own message, or [LearnFromPost.LOAD_FAILED] when the notes could not
     * be read. A cancelled load shows nothing.
     */
    fun begin(request: LearnToPlayRequest) {
        load?.cancel()
        load = scope.launch {
            try {
                LearnFromPost(services.engine) { fetchTrack(it) }.start(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "lesson load failed: ${e.javaClass.simpleName}")
                // iOS `if !Task.isCancelled { soundError = … }`.
                if (isActive) LearnFromPost.message(e)?.let { navigator.showError(DefaultAppNavigator.ALERT_TITLE, it) }
            }
        }
    }

    /** The session stopped (iOS `learnLoad?.cancel()`): cancel a load that is still running. */
    fun onSessionEnded() {
        load?.cancel()
        load = null
    }

    private companion object {
        const val TAG = "LearnFlow"
    }
}
