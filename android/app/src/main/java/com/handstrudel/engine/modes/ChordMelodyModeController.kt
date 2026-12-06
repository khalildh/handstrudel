package com.handstrudel.engine.modes

import com.handstrudel.engine.HandStrudelEngine
import com.handstrudel.engine.HandsState
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.InstrumentWheelGeometry
import com.handstrudel.instruments.WheelRules
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.NoteCaptureRole
import com.handstrudel.models.PARAM_MAP
import com.handstrudel.models.ScaleSelection
import uniffi.handstrudel_core.ChordMelodyAction
import uniffi.handstrudel_core.ChordToneTables
import uniffi.handstrudel_core.Layout

/**
 * Port of iOS `ChordMelodyModeController` (Strudel-voiced chord+melody: Chord+Melody
 * zones, and Radial/Split/Scale with "Voice through SoundFont" off).
 */
internal class ChordMelodyModeController : ModeController {
    private var lastBeat = -1

    override fun tick(engine: HandStrudelEngine) {
        val manager = engine.chordMelodyManager
        prepareManager(engine)
        val actions = manager.tick(
            engine.currentHands.core(), toneTables(engine), engine.quantizeOn,
            engine.quantize.boundaryCrossed(engine.nowSeconds()),
        )
        val strudel = engine.strudel
        for (action in actions) {
            when (action) {
                is ChordMelodyAction.PadOn -> {
                    publishChord(engine, action.degree)
                    action.midiNotes.forEachIndexed { i, midi -> strudel.noteOn("pad$i", midi, "triangle", engine.padVolume) }
                }
                is ChordMelodyAction.PadSlide -> {
                    publishChord(engine, action.degree)
                    action.midiNotes.forEachIndexed { i, midi -> strudel.noteSlide("pad$i", midi) }
                }
                is ChordMelodyAction.PadOff -> for (i in 0 until 4) strudel.noteOff("pad$i")
                is ChordMelodyAction.ChordAccent -> {
                    for (midi in action.midiNotes) {
                        strudel.playNote(midi, engine.waveform, action.velocity * 0.5, 0.5, capture = NoteCaptureRole.CHORD)
                    }
                    engine.haptics.noteTrigger()
                }
                is ChordMelodyAction.MelodyOn -> {
                    strudel.noteOn(action.hand, action.midi, engine.waveform, action.velocity)
                    engine.haptics.noteTrigger()
                    engine.lastGridNote = action.name
                }
                is ChordMelodyAction.MelodyOff -> strudel.noteOff(action.hand)
                is ChordMelodyAction.MelodySlide -> {
                    strudel.noteSlide(action.hand, action.midi)
                    engine.lastGridNote = action.name
                }
            }
        }
        publishZonesIfNeeded(engine, actions.isNotEmpty())

        // Melody-hand X → low-pass cutoff (timbre). The hand is chosen with the manager's swap
        // (iOS 1.0.3 `chordMelodyModeManager.swapHands`: the wheel instrument's chord side).
        val melodyHand = if (engine.swapHandsOn) engine.currentHands.left else engine.currentHands.right
        val lpf = PARAM_MAP["lpf"]
        if (melodyHand != null && lpf != null) {
            val mapped = lpf.min + melodyHand.pinchX.coerceIn(0.0, 1.0) * (lpf.max - lpf.min)
            engine.smoothed["lpf"] = mapped
            strudel.setSynthParam("lpf", mapped)
        }

        // Auto-strum: re-articulate the held chord on each beat.
        val chordMidi = manager.currentChordMidi()
        if (engine.autoStrum && chordMidi.isNotEmpty() && engine.currentBeat.value != lastBeat) {
            lastBeat = engine.currentBeat.value
            for (midi in chordMidi) strudel.playNote(midi, engine.waveform, 0.25, 0.4, capture = NoteCaptureRole.CHORD)
        }
        engine.evaluateDrumLoopsIfChanged("chordmelody")
    }

