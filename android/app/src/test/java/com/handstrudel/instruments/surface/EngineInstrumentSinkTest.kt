package com.handstrudel.instruments.surface

import com.handstrudel.engine.instruments.EngineInstrumentSink
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.models.PARAM_MAP
import org.junit.Assert.assertEquals
import org.junit.Test

// Owner: surfaces. iOS `EngineInstrumentSink` (`iOS/Engine/InstrumentSurfacePlayer.swift`
// 320-411): where a played surface's notes, hits and expressions go, tested through a fake
// engine `Output`. (The file lives here because the test tree of `engine/instruments` is format's.)
class EngineInstrumentSinkTest {
    private class FakeOutput(var sampler: Boolean) : EngineInstrumentSink.Output {
        val log = ArrayList<String>()
        val pending = ArrayList<Pair<Double, () -> Unit>>()

        override fun startSampler(): Boolean = sampler
        override fun samplerNoteOn(voice: String, midi: Int, velocity: Double) { log += "sf.on:$voice:$midi:$velocity" }
        override fun samplerRelease(voice: String) { log += "sf.release:$voice" }
        override fun synthNoteOn(voice: String, midi: Int, velocity: Double) { log += "synth.on:$voice:$midi:$velocity" }
        override fun synthNoteOff(voice: String) { log += "synth.off:$voice" }
        override fun synthPlayNote(midi: Int, velocity: Double, duration: Double) { log += "synth.play:$midi:$velocity:$duration" }
        override fun playHit(type: String) { log += "hit:$type" }
        override fun setSynthParam(id: String, value: Double) { log += "param:$id=$value" }
        override fun noteHaptic() { log += "haptic.note" }
        override fun drumHaptic() { log += "haptic.drum" }
        override fun setLastNote(name: String) { log += "last:$name" }
        override fun setLastDrumHit(type: String) { log += "lastDrum:$type" }
        override fun after(seconds: Double, action: () -> Unit) { pending += seconds to action }
    }

    @Test
    fun heldNotesGoToTheSynthWithoutTheSampler() {
        val out = FakeOutput(sampler = false)
        val sink = EngineInstrumentSink(out)
        sink.noteOn("inst-touch1-0", 60, 0.75)
        sink.noteOff("inst-touch1-0")
        assertEquals(listOf("synth.on:inst-touch1-0:60:0.75", "last:C4", "haptic.note", "synth.off:inst-touch1-0"), out.log)
    }

    @Test
    fun aVoiceIsReleasedWhereItStarted() {
        val out = FakeOutput(sampler = true)
        val sink = EngineInstrumentSink(out)
        sink.noteOn("a", 62, 0.6)
        out.sampler = false // the player turned the SoundFont off while the note sounded
        sink.noteOn("b", 64, 0.6)
        sink.noteOff("a")
        sink.noteOff("b")
        assertEquals(
            listOf("sf.on:a:62:0.6", "last:D4", "haptic.note", "synth.on:b:64:0.6", "last:E4", "haptic.note", "sf.release:a", "synth.off:b"),
            out.log,
        )
    }

    @Test
    fun oneShotsThroughTheSamplerReleaseAfterTheirDuration() {
        val out = FakeOutput(sampler = true)
        val sink = EngineInstrumentSink(out)
        sink.oneShot(listOf(60, 64), 0.6, 0.5)
        assertEquals(listOf("sf.on:inst-shot-1:60:0.6", "sf.on:inst-shot-2:64:0.6", "last:C4", "haptic.note"), out.log)
        assertEquals(listOf(0.5, 0.5), out.pending.map { it.first })
        out.pending.forEach { it.second() }
        assertEquals(listOf("sf.release:inst-shot-1", "sf.release:inst-shot-2"), out.log.takeLast(2))
    }

    @Test
    fun oneShotsThroughTheSynth() {
        val out = FakeOutput(sampler = false)
        EngineInstrumentSink(out).oneShot(listOf(67), 0.75, 0.5)
        assertEquals(listOf("synth.play:67:0.75:0.5", "last:G4", "haptic.note"), out.log)
    }

    @Test
    fun drumsHitWithTheDrumHaptic() {
        val out = FakeOutput(sampler = true)
        EngineInstrumentSink(out).drum(InstrumentLayout.Drum.HIHAT)
        assertEquals(listOf("hit:hihat", "haptic.drum", "lastDrum:hihat"), out.log)
    }

    @Test
    fun expressionsMapOntoTheParametersRange() {
        val out = FakeOutput(sampler = false)
        val sink = EngineInstrumentSink(out)
        for (parameter in InstrumentLayout.Expression.entries) {
            val def = PARAM_MAP.getValue(parameter.paramId)
            out.log.clear()
            sink.expression(parameter, 0.25)
            assertEquals(listOf("param:${def.id}=${def.min + 0.25 * (def.max - def.min)}"), out.log)
        }
    }
}
