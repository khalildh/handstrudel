package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.instruments.PlayInstrumentRequest
import kotlinx.coroutines.CoroutineScope

/**
 * The navigator's "play this instrument" half (1.0.3 #121 / #117, seam C of
 * docs/android-1.0.3-parity.md 3.4; iOS `ContentView.openInstrument` / `playInstrument` and its
 * `pendingInstrument`). Owner: format. `DefaultAppNavigator` is frozen and only delegates here,
 * so format edits this file and nothing else in `ui/nav/`. Keep the members' signatures:
 * sharing's post sheet and My instruments, and ai's panel, reach [play] through
 * `AppNavigator.playInstrument`; the navigator calls [onSessionRunning] and [dropPending].
 */
class InstrumentFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    @Suppress("unused") private val scope: CoroutineScope, // kept for the owner, like the other flows
) {
    /**
     * iOS `pendingInstrument`: the request waiting for a session to run. Main thread only.
     *
     * Ported as iOS has it, oddity included (docs 0.3): it is cleared when it plays
     * ([onSessionRunning]) and by [dropPending], and by nothing else. So after a start that
     * does not happen (the sound cannot be opened, an engine error, a start that never
     * finishes) it is still here, and it plays in the next session the player opens.
     */
    private var pending: PlayInstrumentRequest? = null

    /**
     * iOS `openInstrument`: "Play this instrument" / "Play this exactly" on a post, Play in
     * My instruments, or a generated instrument. Plays at once when a session is running;
     * otherwise opens one (with the request's sound when it has one, else the player's own) and
     * plays when it is up. With a session already starting, a request without a sound joins that
     * start; one with a sound is refused by `trySharedSound` and dropped.
     */
    fun play(request: PlayInstrumentRequest) {
        navigator.dismissSheet()
        if (services.engine.isRunning.value) return playNow(request)
        pending = request
        val sound = request.sound
        if (sound != null) navigator.trySharedSound(sound) else navigator.startSession()
    }

    /** For the navigator: a session is running (iOS `onChange(of: engine.isRunning)`, after the lesson). */
    internal fun onSessionRunning() {
        val request = pending ?: return
        pending = null
        playNow(request)
    }

    /**
     * For the navigator: the two places iOS sets `pendingInstrument = nil` without playing it.
     * The unlock screen closed with the sound still locked (`resumeUnlockedSound`), and a posted
     * sound was refused because a session is running or starting (`trySharedSound`).
     */
    internal fun dropPending() {
        pending = null
    }

    /**
     * iOS `playInstrument`: the instrument changes only the layout; the sound changes only for
     * "Play this exactly". A sound that cannot be applied is explained and the instrument still
     * plays, with the player's own sound.
     */
    internal fun playNow(request: PlayInstrumentRequest) {
        val engine = services.engine
        val sound = request.sound?.takeIf { engine.applySoundSetup(it, services.store) }
        if (request.sound != null && sound == null) {
            navigator.showError(DefaultAppNavigator.ALERT_TITLE, DefaultAppNavigator.SETUP_UNAVAILABLE)
        }
        engine.playInstrument(request.document, request.sourceVideoId)
        sound?.let { engine.routeWheelSound(it.useSoundFont) }
    }
}
