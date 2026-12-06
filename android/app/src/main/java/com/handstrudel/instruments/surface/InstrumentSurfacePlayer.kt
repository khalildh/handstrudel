package com.handstrudel.instruments.surface

import com.handstrudel.instruments.InstrumentHit
import com.handstrudel.instruments.InstrumentLayout
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.InstrumentSurfaceGeometry
import com.handstrudel.models.MusicKey
import com.handstrudel.models.Scale
import com.handstrudel.models.ScaleSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

// Owner: surfaces (docs/android-1.0.3-parity.md 1.2 "Playing a surface", 3.4). Port of the
// `InstrumentSurfacePlayer` class of `iOS/Engine/InstrumentSurfacePlayer.swift`. The members the
// 1.0.3 seams commit declared keep their signatures: `engine/instruments/EngineInstruments.kt`
// (format) and `HandStrudelEngine` call `sink`, `context`, `load` and `releaseAll`.

/**
 * iOS `InstrumentSurfacePlayer`: plays a format 2 instrument from contacts (touches and tracked
 * hands) at screen points. Hit-tests with `InstrumentSurfaceGeometry`, applies each zone's
 * behaviour (hold, latch, retrigger) and sends notes to [sink]. Main thread only.
 *
 * Every coordinate is in **dp** of the stage the renderer fills (x right, y down): the renderer
 * reports the play area with [setPlayRect] and the stage with [setStage], converts touch
 * positions from pixels, and the hand controller maps camera points onto the stage.
 */
class InstrumentSurfacePlayer {
    /** iOS `playRect`: the play area in the renderer's (full-stage) coordinates, in dp. */
    data class PlayRect(val left: Double, val top: Double, val width: Double, val height: Double) {
        val right: Double get() = left + width
        val bottom: Double get() = top + height

        fun contains(x: Double, y: Double): Boolean = x >= left && x < right && y >= top && y < bottom

        companion object {
            val ZERO = PlayRect(0.0, 0.0, 0.0, 0.0)
        }
    }

    private val _instrument = MutableStateFlow<InstrumentSpec?>(null)
    private val _activeZones = MutableStateFlow<Map<Int, Double>>(emptyMap())
    private val _latchedZones = MutableStateFlow<Set<Int>>(emptySet())
    private val _heldChordDegree = MutableStateFlow<Int?>(null)
    private val _handCursors = MutableStateFlow<List<Pair<Float, Float>>>(emptyList())
    private val _playRect = MutableStateFlow(PlayRect.ZERO)
    private val _context = MutableStateFlow(
        InstrumentMusicContext(MusicKey.C, ScaleSelection.BuiltIn(Scale.MAJOR), listOf(0, 4, 5, 3)),
    )

    /** The surface instrument being shown and played, or null. */
    val instrument: StateFlow<InstrumentSpec?> = _instrument

    /** Zones being played (by a contact or a latch), with when each lit up ([clock] seconds). */
    val activeZones: StateFlow<Map<Int, Double>> = _activeZones
    val latchedZones: StateFlow<Set<Int>> = _latchedZones

    /** The chord the chord-tone zones follow: the held chord, else the last one played. */
    val heldChordDegree: StateFlow<Int?> = _heldChordDegree

    /** Where each tracked hand's pinch point is (dp), left hand first, for the renderer's cursors. */
    val handCursors: StateFlow<List<Pair<Float, Float>>> = _handCursors

    /** The play area, for the renderer. Set with [setPlayRect]. */
    val playRect: StateFlow<PlayRect> = _playRect

    /** [context] as a flow, so the renderer redraws its labels when the player's music changes. */
    val contextFlow: StateFlow<InstrumentMusicContext> = _context

    /** Where notes go. The engine sets it when a surface instrument starts playing. */
    var sink: InstrumentSoundSink? = null

    /** The player's music. The engine refreshes it; defaults to C major, I–V–vi–IV. */
    var context: InstrumentMusicContext
        get() = _context.value
        set(value) {
            _context.value = value
        }

    /** iOS `clock` (`CACurrentMediaTime`): seconds on a monotonic clock. Orbs move with it. */
    var clock: () -> Double = { System.nanoTime() / 1e9 }

    /** The stage the renderer fills, in dp; the hand controller maps camera points onto it. */
    var stageWidth: Double = 0.0
        private set
    var stageHeight: Double = 0.0
        private set

    private class Contact(val hand: InstrumentLayout.Hand?) {
        var hit: InstrumentHit? = null
        var voices: List<String> = emptyList()
    }

