package com.handstrudel.ui.nav

import android.content.ContextWrapper
import com.handstrudel.app.AppAnalytics
import com.handstrudel.app.AppServices
import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.app.NoopAppAnalytics
import com.handstrudel.app.NoopReviewPrompt
import com.handstrudel.app.StoreBackedAppPrefs
import com.handstrudel.capture.NoopCaptureController
import com.handstrudel.engine.PlayInput
import com.handstrudel.engine.StudioEngine
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.models.MusicKey
import com.handstrudel.models.SOUNDFONT_INSTRUMENTS
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.models.SoundSetupMode
import com.handstrudel.social.SignedOutAuthSession
import com.handstrudel.store.StoreGate
import com.handstrudel.store.UnconfiguredStoreGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.lang.reflect.Proxy
import java.util.UUID

// Shared support for `DefaultAppNavigator` tests (1.0.2). Frozen after the seams commit: store,
// stage and growth use it for the tests of their own navigator flow and do not edit it.
// 1.0.3: the seams commit added `playedInstruments` and `routedWheelSound`; frozen again.

/**
 * The session half of a [StudioEngine], enough for the navigator: `isRunning`, `status`, the
 * selected scale, `applySoundSetup` and `start` / `stop`. Every other member answers with a
 * default (null, false, 0), so tests must not depend on them.
 *
 * Built with a [Proxy] because `StudioEngine` has far too many members to implement by hand
 * and grows with every workstream.
 */
class FakeSessionEngine {
    val isRunning = MutableStateFlow(false)
    val status = MutableStateFlow("tap start")
    val selectedScale = MutableStateFlow<ScaleSelection>(ScaleSelection.PENTATONIC)

    /** What `start` does. Default: the session is running at once. Set `{}` to stay "starting". */
    var onStart: () -> Unit = { isRunning.value = true }

    /** Names of the session calls the navigator made, in order (`start`, `stop`, `switchMode`, …). */
    val calls = mutableListOf<String>()

    /** Setups the engine accepted in `applySoundSetup`. */
    val applied = mutableListOf<SoundSetup>()

    /** 1.0.3: the documents `playInstrument(document, sourceVideoId)` was called with, and their source posts. */
    val playedInstruments = mutableListOf<Pair<InstrumentDocument, UUID?>>()

    /** 1.0.3: the arguments of `routeWheelSound`. */
    val routedWheelSound = mutableListOf<Boolean>()

    val engine: StudioEngine = Proxy.newProxyInstance(
        StudioEngine::class.java.classLoader, arrayOf(StudioEngine::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "isRunning" -> isRunning
            "getStatus" -> status
            "getSelectedScale" -> selectedScale
            "setScale" -> { calls += "setScale"; selectedScale.value = args[0] as ScaleSelection; null }
            "applySoundSetup" -> {
                val setup = args[0] as SoundSetup
                val store = args[1] as StoreGate
                // The real engine's rule: valid, and everything it needs is unlocked.
                (setup.isValid && setup.requiredPacks.all { store.isUnlocked(it) }).also { if (it) applied += setup }
            }
            "start" -> { calls += "start"; onStart(); null }
            "stop" -> { calls += "stop"; isRunning.value = false; null }
            "playInstrument" -> {
                calls += "playInstrument"
                if (args.size == 2) playedInstruments += (args[0] as InstrumentDocument) to (args[1] as UUID?)
                null
            }
            "routeWheelSound" -> { calls += "routeWheelSound"; routedWheelSound += args[0] as Boolean; null }
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            "toString" -> "FakeSessionEngine"
            else -> {
                calls += method.name
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        }
    } as StudioEngine

    /** Ends the session the way the real engine reports it. */
    fun stop() {
        isRunning.value = false
    }
}

/** A free, valid setup (the one `DeepLinkRouterTest` uses). */
val FREE_SETUP = SoundSetup(
    instrument = "grand_piano", waveform = "sawtooth", key = MusicKey.C, scale = ScaleSelection.PENTATONIC,
    progression = "free", mode = SoundSetupMode.SCALE_CHORD_MELODY, bpm = 120.0, useSoundFont = true,
    autoStrum = false, padVolume = 0.6, gridOctave = 3, gridRange = 2,
)

/** A valid setup that needs Pro (a premium SoundFont instrument). */
val PRO_SETUP: SoundSetup = FREE_SETUP.copy(instrument = SOUNDFONT_INSTRUMENTS.first { it.isPremium }.id)

/** A setup no engine can open. */
val INVALID_SETUP: SoundSetup = FREE_SETUP.copy(instrument = "no_such_instrument")

/**
 * Services for a navigator test: touch input (no camera permission on the JVM), signed out,
 * no capture. Pass a [store] or [analytics] fake to observe them.
 */
fun navigatorServices(
    engine: FakeSessionEngine,
    store: StoreGate = UnconfiguredStoreGate(),
    analytics: AppAnalytics? = null,
): AppServices {
    val prefs = StoreBackedAppPrefs(InMemoryPrefsStore())
    prefs.setStudioPlayInput(PlayInput.TOUCH)
    return AppServices(
        prefs = prefs,
        analytics = analytics ?: NoopAppAnalytics(prefs),
        engine = engine.engine,
        store = store,
        auth = SignedOutAuthSession(),
        capture = NoopCaptureController(),
        reviewPrompt = NoopReviewPrompt(),
    )
}

/**
 * A navigator whose collectors run eagerly and are cancelled with the test. Timers (the 20 s
 * start watchdog, a flow's delay) run on the test's virtual clock: use `advanceTimeBy`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.testNavigator(services: AppServices): DefaultAppNavigator =
    DefaultAppNavigator(
        services,
        CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        ContextWrapper(null),
    )
