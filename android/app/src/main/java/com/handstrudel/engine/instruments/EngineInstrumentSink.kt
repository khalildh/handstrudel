package com.handstrudel.engine.instruments

import android.os.Handler
import android.os.Looper
import com.handstrudel.engine.HandStrudelEngine
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.surface.InstrumentSoundSink
import com.handstrudel.models.PARAM_MAP
import com.handstrudel.models.midiNoteName

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Engine sink", 3.4). Port of
// `EngineInstrumentSink` in `iOS/Engine/InstrumentSurfacePlayer.swift`.
//
// The routing talks to the engine through `Output`, because `HandStrudelEngine` needs an Android
// `Context` and the native core and cannot be built in a JVM test; with a fake `Output` the
// rules are tested directly (`EngineInstrumentSinkTest`). The engine builds the sink with
// `EngineInstrumentSink(this)`.
//
// Not on Android: iOS also forwards every note and hit to the jam session (`holdJamVoice`,
// `releaseJamVoice`, `shareJamNotes`, `jamSession.sendEvent`) and to the loop recorder
// (`loopRecorder.recordEvent`). The Android engine has neither (1.0.2: no SharePlay equivalent,
// loops are captured audio), so there is nothing to forward to. If the Android engine ever gets
// a jam session or an event loop recorder, forward notes, one-shots and drum hits here as iOS
// `EngineInstrumentSink` does (recorded in docs/android-1.0.3-parity.md, section 6).
//
// Notes reach the take's note capture ("Learn to play") the way wheel notes do: the sampler and
// the synth report every note they sound to `engine.noteCapture` themselves.

/**
 * Sends a played instrument through the engine's existing paths: the Strudel synth (or the
 * native SoundFont sampler when the player picked it for Scale mode) and the drum voices.
 */
internal class EngineInstrumentSink(private val output: Output) : InstrumentSoundSink {

    /** What the sink needs from the engine. */
    interface Output {
        /** iOS `usesSoundFont`: the player voices Scale mode through the sampler, and the sampler is up. */
        fun startSampler(): Boolean
        fun samplerNoteOn(voice: String, midi: Int, velocity: Double)
        /** iOS `soundFontEngine.releaseTemporaryVoice`. */
        fun samplerRelease(voice: String)
        /** iOS `strudelBridge.noteOn(hand:midi:waveform:velocity:)` with the player's waveform. */
        fun synthNoteOn(voice: String, midi: Int, velocity: Double)
        fun synthNoteOff(voice: String)
        /** iOS `strudelBridge.playNote(midi:waveform:velocity:duration:)` with the player's waveform. */
        fun synthPlayNote(midi: Int, velocity: Double, duration: Double)
        /** iOS `strudelBridge.playHit`. */
        fun playHit(type: String)
        /** iOS `engine.smoothed[id] = value` and `strudelBridge.setSynthParam(id, value:)`. */
        fun setSynthParam(id: String, value: Double)
        fun noteHaptic()
        fun drumHaptic()
        fun setLastNote(name: String)
        fun setLastDrumHit(type: String)
        /** Runs [action] on the main thread after [seconds]. */
        fun after(seconds: Double, action: () -> Unit)
    }

    constructor(engine: HandStrudelEngine) : this(EngineOutput(engine))

    /** Held voices that went to the sampler, so their release goes there too. */
    private val nativeVoices = HashSet<String>()
    private var oneShotCount = 0

    override fun noteOn(voice: String, midi: Int, velocity: Double) {
        if (output.startSampler()) {
            nativeVoices += voice
            output.samplerNoteOn(voice, midi, velocity)
        } else {
            output.synthNoteOn(voice, midi, velocity)
        }
        output.setLastNote(midiNoteName(midi))
        output.noteHaptic()
    }

    override fun noteOff(voice: String) {
        if (nativeVoices.remove(voice)) output.samplerRelease(voice) else output.synthNoteOff(voice)
    }

    override fun oneShot(midis: List<Int>, velocity: Double, duration: Double) {
        if (output.startSampler()) {
            for (midi in midis) {
                oneShotCount += 1
                val voice = "inst-shot-$oneShotCount"
                output.samplerNoteOn(voice, midi, velocity)
                output.after(duration) { output.samplerRelease(voice) }
            }
        } else {
            for (midi in midis) output.synthPlayNote(midi, velocity, duration)
        }
        midis.firstOrNull()?.let { output.setLastNote(midiNoteName(it)) }
        output.noteHaptic()
    }

    override fun drum(drum: InstrumentLayout.Drum) {
        output.playHit(drum.raw)
        output.drumHaptic()
        output.setLastDrumHit(drum.raw)
    }

    override fun expression(parameter: InstrumentLayout.Expression, value: Double) {
        val def = PARAM_MAP[parameter.paramId] ?: return
        output.setSynthParam(def.id, def.min + value * (def.max - def.min))
    }

    /** The real engine behind [Output]. */
    private class EngineOutput(private val engine: HandStrudelEngine) : Output {
        private val main = Handler(Looper.getMainLooper())

        override fun startSampler(): Boolean =
            engine.scaleUseSoundFont.value && engine.soundFont.startIfNeeded(engine.instrumentProgram)

        override fun samplerNoteOn(voice: String, midi: Int, velocity: Double) = engine.soundFont.noteOn(voice, midi, velocity)
        override fun samplerRelease(voice: String) = engine.soundFont.releaseTemporaryVoice(voice)
        override fun synthNoteOn(voice: String, midi: Int, velocity: Double) = engine.strudel.noteOn(voice, midi, engine.waveform, velocity)
        override fun synthNoteOff(voice: String) = engine.strudel.noteOff(voice)
        override fun synthPlayNote(midi: Int, velocity: Double, duration: Double) =
            engine.strudel.playNote(midi, engine.waveform, velocity, duration)

        override fun playHit(type: String) = engine.strudel.playHit(type)

        override fun setSynthParam(id: String, value: Double) {
            engine.smoothed[id] = value
            engine.strudel.setSynthParam(id, value)
        }

        override fun noteHaptic() = engine.haptics.noteTrigger()
        override fun drumHaptic() = engine.haptics.drumHit()

        override fun setLastNote(name: String) {
            engine.lastGridNote = name
        }

        override fun setLastDrumHit(type: String) {
            engine.lastDrumHit = type
        }

        override fun after(seconds: Double, action: () -> Unit) {
            main.postDelayed(action, (seconds * 1000).toLong())
        }
    }
}