    private class ChordHold(val owner: String, val degree: Int)

    /** Insertion order is iOS's `contactOrder`. */
    private val contacts = LinkedHashMap<String, Contact>()
    private val latchVoices = LinkedHashMap<Int, List<String>>()
    private val chordHolds = ArrayList<ChordHold>()
    private var lastChordDegree: Int? = null
    private val lastExpressionValues = HashMap<InstrumentLayout.Expression, Double>()
    private var cachedGeometry: InstrumentSurfaceGeometry? = null

    /** iOS `layout`. */
    val layout: InstrumentLayout? get() = _instrument.value?.layout

    /** iOS `geometry`: the loaded layout placed in the play area. Null with no instrument. */
    val geometry: InstrumentSurfaceGeometry?
        get() {
            val layout = layout ?: return null
            val rect = _playRect.value
            cachedGeometry?.let {
                if (it.layout === layout && it.left == rect.left && it.top == rect.top && it.width == rect.width && it.height == rect.height) {
                    return it
                }
            }
            return InstrumentSurfaceGeometry(layout, rect.left, rect.top, rect.width, rect.height).also { cachedGeometry = it }
        }

    /** The play area in the renderer's coordinates (dp). */
    fun setPlayRect(left: Double, top: Double, width: Double, height: Double) {
        val rect = PlayRect(left, top, width, height)
        if (rect != _playRect.value) _playRect.value = rect
    }

    /** The size of the stage the renderer fills (dp), for the hand mapping. */
    fun setStage(width: Double, height: Double) {
        stageWidth = width
        stageHeight = height
    }

    /** The hand controller publishes the tracked hands' pinch points (dp), left hand first. */
    fun setHandCursors(cursors: List<Pair<Float, Float>>) {
        if (cursors != _handCursors.value) _handCursors.value = cursors
    }

    /** iOS `load(_:)`: show and play an instrument (null to stop). Stops everything sounding. */
    fun load(instrument: InstrumentSpec?) {
        releaseAll()
        lastChordDegree = null
        _heldChordDegree.value = null
        lastExpressionValues.clear()
        _instrument.value = instrument?.takeIf { it.layout != null }
    }

    /** iOS `isActive(_:)`: whether the contact is down. */
    fun isActive(contact: String): Boolean = contacts.containsKey(contact)

    // ---- Contacts ----

    /** A contact (a touch, or a tracked [hand]) lands at a point. */
    fun begin(id: String, x: Double, y: Double, hand: InstrumentLayout.Hand? = null) {
        if (contacts.containsKey(id)) end(id)
        contacts[id] = Contact(hand)
        geometry?.hit(x, y, clock(), hand)?.let { enter(id, it, x, y, began = true) }
        publishActive()
    }

    fun move(id: String, x: Double, y: Double) {
        val contact = contacts[id] ?: return
        val geometry = geometry ?: return
        // An expression zone keeps the contact until it lifts.
        contact.hit?.let { held ->
            if (layout?.zones?.getOrNull(held.zone)?.role == InstrumentLayout.Role.EXPRESSION) {
                updateExpression(held.zone, x, y, geometry)
                return
            }
        }
        val hit = geometry.hit(x, y, clock(), contact.hand)
        if (hit == contact.hit) return
        exit(id)
        if (hit != null) enter(id, hit, x, y, began = false)
        publishActive()
    }

    fun end(id: String) {
        if (!contacts.containsKey(id)) return
        exit(id)
        contacts.remove(id)
        publishActive()
    }

    /** Lift every contact and release every latch. */
    fun releaseAll() {
        for (id in contacts.keys.toList()) exit(id)
        contacts.clear()
        for (voices in latchVoices.values) voices.forEach { sink?.noteOff(it) }
        latchVoices.clear()
        if (_latchedZones.value.isNotEmpty()) _latchedZones.value = emptySet()
        chordHolds.clear()
        publishActive()
    }

    /** A hand gesture's value (0…1) for an expression parameter. Changes below 0.005 are ignored. */
    fun setExpression(parameter: InstrumentLayout.Expression, value: Double) {
        // Swift's `min(1, max(0, value))` turns NaN into 0.
        val clamped = if (value.isNaN()) 0.0 else value.coerceIn(0.0, 1.0)
        lastExpressionValues[parameter]?.let { if (abs(it - clamped) < EXPRESSION_STEP) return }
        lastExpressionValues[parameter] = clamped
        sink?.expression(parameter, clamped)
    }

    // ---- Zone behaviour ----

