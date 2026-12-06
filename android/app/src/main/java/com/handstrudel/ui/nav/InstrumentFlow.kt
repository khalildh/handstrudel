package com.handstrudel.ui.nav

import com.handstrudel.app.AppServices
import com.handstrudel.instruments.PlayInstrumentRequest
import kotlinx.coroutines.CoroutineScope

/**
 * The navigator's "play this instrument" half (1.0.3 #121 / #117, seam C of
 * docs/android-1.0.3-parity.md 3.4; iOS `ContentView.openInstrument` / `playInstrument`).
 * Owner: format. `DefaultAppNavigator` is frozen and only delegates here, so format edits this
 * file and nothing else in `ui/nav/`. Keep the two members' signatures: sharing's post sheet
 * and My instruments, and ai's panel, reach them through `AppNavigator.playInstrument`.
 */
class InstrumentFlow(
    private val navigator: DefaultAppNavigator,
    private val services: AppServices,
    @Suppress("unused") private val scope: CoroutineScope, // kept for the owner, like the other flows
) {
    /**
     * iOS `openInstrument`: "Play this instrument" / "Play this exactly" on a post, Play in
     * My instruments, or a generated instrument. Plays at once when a session is running;
     * otherwise opens one (with the request's sound when it has one, else the player's own) and
     * plays when it is up. The waiting request is dropped when that session does not start, and
     * kept while the sound's unlock screen is up (the navigator's pending-action rules).
     */
    fun play(request: PlayInstrumentRequest) {
        navigator.dismissSheet()
        val engine = services.engine
        if (engine.isRunning.value) return playNow(request)
        val sound = request.sound
        if (sound != null) navigator.trySharedSound(sound) { playNow(request) }
        else navigator.startSession { playNow(request) }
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
