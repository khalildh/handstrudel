package com.handstrudel.engine.instruments

import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentWheelGeometry
import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.instruments.WheelRules
import com.handstrudel.instruments.surface.InstrumentMusicContext
import com.handstrudel.instruments.surface.InstrumentSoundSink
import com.handstrudel.instruments.surface.InstrumentSurfacePlayer
import com.handstrudel.models.ChordVoicing
import com.handstrudel.models.MusicKey
import com.handstrudel.models.ScaleSelection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

// Owner: format (docs/android-1.0.3-parity.md 1.1 "Engine behaviour", 3.4). Created by the 1.0.3
// seams commit with the state rules complete. `HandStrudelEngine` only delegates here; format
// adds whatever connecting the wheel manager needs.

/**
 * The engine's instrument state (iOS `EngineController.customInstrument`,
 * `customInstrumentSource`, `playInstrument`, `routeWheelSound`, `instrumentForPosting`). Not
 * persisted: a new process starts on the built-in wheels. Main thread only.
 *
 * It talks to the engine through [Host], so the rules are tested on the JVM with a fake host
 * (`HandStrudelEngine` itself needs an Android `Context` and the native core).
 */
internal class EngineInstruments(private val host: Host) {

    /** What the instrument state needs from the engine. */
    interface Host {
        val currentMode: StudioMode
        /** The engine's `switchMode`, which calls [clearForModeSwitch] on the way. */
        fun switchMode(mode: StudioMode)
        fun setUseSoundFont(mode: StudioMode, enabled: Boolean)
        val key: MusicKey
        val scale: ScaleSelection
        /** `chordMelodyProgression.degrees`. */
        val progressionDegrees: List<Int>
        val surface: InstrumentSurfacePlayer
        val sink: InstrumentSoundSink
    }

    private val _custom = MutableStateFlow<InstrumentSpec?>(null)

    /** iOS `customInstrument`: the non-built-in instrument on stage, or null. Set only by [play]. */
    val custom: StateFlow<InstrumentSpec?> = _custom

    /** iOS `customInstrumentSource`: the document and source post behind [custom]. */
    var source: PostedInstrument? = null
        private set

    /** iOS `instrumentMusicContext`. No voicing is passed, so surface chords are triads (iOS's limit). */
    val musicContext: InstrumentMusicContext
        get() = InstrumentMusicContext(host.key, host.scale, host.progressionDegrees)

    /**
     * iOS `playInstrument(_:)`. The instrument only changes the layout and behaviour: key,
     * scale, progression, tempo and sound stay as the player set them.
     */
    fun play(instrument: InstrumentSpec) {
        if (instrument.isSurfaceInstrument) {
            // Any other surface plays on the generic renderer, over the Melodic mode's state.
            host.switchMode(StudioMode.MELODIC)
            _custom.value = instrument
            host.surface.sink = host.sink
            host.surface.context = musicContext
            host.surface.load(instrument)
            return
        }
        host.switchMode(instrument.baseMode)
        _custom.value = if (instrument.isBuiltIn) null else instrument
    }

    /**
     * iOS `playInstrument(_:sourceVideoID:)`: also remembers the document (with the fields the
     * spec doesn't read, such as the AI marker) and the post it came from, for credit.
     */
    fun play(document: InstrumentDocument, sourceVideoId: UUID?) {
        play(document.spec)
        source = if (_custom.value == null) null else PostedInstrument(document, sourceVideoId)
    }

    /**
     * iOS `routeWheelSound(useSoundFont:)`: route the wheel the instrument runs on through the
     * sampler or the synth, as a posted sound asks. Nothing outside Scale and Split modes.
     */
    fun routeWheelSound(useSoundFont: Boolean) {
        when (val mode = host.currentMode) {
            StudioMode.SCALE, StudioMode.SPLIT -> host.setUseSoundFont(mode, useSoundFont)
            else -> Unit
        }
    }