    companion object {
        private var preparedManager: Any? = null
        private var preparedLayout: Any? = null
        private var preparedSwap: Boolean? = null
        private var preparedGeometry: InstrumentWheelGeometry? = null
        private var preparedMelodyBand: Boolean? = null
        private var preparedVideoAspect = Double.NaN
        private var preparedScreenAspect = Double.NaN

        /**
         * iOS `configureWheelManager()`: push layout, wheel radii, note band, hand swap and
         * aspects into the manager when they change. In Split and Scale modes the first four
         * come from the playing instrument file (1.0.3). They are plain setters in Rust, and each
         * Rust call costs a slow phone a noticeable slice of a frame.
         */
        fun prepareManager(engine: HandStrudelEngine) {
            val manager = engine.chordMelodyManager
            if (manager !== preparedManager) {
                preparedManager = manager; preparedLayout = null; preparedSwap = null
                preparedGeometry = null; preparedMelodyBand = null
                preparedVideoAspect = Double.NaN; preparedScreenAspect = Double.NaN
            }
            val config = engine.wheelManagerConfig
            val layout = engine.layout
            if (layout != preparedLayout) { manager.setLayout(layout); preparedLayout = layout }
            val geometry = config.geometry
            if (geometry != preparedGeometry) {
                // The file's `radius` only drives drawing and touch; the hand radius stays the
                // manager's for every wheel, as on iOS.
                manager.setGeometry(geometry.restRadius, geometry.octaveBandRadius); preparedGeometry = geometry
            }
            val band = config.melodyOctaveBand
            if (band != preparedMelodyBand) { manager.setMelodyOctaveBand(band); preparedMelodyBand = band }
            val swap = config.swapHands
            if (swap != preparedSwap) { manager.setSwapHands(swap); preparedSwap = swap }
            val video = engine.handTracker.videoAspect
            val screen = engine.screenAspect
            if (video != preparedVideoAspect || screen != preparedScreenAspect) {
                manager.setAspects(video, screen); preparedVideoAspect = video; preparedScreenAspect = screen
            }
        }

        /**
         * iOS `chordMelodyTones` (1.0.3) as tables per degree: chord = `rules.chordTones` (the
         * player's voicing), melody = `rules.noteLanes` (the voiced chord × 3 octaves, or one
         * scale octave), where the rules are the wheel instrument's in Split and Scale modes and
         * the Split built-in's elsewhere ([HandStrudelEngine.toneRules]).
         */
        private data class TablesKey(
            val key: MusicKey, val scale: ScaleSelection, val noteSource: InstrumentSpec.NoteSource, val voicing: ChordVoicing,
        )

        private var tablesKey: TablesKey? = null
        private var tables: ChordToneTables? = null

        /** [buildToneTables], rebuilt only when the key, scale, note source or chord voicing changes (ticks every frame). */
        fun toneTables(engine: HandStrudelEngine): ChordToneTables {
            val rules = engine.toneRules
            val key = TablesKey(engine.key, engine.scale, rules.noteSource, rules.voicing)
            if (key == tablesKey) tables?.let { return it }
            return buildToneTables(key, rules).also { tablesKey = key; tables = it }
        }

        private fun buildToneTables(k: TablesKey, rules: WheelRules): ChordToneTables {
            // Progressions use degrees 0–6; chordNotes wraps them for shorter scales (iOS closures do too).
            val degrees = 0 until maxOf(7, k.scale.intervals.size)
            val chord = degrees.map { d -> rules.chordTones(k.key, k.scale, d) }
            val melody = degrees.map { d -> rules.noteLanes(k.key, k.scale, d) }
            return ChordToneTables(chord, melody)
        }

        fun publishChord(engine: HandStrudelEngine, degree: Int) {
            val shift = engine.chordMelodyManager.currentOctaveShift()
            engine.updateChordMelodyDisplay {
                it.copy(currentChordName = engine.chordName(degree), currentDegree = degree, octaveShift = shift)
            }
        }

        /** Publish zones every frame (touch overrides change state without actions). */
        private var publishedHands: HandsState? = null
        private var publishedAtNanos = 0L

        /**
         * [publishZones] when the hands changed or something played, otherwise at most every
         * [IDLE_PUBLISH_NANOS] (touch overrides change state without actions). Each publish is
         * about ten Rust calls, which cost a slow phone most of its frame budget at 60 Hz.
         */
        fun publishZonesIfNeeded(engine: HandStrudelEngine, played: Boolean) {
            val now = System.nanoTime()
            if (!played && engine.currentHands === publishedHands && now - publishedAtNanos < IDLE_PUBLISH_NANOS) return
            publishedHands = engine.currentHands
            publishedAtNanos = now
            publishZones(engine)
        }

        private const val IDLE_PUBLISH_NANOS = 50_000_000L

        /**
         * How many melody lanes the chord-tone overlays draw. The degree falls back the way the
         * iOS overlays do: Zones uses degree 0; the wheels use the first zone's degree.
         */
        private fun melodyLaneCount(engine: HandStrudelEngine, degree: Int?, zoneDegrees: List<Int>): Int {
            val fallback = if (engine.layout == Layout.GRID) 0 else zoneDegrees.firstOrNull() ?: 0
            return engine.wheelMelodyLanes(degree ?: fallback).size
        }

        fun publishZones(engine: HandStrudelEngine) {
            val manager = engine.chordMelodyManager
            val zones = manager.currentZones(engine.currentHands.core())
            val degree = manager.currentChordDegree()
            engine.updateChordMelodyDisplay { d ->
                var next = d.copy(
                    chordHandLane = zones.chordZoneIndex,
                    chordZoneIndex = zones.chordZoneIndex,
                    melodyLane = zones.melodyLane,
                    octaveShift = manager.currentOctaveShift(),
                    melodyOctaveShift = manager.currentMelodyOctaveShift(),
                    zoneDegrees = manager.zoneDegrees(),
                    isChordHandPinching = manager.isChordHandPinching(),
                    isMelodyHandPinching = manager.isMelodyHandPinching(),
                    chordResting = zones.chordResting,
                    melodyResting = zones.melodyResting,
                    // The instrument's note lanes (1.0.3 `rules.noteLanes`): one per scale note on
                    // the Scale wheel; the voiced chord × 3 octaves on the chord-tone wheels
                    // (9 with triads, 12 with 7ths).
                    melodyLaneCount = melodyLaneCount(engine, degree ?: d.currentDegree, manager.zoneDegrees()),
                )
                if (degree != null) next = next.copy(currentDegree = degree, currentChordName = engine.chordName(degree))
                else if (zones.chordZoneIndex != null && d.currentDegree == null) {
                    next = next.copy(currentChordName = engine.chordName(manager.degreeForZone(zones.chordZoneIndex!!)))
                }
                next
            }
        }
    }
}
