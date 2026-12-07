import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. Touch handlers of the Split wheel.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    // MARK: - Split mode touch handlers

    /// Snapshot of a single live chord touch, kept on `splitTouchChordStack`
    /// so the melody-snap math can read whichever chord is currently held.
    struct SplitTouchChord {
        let parentVoice: String
        let degree: Int
        let octave: Int
        let tones: [Int]   // absolute MIDI notes including octave shift
    }

    /// Push the touch chord state into the manager so the camera-side melody
    /// snap (and the engine's published `chordMelodyCurrentDegree`) follow
    /// whichever chord the player is touching.
    func syncSplitTouchChordToManager() {
        if let top = splitTouchChordStack.last {
            engine.chordMelodyModeManager.touchChordDegree = top.degree
            engine.chordMelodyModeManager.touchChordOctave = top.octave
            engine.chordMelodyModeManager.touchChordMidi = top.tones
        } else {
            engine.chordMelodyModeManager.touchChordDegree = nil
            engine.chordMelodyModeManager.touchChordOctave = 0
            engine.chordMelodyModeManager.touchChordMidi = []
        }
    }

    /// The chord degree the melody-touch handler should snap to: the most
    /// recent touched chord if any, else whatever the camera last set.
    var splitMelodySnapDegree: Int {
        splitTouchChordStack.last?.degree
            ?? engine.chordMelodyCurrentDegree
            ?? engine.chordMelodyModeManager.zoneDegrees.first
            ?? 0
    }

    /// Start a sustained voice for one MIDI note. Routes to the SoundFont
    /// sampler or the WebView synth depending on `splitUseSoundFont`.
    func splitNoteOn(voice: String, midi: Int, velocity: Double, native: Bool) {
        if native {
            engine.soundFontEngine.noteOn(voice: voice, midi: midi, velocity: velocity)
        } else {
            engine.strudelBridge.noteOn(hand: voice, midi: midi,
                                        waveform: engine.selectedWaveform, velocity: velocity)
        }
    }

    /// Stop a sustained voice started by `splitNoteOn`.
    func splitNoteOff(voice: String, native: Bool) {
        if native {
            engine.soundFontEngine.releaseTemporaryVoice(voice)
        } else {
            engine.strudelBridge.noteOff(hand: voice)
        }
    }

    var splitUsesSoundFont: Bool {
        engine.scaleChordMelodyModeEnabled ? engine.scaleUseSoundFont : engine.splitUseSoundFont
    }

    /// Touch entered a Split-mode zone — spawn sustained voices and remember
    /// them under `parentVoice` so the matching `splitTouchExit` can stop them.
    func splitTouchEnter(parentVoice: String, zone: SplitTouchZone) {
        guard engine.isRunning, !engine.isPaused, scenePhase == .active else { return }
        let rules = engine.wheelRules
        let native = splitUsesSoundFont && engine.soundFontEngine.startIfNeeded(program: engine.selectedSoundFontInstrument.program)
        switch zone {
        case .chord(let sub):
            let degree = engine.chordMelodyModeManager.degreeForZone(sub.wedge)
            // Voicing comes from the music, not the instrument (the Scale wheel plays 7ths).
            let voicing = rules.chordTones(key: engine.selectedKey, scale: engine.selectedScale, degree: degree)
            let absoluteTones = voicing.map { $0 + sub.octave * 12 }
            engine.holdJamVoice(parentVoice, pitches: absoluteTones, velocity: 0.7, native: native)
            var subs: [String] = []
            for (i, note) in absoluteTones.enumerated() {
                let sv = "\(parentVoice)-c\(i)"
                splitNoteOn(voice: sv, midi: note, velocity: 0.7, native: native)
                subs.append(sv)
            }
            splitVoiceSubvoices[parentVoice] = (native, subs)
            // Tell the manager about the touched chord so the melody hand —
            // and the live `chordMelodyCurrentDegree` published var — follow
            // it the same way they follow the camera-driven chord.
            splitTouchChordStack.append(
                SplitTouchChord(parentVoice: parentVoice, degree: degree,
                                octave: sub.octave, tones: absoluteTones)
            )
            syncSplitTouchChordToManager()
        case .melody(let note):
            let lane = note.lane
            let lanes = rules.noteLanes(key: engine.selectedKey, scale: engine.selectedScale,
                                        chordDegree: splitMelodySnapDegree)
            guard !lanes.isEmpty else { return }
            let safe = max(0, min(lanes.count - 1, lane))
            // With a note octave band the rim shifts the note an octave, like
            // the chord side and the hand-tracked melody.
            let midi = lanes[safe] + (rules.notesOctaveBand ? note.octave * 12 : 0)
            let sv = "\(parentVoice)-m"
            splitNoteOn(voice: sv, midi: midi, velocity: 0.75, native: native)
            engine.holdJamVoice(parentVoice, pitches: [midi], velocity: 0.75, native: native)
            splitVoiceSubvoices[parentVoice] = (native, [sv])
        }
        engine.haptics.noteTrigger()
    }

    /// Touch left a Split-mode zone — release all voices spawned for it.
    func splitTouchExit(parentVoice: String) {
        if let route = splitVoiceSubvoices.removeValue(forKey: parentVoice) {
            engine.releaseJamVoice(parentVoice)
            for voice in route.voices { splitNoteOff(voice: voice, native: route.native) }
        }
        // Drop this chord touch from the stack (if it was one) and resync.
        if splitTouchChordStack.contains(where: { $0.parentVoice == parentVoice }) {
            splitTouchChordStack.removeAll { $0.parentVoice == parentVoice }
            syncSplitTouchChordToManager()
        }
    }
}
