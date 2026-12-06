package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.InstrumentTestSupport
import com.handstrudel.instruments.surface.SurfaceTestSupport.begin
import com.handstrudel.instruments.surface.SurfaceTestSupport.center
import com.handstrudel.instruments.surface.SurfaceTestSupport.move
import com.handstrudel.instruments.surface.SurfaceTestSupport.player
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Owner: surfaces. Port of the "Playing" tests of `iOST/InstrumentLayoutTests.swift`, with the
// starter instruments read from the repo's `shared/instruments/library`, plus the player rules
// of docs/android-1.0.3-parity.md 1.2 "Playing a surface".
class InstrumentSurfacePlayerTest {

    @Test
    fun testNotesFollowThePlayersKeyAndScale() {
        val (player, sink) = player("note-grid")
        player.begin("t1", center(player, 6)) // degree 0, bottom left
        player.end("t1")
        player.begin("t2", center(player, 2)) // degree 8 = second degree, an octave up
        player.end("t2")
        assertEquals(listOf("on:60", "on:74"), sink.notes)
        assertEquals("hold releases on lift", 2, sink.offs.size)

        // Same instrument, different player settings: different notes.
        val (pentatonic, other) = player("note-grid", MusicKey.D, Scale.PENTATONIC)
        pentatonic.begin("t1", center(pentatonic, 6))
        pentatonic.begin("t2", center(pentatonic, 2)) // degree 8 of 5 = 4th degree up an octave
        assertEquals(listOf("on:62", "on:81"), other.notes)
    }

    @Test
    fun testChordsFollowTheProgressionAndChordTonesFollowTheHeldChord() {
        val (player, sink) = player("strum-ladder")
        player.begin("tone", center(player, 4), hand = null) // root of the resting chord (I = C)
        player.end("tone")
        player.begin("chord", center(player, 1)) // progression slot 1 = V = G
        player.begin("tone", center(player, 5)) // third of G
        assertEquals(listOf("play:60", "on:55", "on:59", "on:62", "play:71"), sink.notes)
        assertEquals(4, player.heldChordDegree.value)
        player.end("chord")
        assertEquals("chord tones keep following the last chord", 4, player.heldChordDegree.value)

        // A tracked right hand can't play the left hand's chord rungs.
        player.begin("hand-right", center(player, 0), InstrumentLayout.Hand.RIGHT)
        assertEquals(5, sink.notes.size)
    }

    @Test
    fun testDraggingAcrossKeysReplaysAndOctaveBandsShift() {
        val (player, sink) = player("scale-keys")
        val first = center(player, 0)
        player.begin("t", first)
        player.move("t", first.first, first.second + 10) // same zone, same band: nothing new
        player.move("t", center(player, 1))
        player.move("t", center(player, 1).first, SurfaceTestSupport.TOP + 10) // top band
        player.end("t")
        assertEquals(listOf("on:60", "on:62", "on:74"), sink.notes)
        assertEquals(3, sink.offs.size)
    }

    @Test
    fun testLatchKeepsChordsUntilTappedAgain() {
        val (player, sink) = player("chord-ring")
        player.begin("t", center(player, 2))
        player.end("t")
        assertEquals("slot 2 = vi = A minor", listOf("on:57", "on:60", "on:64"), sink.notes)
        assertFalse("still sounding after lift", sink.events.any { it.startsWith("off:") })
        assertEquals(setOf(2), player.latchedZones.value)
        player.begin("t", center(player, 2))
        player.end("t")
        assertEquals(3, sink.offs.size)
        assertEquals(emptySet<Int>(), player.latchedZones.value)
    }

