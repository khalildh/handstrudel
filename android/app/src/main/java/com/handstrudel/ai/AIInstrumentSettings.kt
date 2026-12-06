package com.handstrudel.ai

import android.util.Log
import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.app.PrefsStore
import com.handstrudel.remote.RemoteValues
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Owner: ai (docs/android-1.0.3-parity.md 1.5, 2.5).

/**
 * The two stored switches of "Make an instrument":
 * - iOS `AIInstrumentConsent` (`aiInstrumentConsent.v1`): one-time consent before the first
 *   prompt leaves the device.
 * - iOS `forceAIInstruments` user default (debug builds only): the "Make an instrument (AI)"
 *   toggle in the Play tab, which turns the feature on whatever remote config says.
 */
class AIInstrumentSettings(private val prefs: PrefsStore) {
    private val force = MutableStateFlow(readBool(FORCE_KEY))
    private val consent = MutableStateFlow(readBool(CONSENT_KEY))

    /** iOS `AIInstrumentConsent.hasConsented`. */
    val hasConsented: StateFlow<Boolean> = consent.asStateFlow()

    fun setConsented(value: Boolean) {
        consent.value = value
        prefs.putString(CONSENT_KEY, value.toString())
    }

    /** The debug toggle. Read only in debug builds (see [enabled]). */
    val forceAIInstruments: StateFlow<Boolean> = force.asStateFlow()

    fun setForceAIInstruments(value: Boolean) {
        force.value = value
        prefs.putString(FORCE_KEY, value.toString())
    }

    /**
     * iOS `RemoteConfig.aiInstrumentsEnabled`: the remote key `ai_instruments.enabled`, or in
     * debug builds the forced toggle.
     */
    fun enabled(values: RemoteValues, debug: Boolean): Boolean = enabled(values, force.value, debug)

    /**
     * iOS `SupabaseEndpoint.live` in DEBUG builds: a loopback mock of `generate-instrument`
     * (`HANDSTRUDEL_AI_INSTRUMENT_BASE_URL`, `HANDSTRUDEL_AI_INSTRUMENT_TOKEN`). Android has no
     * launch environment, so the two values are stored strings ([DEBUG_BASE_URL_KEY],
     * [DEBUG_TOKEN_KEY]) a tester writes into the app's preferences. Used only when [debug] and
     * the URL's host is exactly `127.0.0.1`, as on iOS; release builds never read them.
     */
    fun debugEndpoint(debug: Boolean): AIInstrumentDebugEndpoint? {
        if (!debug) return null
        val raw = runCatching { prefs.getString(DEBUG_BASE_URL_KEY) }.getOrNull() ?: return null
        val host = runCatching { java.net.URI(raw).host }.getOrNull()
        if (host != "127.0.0.1") return null
        return AIInstrumentDebugEndpoint(raw, runCatching { prefs.getString(DEBUG_TOKEN_KEY) }.getOrNull())
    }

    private fun readBool(key: String): Boolean = runCatching { prefs.getString(key)?.toBooleanStrictOrNull() }.getOrNull() == true

    companion object {
        const val CONSENT_KEY = "aiInstrumentConsent.v1"
        const val FORCE_KEY = "forceAIInstruments"
        const val DEBUG_BASE_URL_KEY = "aiInstrumentDebugBaseURL"
        const val DEBUG_TOKEN_KEY = "aiInstrumentDebugToken"

        /**
         * iOS `RemoteConfig.aiInstrumentsEnabled` on plain values: in debug builds the forced
         * toggle, else the remote key `ai_instruments.enabled`.
         */
        fun enabled(values: RemoteValues, force: Boolean, debug: Boolean): Boolean =
            (debug && force) || values.aiInstrumentsEnabled
    }
}

/** A debug-only loopback `generate-instrument` (iOS UI tests' mock). [token] null means signed out. */
data class AIInstrumentDebugEndpoint(val baseUrl: String, val token: String?)

/**
 * Process holder for ai, set up by `AiLaunch.start`. Before that (and in tests) the settings live
 * in memory and the generator is the real client, which without a session asks to sign in.
 */
object AIInstruments {
    @Volatile
    var settings: AIInstrumentSettings = AIInstrumentSettings(InMemoryPrefsStore())
        internal set

    /** The panel's generator (iOS `AIInstrumentClient()`). */
    val generator: AIInstrumentGenerating by lazy { AIInstrumentClient.live() }

    /**
     * Where the panel's requests and syncs run. Not tied to the panel's composition: on iOS the
     * panel's `Task`s outlive the view, so a result that arrives after the panel closed still
     * plays, and a save's sync still finishes.
     */
    val scope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + uncaughtHandler { e -> Log.w(TAG, "Make an instrument", e) })
    }

    /**
     * Keeps an unexpected throw in a result or sync callback from reaching the main thread's
     * uncaught-exception handler (which would end the process). The model already turns every
     * failure it expects into a message.
     */
    internal fun uncaughtHandler(log: (Throwable) -> Unit): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, e -> runCatching { log(e) } }

    private const val TAG = "AIInstruments"

    fun install(prefs: PrefsStore) {
        settings = AIInstrumentSettings(prefs)
    }
}
