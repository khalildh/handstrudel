package com.handstrudel.engine.instruments

import com.handstrudel.engine.HandStrudelEngine
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.surface.InstrumentSoundSink

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Engine sink", 3.4). Created by the 1.0.3
// seams commit as a stub: every call is a no-op. Surfaces ports the `InstrumentSoundSink`
// extension of `iOS/Engine/InstrumentSurfacePlayer.swift` here (sampler or synth, drums,
// expressions, haptics, note capture), using the engine's `internal` members.

/** The surface player's notes, drums and expressions, voiced by the engine with the player's sound. */
@Suppress("unused") // `engine` is for surfaces.
internal class EngineInstrumentSink(private val engine: HandStrudelEngine) : InstrumentSoundSink {
    override fun noteOn(voice: String, midi: Int, velocity: Double) = Unit
    override fun noteOff(voice: String) = Unit
    override fun oneShot(midis: List<Int>, velocity: Double, duration: Double) = Unit
    override fun drum(drum: InstrumentLayout.Drum) = Unit
    override fun expression(parameter: InstrumentLayout.Expression, value: Double) = Unit
}