    @Test
    fun testDrumsAndBassAndExpressionZones() {
        val (drums, drumSink) = player("beat-box")
        drums.begin("a", center(drums, 2))
        drums.begin("b", center(drums, 5))
        assertEquals("hit:kick", drumSink.events.first())
        assertEquals("bass root an octave down", listOf("on:48"), drumSink.notes)

        val (synth, sink) = player("synth-pads")
        val strip = synth.geometry!!.shape(5).bounds
        synth.begin("f", strip.left + 1, strip.midY)
        synth.move("f", strip.right + 40, strip.top - 80) // captured: keeps controlling
        assertEquals(listOf("fx:filter=0.00", "fx:filter=1.00"), sink.events)
    }

    @Test
    fun testLatchedOrbsPlayAtEveryMomentOfTheirPulse() {
        val (player, sink) = player("pulse-chords")
        player.setPlayRect(14.0, 158.0, 374.0, 542.0) // iPhone 17 Pro, as the iOS app lays it out
        for (step in 0 until 16) {
            val time = step * 0.25
            player.clock = { time }
            val geometry = player.geometry!!
            for (zone in 0 until 4) {
                val shape = geometry.shape(zone, time)
                assertEquals("t=$time", zone, geometry.hit(shape.anchorX, shape.anchorY, time)?.zone)
            }
        }
        player.begin("a", center(player, 0)); player.end("a")
        player.begin("b", center(player, 3)); player.end("b")
        assertEquals(sink.events.toString(), 6, sink.notes.size)
    }

    // ---- Voices, velocities, durations ----

    @Test
    fun holdVoicesAreNamedAfterTheContactAndChordsAreSofter() {
        val (player, sink) = player("chord-grid") // zone 0: slot 0 (I = C), hold
        player.begin("touch1", center(player, 0))
        assertEquals(
            listOf("on:inst-touch1-0:48:0.6", "on:inst-touch1-1:52:0.6", "on:inst-touch1-2:55:0.6"),
            sink.calls,
        )
        player.end("touch1")
        assertEquals(listOf("off:inst-touch1-0", "off:inst-touch1-1", "off:inst-touch1-2"), sink.calls.drop(3))

        val (notes, noteSink) = player("note-grid")
        notes.begin("touch7", center(notes, 6))
        assertEquals(listOf("on:inst-touch7-0:60:0.75"), noteSink.calls)
    }

    @Test
    fun latchVoicesAreNamedAfterTheZone() {
        val (player, sink) = player("chord-ring")
        player.begin("x", center(player, 1))
        player.end("x")
        assertEquals(
            listOf("on:inst-latch-1-0:55:0.6", "on:inst-latch-1-1:59:0.6", "on:inst-latch-1-2:62:0.6"),
            sink.calls,
        )
        assertEquals(4, player.heldChordDegree.value)
    }

    @Test
    fun aLatchToggleNeedsALandingNotADragIn() {
        val (player, sink) = player("chord-ring")
        player.begin("t", center(player, 0))
        player.move("t", center(player, 1)) // slides into another latch: nothing toggles
        player.end("t")
        assertEquals(setOf(0), player.latchedZones.value)
        assertEquals(3, sink.notes.size)
    }

    @Test
    fun retriggerZonesPlayHalfSecondOneShots() {
        val (player, sink) = player("strum-ladder")
        player.begin("t", center(player, 4))
        assertEquals(listOf("play:60:0.75:0.5"), sink.calls)
        player.end("t")
        assertEquals("a one-shot has nothing to release", 1, sink.calls.size)
    }

    // ---- Expressions ----

    @Test
    fun anExpressionKeepsItsContactUntilItLifts() {
        val (synth, sink) = player("synth-pads")
        val strip = synth.geometry!!.shape(5).bounds
        synth.begin("f", strip.left + strip.width / 2, strip.midY)
        // Over a note pad now: still the filter, no note.
        val pad = center(synth, 3)
        synth.move("f", pad)
        assertTrue(sink.notes.isEmpty())
        assertEquals(setOf(5), synth.activeZones.value.keys)
        synth.end("f")
        assertTrue(synth.activeZones.value.isEmpty())
    }