    private fun enter(id: String, hit: InstrumentHit, x: Double, y: Double, began: Boolean) {
        val layout = layout ?: return
        val zone = layout.zones.getOrNull(hit.zone) ?: return
        val geometry = geometry ?: return
        contacts[id]?.hit = hit
        when (zone.role) {
            InstrumentLayout.Role.EXPRESSION -> {
                updateExpression(hit.zone, x, y, geometry)
                return
            }
            InstrumentLayout.Role.DRUM -> {
                sink?.drum(zone.drum ?: InstrumentLayout.Drum.KICK)
                return
            }
            InstrumentLayout.Role.NOTE, InstrumentLayout.Role.CHORD, InstrumentLayout.Role.CHORD_TONE -> Unit
        }
        val notes = (InstrumentMusic.sound(zone, hit.octave, _heldChordDegree.value, context) as? ZoneSound.Notes)?.midis ?: return
        val isChord = zone.role == InstrumentLayout.Role.CHORD
        val chordDegree = if (isChord) InstrumentMusic.chordDegree(zone.slot ?: 0, context) else null
        val velocity = if (isChord) CHORD_VELOCITY else NOTE_VELOCITY
        when (zone.resolvedBehavior) {
            InstrumentLayout.Behavior.HOLD -> {
                val voices = notes.indices.map { "inst-$id-$it" }
                voices.forEachIndexed { index, voice -> sink?.noteOn(voice, notes[index], velocity) }
                contacts[id]?.voices = voices
                if (chordDegree != null) chordHolds += ChordHold(id, chordDegree)
            }
            InstrumentLayout.Behavior.RETRIGGER -> sink?.oneShot(notes, velocity, RETRIGGER_DURATION)
            // A latch toggles only when a contact lands on it, not when one slides in.
            InstrumentLayout.Behavior.LATCH -> if (began) {
                val owner = "latch-${hit.zone}"
                val sounding = latchVoices.remove(hit.zone)
                if (sounding != null) {
                    sounding.forEach { sink?.noteOff(it) }
                    _latchedZones.value = _latchedZones.value - hit.zone
                    chordHolds.removeAll { it.owner == owner }
                } else {
                    val voices = notes.indices.map { "inst-latch-${hit.zone}-$it" }
                    voices.forEachIndexed { index, voice -> sink?.noteOn(voice, notes[index], velocity) }
                    latchVoices[hit.zone] = voices
                    _latchedZones.value = _latchedZones.value + hit.zone
                    if (chordDegree != null) chordHolds += ChordHold(owner, chordDegree)
                }
            }
        }
        if (chordDegree != null) lastChordDegree = chordDegree
        updateHeldChord()
    }

    private fun exit(id: String) {
        val contact = contacts[id] ?: return
        contact.voices.forEach { sink?.noteOff(it) }
        contact.voices = emptyList()
        contact.hit = null
        if (chordHolds.any { it.owner == id }) {
            chordHolds.removeAll { it.owner == id }
            updateHeldChord()
        }
    }

    private fun updateExpression(index: Int, x: Double, y: Double, geometry: InstrumentSurfaceGeometry) {
        val zone = layout?.zones?.getOrNull(index) ?: return
        val parameter = zone.parameter ?: return
        val shape = geometry.shape(index, clock())
        val box = shape.bounds
        val axis = zone.axis ?: if (box.width >= box.height) InstrumentLayout.Axis.X else InstrumentLayout.Axis.Y
        setExpression(parameter, shape.value(x, y, axis))
    }

    private fun updateHeldChord() {
        val degree = chordHolds.lastOrNull()?.degree ?: lastChordDegree
        if (degree != _heldChordDegree.value) _heldChordDegree.value = degree
    }

    private fun publishActive() {
        val current = _activeZones.value
        val now = clock()
        val active = HashMap<Int, Double>()
        for (contact in contacts.values) {
            val zone = contact.hit?.zone ?: continue
            active[zone] = current[zone] ?: now
        }
        for (zone in _latchedZones.value) active[zone] = current[zone] ?: now
        if (active != current) _activeZones.value = active
    }

    companion object {
        /** Chords are voiced a little softer than single notes. */
        const val CHORD_VELOCITY = 0.6
        const val NOTE_VELOCITY = 0.75
        /** Seconds a retrigger zone's notes sound. */
        const val RETRIGGER_DURATION = 0.5
        /** The smallest change of an expression value that is sent on. */
        const val EXPRESSION_STEP = 0.005
    }
}