    /**
     * iOS `instrumentForPosting`: the instrument a take records with. Bundled and catalogue
     * instruments ship with the app, so they are not posted; files from posts, My instruments
     * or generation are.
     */
    val forPosting: PostedInstrument?
        get() {
            val custom = _custom.value ?: return null
            source?.let { if (it.document.spec == custom) return it }
            if (custom in InstalledInstruments.all.value) return null
            return PostedInstrument(InstrumentDocument.fromSpec(custom), null)
        }

    /**
     * Every mode switch leaves the custom instrument (iOS `switchMode`: `customInstrument = nil`,
     * `instrumentSurface.load(nil)`, `customInstrumentSource = nil`). The engine calls this
     * right after silencing and before the mode changes; [play] sets its instrument after
     * `switchMode` returns.
     */
    fun clearForModeSwitch() {
        _custom.value = null
        host.surface.load(null)
        source = null
    }
}

/**
 * iOS `EngineController.configureWheelManager()` and `chordMelodyTones(key:scale:)` (1.0.3) as
 * pure rules, so the JVM tests check them without the native core. `HandStrudelEngine` asks
 * this every tick and pushes the answer into the Rust chord+melody manager (only when it changed,
 * see `ChordMelodyModeController.prepareManager`).
 */
internal object WheelManagerRules {
    /** The manager layouts (`uniffi.handstrudel_core.Layout`; kept apart so tests never touch UniFFI types). */
    enum class Layout { GRID, RADIAL, SPLIT, SCALE }

    /** What the shared chord+melody manager is pointed at for one tick. */
    data class Config(
        val layout: Layout,
        val geometry: InstrumentWheelGeometry,
        val melodyOctaveBand: Boolean,
        val swapHands: Boolean,
    )

    /** The Split/Scale wheel modes, which play an instrument file. */
    fun isWheelMode(mode: StudioMode): Boolean = mode == StudioMode.SPLIT || mode == StudioMode.SCALE

    /**
     * iOS `configureWheelManager`. In Split and Scale modes the wheel follows its instrument
     * file ([wheelRules] is the engine's `wheelRules`: the file's rules with the player's
     * voicing): the Scale layout when the notes are one scale octave or have an octave band, else
     * Split; the file's rest hole and rim; its note band; its chord side mirrored by
     * [playerSwap]. Every other mode: Radial or Grid as before, standard geometry, band on, the
     * player's swap.
     */
    fun configure(mode: StudioMode, wheelRules: WheelRules, playerSwap: Boolean): Config =
        if (isWheelMode(mode)) {
            Config(
                layout = if (wheelRules.noteSource == InstrumentSpec.NoteSource.SCALE_ONE_OCTAVE || wheelRules.notesOctaveBand) {
                    Layout.SCALE
                } else {
                    Layout.SPLIT
                },
                geometry = wheelRules.geometry,
                melodyOctaveBand = wheelRules.notesOctaveBand,
                swapHands = wheelRules.swapHands(playerSwap),
            )
        } else {
            Config(
                layout = if (mode == StudioMode.RADIAL) Layout.RADIAL else Layout.GRID,
                geometry = InstrumentWheelGeometry.STANDARD,
                melodyOctaveBand = true,
                swapHands = playerSwap,
            )
        }

    /**
     * iOS `chordMelodyTones`: the rules the hand-tracked chord+melody modes take their chord
     * voicing and note lanes from. The wheel takes them from its instrument; the older layouts
     * (Radial, Chord+Melody zones, SoundFont) fan three octaves of chord tones, as the Split
     * built-in does. Voicing is always the player's.
     */
    fun toneRules(mode: StudioMode, wheelRules: WheelRules, voicing: ChordVoicing): WheelRules =
        (if (isWheelMode(mode)) wheelRules else InstrumentLibrary.splitWheel.rules).copy(voicing = voicing)
}