    @Test
    fun expressionChangesBelowTheThresholdAreNotSent() {
        val (player, sink) = player("note-grid")
        player.setExpression(InstrumentLayout.Expression.REVERB, 0.5)
        player.setExpression(InstrumentLayout.Expression.REVERB, 0.504)
        player.setExpression(InstrumentLayout.Expression.REVERB, 0.506)
        player.setExpression(InstrumentLayout.Expression.REVERB, 2.0)
        player.setExpression(InstrumentLayout.Expression.REVERB, -1.0)
        player.setExpression(InstrumentLayout.Expression.REVERB, Double.NaN)
        assertEquals(listOf("fx:reverb=0.5", "fx:reverb=0.506", "fx:reverb=1.0", "fx:reverb=0.0"), sink.calls)
    }

    // ---- Load and release ----

    @Test
    fun loadNullAndReleaseAllReleaseEveryVoice() {
        val (player, sink) = player("chord-ring")
        player.begin("a", center(player, 0)); player.end("a") // latched
        player.begin("b", center(player, 2)); player.end("b") // latched
        player.releaseAll()
        assertEquals(6, sink.offs.size)
        assertTrue(player.latchedZones.value.isEmpty())
        assertTrue(player.activeZones.value.isEmpty())

        val (keys, keySink) = player("scale-keys")
        keys.begin("a", center(keys, 0))
        keys.begin("b", center(keys, 2))
        keys.load(null)
        assertEquals(listOf("off:inst-a-0", "off:inst-b-0"), keySink.offs)
        assertNull(keys.instrument.value)
        assertNull(keys.heldChordDegree.value)
        assertFalse(keys.isActive("a"))
        // Nothing loaded: contacts play nothing.
        keys.begin("c", 100.0, 300.0)
        assertEquals(2, keySink.notes.size)
    }

    @Test
    fun aWheelIsNotASurface() {
        val (player, _) = player("note-grid")
        player.load(InstrumentLibrary.scaleWheel)
        assertNull(player.instrument.value)
        assertNull(player.geometry)
    }

    @Test
    fun activeZonesKeepWhenTheyLitUp() {
        val (player, _) = player("scale-keys")
        var now = 1.0
        player.clock = { now }
        player.begin("a", center(player, 0))
        now = 2.0
        player.begin("b", center(player, 3))
        assertEquals(mapOf(0 to 1.0, 3 to 2.0), player.activeZones.value)
        player.end("a")
        assertEquals(mapOf(3 to 2.0), player.activeZones.value)
    }

    @Test
    fun beginningAnActiveContactAgainEndsItFirst() {
        val (player, sink) = player("scale-keys")
        player.begin("t", center(player, 0))
        player.begin("t", center(player, 1))
        assertEquals(listOf("on:inst-t-0:60:0.75", "off:inst-t-0", "on:inst-t-0:62:0.75"), sink.calls)
    }

    // ---- The whole starter library ----

    @Test
    fun everyZoneOfEveryStarterInstrumentProducesASound() {
        val starters = InstrumentTestSupport.starterNames()
            .map { it to InstrumentTestSupport.library(it) }
            .filter { (_, spec: InstrumentSpec) -> spec.isSurfaceInstrument }
        assertTrue(starters.size >= 10)
        for ((name, spec) in starters) {
            val zones = spec.layout!!.zones
            for (index in zones.indices) {
                val (player, sink) = player(name)
                player.begin("t", center(player, index))
                player.end("t")
                // A latch rings on until it is tapped again; a hold releases on lift.
                assertTrue("$name zone $index: ${sink.events}", sink.events.isNotEmpty())
                val first = sink.events.first()
                val expected = when (zones[index].role) {
                    InstrumentLayout.Role.DRUM -> "hit:"
                    InstrumentLayout.Role.EXPRESSION -> "fx:"
                    else -> if (zones[index].resolvedBehavior == InstrumentLayout.Behavior.RETRIGGER) "play:" else "on:"
                }
                assertTrue("$name zone $index: $first", first.startsWith(expected))
            }
        }
    }
}
