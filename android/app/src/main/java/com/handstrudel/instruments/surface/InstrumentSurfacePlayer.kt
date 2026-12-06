package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Playing a surface", 3.4). Created by the
// 1.0.3 seams commit as a stub: the members the engine and the stage call exist and keep the
// loaded instrument, and nothing plays. Surfaces ports `iOS/Engine/InstrumentSurfacePlayer.swift`
// here. Keep the signatures below: `engine/instruments/EngineInstruments.kt` (format) and
// `HandStrudelEngine` call `sink`, `context`, `load` and `releaseAll`.

/**
 * iOS `InstrumentSurfacePlayer`: plays a format 2 instrument from contacts (touches and tracked
 * hands) at screen points. Hit-tests with `InstrumentSurfaceGeometry`, applies each zone's
 * behaviour (hold, latch, retrigger) and sends notes to [sink]. Main thread only.
 */
class InstrumentSurfacePlayer {
    private val _instrument = MutableStateFlow<InstrumentSpec?>(null)
    private val _activeZones = MutableStateFlow<Map<Int, Double>>(emptyMap())
    private val _latchedZones = MutableStateFlow<Set<Int>>(emptySet())
    private val _heldChordDegree = MutableStateFlow<Int?>(null)
    private val _handCursors = MutableStateFlow<List<Pair<Float, Float>>>(emptyList())

    /** The surface instrument being shown and played, or null. */
    val instrument: StateFlow<InstrumentSpec?> = _instrument

    /** Zones being played (by a contact or a latch), with when each lit up. */
    val activeZones: StateFlow<Map<Int, Double>> = _activeZones
    val latchedZones: StateFlow<Set<Int>> = _latchedZones

    /** The chord the chord-tone zones follow: the held chord, else the last one played. */
    val heldChordDegree: StateFlow<Int?> = _heldChordDegree

    /** Where each tracked hand's pinch point is, for the renderer's cursors. */
    val handCursors: StateFlow<List<Pair<Float, Float>>> = _handCursors

    /** Where notes go. The engine sets it when a surface instrument starts playing. */
    var sink: InstrumentSoundSink? = null

    /** The player's music. The engine refreshes it; defaults to C major, I–V–vi–IV. */
    var context: InstrumentMusicContext =
        InstrumentMusicContext(MusicKey.C, ScaleSelection.BuiltIn(Scale.MAJOR), listOf(0, 4, 5, 3))

    /** The play area in the renderer's coordinates. TODO(surfaces): stub, ignored. */
    @Suppress("UNUSED_PARAMETER")
    fun setPlayRect(left: Double, top: Double, width: Double, height: Double) = Unit

    /** iOS `load(_:)`: show and play an instrument (null to stop). Stops everything sounding. */
    fun load(instrument: InstrumentSpec?) {
        releaseAll()
        _heldChordDegree.value = null
        _instrument.value = instrument?.takeIf { it.layout != null }
    }

    /** A contact (a touch or a hand) lands. TODO(surfaces): stub. */
    @Suppress("UNUSED_PARAMETER")
    fun begin(id: String, x: Double, y: Double, hand: InstrumentLayout.Hand? = null) = Unit

    /** TODO(surfaces): stub. */
    @Suppress("UNUSED_PARAMETER")
    fun move(id: String, x: Double, y: Double) = Unit

    /** TODO(surfaces): stub. */
    @Suppress("UNUSED_PARAMETER")
    fun end(id: String) = Unit

    /** Lift every contact and stop every voice, latched ones included. TODO(surfaces): stub, only clears the published state. */
    fun releaseAll() {
        _activeZones.value = emptyMap()
        _latchedZones.value = emptySet()
    }

    /** TODO(surfaces): stub. */
    @Suppress("UNUSED_PARAMETER")
    fun setExpression(parameter: InstrumentLayout.Expression, value: Double) = Unit
}
