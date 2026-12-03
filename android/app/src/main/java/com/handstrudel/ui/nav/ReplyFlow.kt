package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.app.Funnel
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.ReplyTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The navigator's "Reply with a take" half (1.0.2 #116, seam S3; iOS `ContentView`'s
 * `pendingReply` / `replyTarget`). Owner: growth. `DefaultAppNavigator` is frozen and only
 * delegates here, so growth edits this file and nothing else in `ui/nav/`. Keep the four
 * members' signatures.
 *
 * Complete from the seams commit: the target is set only once the session opened with the
 * post's sound is running, survives the unlock screen, and is cleared when the session stops,
 * when the player cancels, or when the session does not start.
 */
@Suppress("unused") // The constructor parameters are there for growth, should it need them.
class ReplyFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    private val scope: CoroutineScope,
) {
    private val _target = MutableStateFlow<ReplyTarget?>(null)

    /** The post the running session answers (iOS `replyTarget`), or null. Capture reads it when a recording starts. */
    val target: StateFlow<ReplyTarget?> = _target

    /** iOS `ReplyTakeRequest.send()`, then opening the sound like "Play this sound". */
    fun start(request: ReplyTakeRequest) {
        Funnel.replyStarted()
        navigator.trySharedSound(request.setup) { _target.value = request.target }
    }

    /** The pill's cancel button: the next take is an ordinary post. */
    fun cancel() {
        _target.value = null
    }

    /** The session stopped (iOS `replyTarget = nil`). */
    fun onSessionEnded() {
        _target.value = null
    }
}
