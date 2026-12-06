package com.handstrudel.ui.nav

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import com.handstrudel.engine.PlayInput
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The three tabs. Music is the default. */
enum class Destination { Feed, Music, Account }

/**
 * App-level navigation and session control (iOS `ContentView` actions). Owner:
 * shell. Studio-ui, social and capture call it; they never navigate directly.
 */
interface AppNavigator {
    val destination: StateFlow<Destination>
    fun select(d: Destination)

    /**
     * iOS `startingSession`: true from Start until the engine runs or errors, including
     * while the camera permission dialog is up. Music home disables Start meanwhile.
     */
    val isStartingSession: StateFlow<Boolean> get() = NOT_STARTING

    /**
     * iOS `startSession`. With [setup]: apply it (if entitled) and start in its mode; if it
     * can't be applied and [useCurrentSoundAsFallback] is true, start with the current sound,
     * else show an error. Without: clamp the scale to the entitlement and start in Scale mode.
     * Requests the camera (lazily) when play input is Air.
     */
    fun startSession(setup: SoundSetup? = null, useCurrentSoundAsFallback: Boolean = false)

    /** "Play this sound": errors if a session is running. */
    fun trySharedSound(setup: SoundSetup)

    // ---- 1.0.2 (seam S3). All with defaults, so fakes keep compiling. --------------------

    /**
     * "Play this sound", then run [onRunning] once when that session is running (iOS
     * `pendingLearn` / `pendingReply`). The action is dropped when the session does not start
     * (one is already running, the setup is unavailable, the engine fails), unless the sound's
     * unlock screen is up: then it waits for the unlock. Fakes ignore [onRunning].
     */
    fun trySharedSound(setup: SoundSetup, onRunning: () -> Unit) = trySharedSound(setup)

    /** "Learn to play" (#104): opens the post's sound, then teaches its notes. Default: just opens the sound. */
    fun learnToPlay(request: LearnToPlayRequest) = trySharedSound(request.setup)

    /** "Reply with a take" (#116): opens the post's sound; the next take answers it. Default: just opens the sound. */
    fun replyWithTake(request: ReplyTakeRequest) = trySharedSound(request.setup)

    /** The post the running session answers (iOS `replyTarget`), or null. */
    val replyTarget: StateFlow<ReplyTarget?> get() = NO_REPLY_TARGET

    /** The "Replying to @user" pill's cancel button: the next take is an ordinary post. */
    fun cancelReply() = Unit

    /**
     * iOS `openSocialLink`: an invite link is captured first, then a performance link is
     * opened. True when the URL was one of ours.
     */
    fun openLink(url: String): Boolean = false

    // ---- 1.0.3 (docs/android-1.0.3-parity.md 3.4). With a default, so fakes keep compiling. ----

    /**
     * iOS `openInstrument`: play this instrument on stage. With a session running it plays at
     * once; otherwise a session is opened (with the request's sound, if it has one) and the
     * instrument plays when that session is running. Default: nothing.
     */
    fun playInstrument(request: PlayInstrumentRequest) = Unit

    // --------------------------------------------------------------------------------------

    /** "Play along": delegates to `capture.prepareBacking`, switches to Music. */
    fun prepareBacking(video: Video)

    /** Deep links and "View post": opens the post / comments / sound / play-along. */
    fun openPerformance(link: PerformanceLink)

    /** Global toast (iOS notices, 4 s default). */
    fun showNotice(text: String, millis: Long = 4000)

    /** Global alert. */
    fun showError(title: String, message: String)

    /**
     * Asks for a runtime permission (e.g. `RECORD_AUDIO` when capture turns on mic
     * recording) through the activity, and reports whether it is granted. Calls back
     * immediately with true when it already is. Fakes may keep the default.
     */
    fun requestPermission(permission: String, onResult: (granted: Boolean) -> Unit) = onResult(false)

    /**
     * iOS `changePlayInput` (control sheet PLAY INPUT): persists the choice and switches the
     * engine. Air asks for the camera first when needed; a denial falls back to touch.
     */
    fun changePlayInput(input: PlayInput) = Unit
}

private val NOT_STARTING: StateFlow<Boolean> = MutableStateFlow(false)
private val NO_REPLY_TARGET: StateFlow<ReplyTarget?> = MutableStateFlow(null)

val LocalAppNavigator: ProvidableCompositionLocal<AppNavigator> =
    staticCompositionLocalOf { error("LocalAppNavigator not provided") }
