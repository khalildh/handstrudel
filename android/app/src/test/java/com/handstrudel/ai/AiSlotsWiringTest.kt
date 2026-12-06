package com.handstrudel.ai

import com.handstrudel.capture.CaptureState
import com.handstrudel.engine.StudioEngine
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.remote.RemoteValues
import com.handstrudel.ui.studio.ai.MakeInstrumentAvailability
import com.handstrudel.ui.studio.ai.MakeInstrumentModel
import com.handstrudel.ui.studio.ai.PanelExit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID

/**
 * What `AiSlots` combines (iOS `ContentView.canMakeInstrument`, the highlighted wheel id) and
 * the adapter the panel uses to reach the real engine.
 */
class AiSlotsWiringTest {
    @After
    fun tearDown() = RemoteKeys.resetForTests()

    private fun canMake(force: Boolean, debug: Boolean, mode: StudioMode = StudioMode.SCALE, capture: CaptureState = CaptureState()) =
        MakeInstrumentAvailability.canMakeInstrument(RemoteKeys.current, force, debug, mode, capture)

    @Test
    fun testTheRemoteKeyTurnsItOnInEveryBuild() {
        assertFalse("default off", canMake(force = false, debug = false))
        assertFalse(canMake(force = false, debug = true))
        RemoteKeys.publish(RemoteValues(aiInstrumentsEnabled = true))
        assertTrue(canMake(force = false, debug = false))
        assertTrue(canMake(force = false, debug = true))
        assertTrue(canMake(force = false, debug = false, mode = StudioMode.SPLIT))
        assertFalse(canMake(force = false, debug = false, mode = StudioMode.GRID))
        assertFalse("hidden while recording", canMake(force = false, debug = false, capture = CaptureState(isRecording = true)))
        RemoteKeys.publish(RemoteValues(aiInstrumentsEnabled = false))
        assertFalse("turned off again", canMake(force = false, debug = false))
    }

    @Test
    fun testTheDebugToggleOnlyInDebugBuilds() {
        assertTrue(canMake(force = true, debug = true))
        assertTrue(canMake(force = true, debug = true, mode = StudioMode.SPLIT))
        assertFalse(canMake(force = true, debug = true, mode = StudioMode.DRUM))
        assertFalse(canMake(force = true, debug = true, capture = CaptureState(countdown = 2)))
        assertFalse("release builds ignore it", canMake(force = true, debug = false))
    }

    @Test
    fun testSettingsEnabledMatchesThePlainFunction() {
        val settings = AIInstrumentSettings(com.handstrudel.app.InMemoryPrefsStore())
        for (remote in listOf(RemoteValues(), RemoteValues(aiInstrumentsEnabled = true))) {
            for (force in listOf(false, true)) {
                settings.setForceAIInstruments(force)
                for (debug in listOf(false, true)) {
                    assertEquals(AIInstrumentSettings.enabled(remote, force, debug), settings.enabled(remote, debug))
                }
            }
        }
    }

    // ---- The engine adapter and the highlighted id ----

    private class Recorder {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        var wheel: InstrumentSpec = InstrumentLibrary.scaleWheel
        val engine: StudioEngine = Proxy.newProxyInstance(
            StudioEngine::class.java.classLoader, arrayOf(StudioEngine::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getWheelInstrument" -> wheel
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "Recorder"
                else -> {
                    calls += method.name to (args?.toList() ?: emptyList())
                    null
                }
            }
        } as StudioEngine
    }

    @Test
    fun testTheAdapterForwardsEveryCallToTheEngine() {
        val recorder = Recorder()
        val engine = MakeInstrumentModel.Engine.of(recorder.engine)
        val document = InstrumentDocument.fromJson(AIFixtures.instrument())
        val post = UUID.randomUUID()
        engine.playInstrument(document, post)
        engine.playInstrument(document.spec)
        engine.setKey(MusicKey.D)
        engine.setScale(ScaleSelection.PENTATONIC)
        assertEquals(
            listOf(
                "playInstrument" to listOf(document, post),
                "playInstrument" to listOf(document.spec),
                "setKey" to listOf(MusicKey.D),
                "setScale" to listOf(ScaleSelection.PENTATONIC),
            ),
            recorder.calls,
        )
    }

    @Test
    fun testHighlightedIdIsTheWheelInstrumentOnStage() {
        val recorder = Recorder()
        assertEquals(InstrumentLibrary.scaleWheel.id, MakeInstrumentAvailability.highlightedId(recorder.engine))
        recorder.wheel = AIFixtures.generated().spec
        assertEquals(AIFixtures.ID, MakeInstrumentAvailability.highlightedId(recorder.engine))
    }

    // ---- The panel's exit ----

    @Test
    fun testThePanelIsRemovedOnlyAfterItsExitAnimation() {
        assertFalse("showing", PanelExit.finished(targetVisible = true, currentVisible = true, idle = true))
        assertFalse("still entering", PanelExit.finished(targetVisible = true, currentVisible = false, idle = false))
        assertFalse("leaving", PanelExit.finished(targetVisible = false, currentVisible = true, idle = false))
        assertTrue("gone", PanelExit.finished(targetVisible = false, currentVisible = false, idle = true))
    }
}
