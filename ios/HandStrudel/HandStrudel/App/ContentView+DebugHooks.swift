import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: integrator (frozen). DEBUG launch hooks shared by the UI test suites; docs/ipad-native.md, section 4.6.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    #if DEBUG
    // MARK: - Promo demo mode

    /// When launched with a demo script (see `DemoDirector`), skip the start
    /// screen + onboarding, apply the script's setup, and boot Scale mode with
    /// scripted hands. Used by `promo/` to produce App Store promo videos.
    func startDemoIfRequested() {
        guard let demo = DemoDirector.shared, !engine.isRunning else { return }
        hasSeenOnboarding = true
        let s = demo.script
        if let id = s.instrument {
            engine.selectedSoundFontInstrument = soundFontInstrument(id: id)
        }
        if let k = s.key, let key = MusicKey(rawValue: k) { engine.selectedKey = key }
        if let sc = s.scale, let scale = Scale(rawValue: sc) { engine.selectedScale = scale }
        let progId = s.progression ?? "free"
        if let prog = CHORD_PROGRESSIONS.first(where: { $0.id == progId }) {
            engine.chordMelodyProgression = prog
        }
        if let bpm = s.bpm, (20...400).contains(bpm) { engine.manualBPM = bpm }
        engine.scaleUseSoundFont = true
        demo.onBeginCapture = { [engine] url in
            engine.soundFontEngine.startCapture(to: url)
            engine.noteCapture.start()
        }
        demo.onEndCapture = { [engine] in
            engine.soundFontEngine.stopCapture()
            // What a real post of this take would carry: its sound setup and Learn-to-play notes,
            // timed from the script start (= the start of the trimmed promo footage).
            let notes = engine.noteCapture.stop()
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            if let setup = engine.currentSoundSetup, let data = try? encoder.encode(setup) {
                try? data.write(to: demo.outputDir.appendingPathComponent("sound_setup.json"))
            }
            // The draft labels a real post sends as `instrument` and `mode`.
            let labels = ["instrument": engine.selectedSoundFontInstrument.name, "mode": self.currentModeName]
            if let data = try? encoder.encode(labels) {
                try? data.write(to: demo.outputDir.appendingPathComponent("post_labels.json"))
            }
            if let track = NoteTrack.posted(from: notes, trimStart: 0, trimEnd: s.duration, outputScale: 1),
               let data = try? encoder.encode(track) {
                try? data.write(to: demo.outputDir.appendingPathComponent("note_track.json"))
            }
        }
        engine.switchMode(grid: false, drums: false, learn: false, scaleChordMelody: true)
        engine.start(config: DEFAULT_MAPPING, advanced: false)
    }
    #endif

    #if DEBUG
    func openSampleDraft(at url: URL) {
        do {
            var draft = try drafts.begin(instrument: engine.selectedSoundFontInstrument.name, mode: currentModeName,
                                         replyTo: replyTarget)
            // A sample take has no microphone and no jam.
            draft.includesMicrophone = false
            draft.recordedInJam = false
            do {
                try FileManager.default.copyItem(at: url, to: drafts.videoURL(for: draft.id))
                try drafts.complete(draft)
                reviewingDraft = draft
            } catch {
                drafts.discardUnfinished(draft)
                throw error
            }
        } catch {
            recordingError = error.localizedDescription
        }
    }
    #endif
}

#if DEBUG
extension ContentView {
    /// The launch hooks that open something: `--uitest-open=<route>` and `HANDSTRUDEL_TEST_OPEN_URL`.
    /// This file only dispatches. Each owner answers its own routes, in its own file.
    func runUITestHooks() {
        let process = ProcessInfo.processInfo
        let prefix = "--uitest-open="
        if let argument = process.arguments.first(where: { $0.hasPrefix(prefix) }) {
            let route = String(argument.dropFirst(prefix.count))
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
                if !(stageUITestRoute(route) || homeUITestRoute(route) || socialUITestRoute(route)) {
                    debugPrint("No screen answers --uitest-open=\(route)")
                }
            }
        }
        // The URL goes to the same handler as `onOpenURL`.
        if let text = process.environment["HANDSTRUDEL_TEST_OPEN_URL"], let url = URL(string: text) {
            DispatchQueue.main.asyncAfter(deadline: .now() + 1) { openSocialLink(url) }
        }
    }
}

/// `--uitest-reset-state`: before anything else at launch, forget what earlier launches left behind, so no test
/// depends on the order tests run in. Launch arguments such as `-hasSeenOnboarding YES` are not affected.
/// It does not sign out: the session is kept by the Supabase client, and each CI pass starts on a new simulator.
enum UITestState {
    static func resetIfRequested() {
        guard ProcessInfo.processInfo.arguments.contains("--uitest-reset-state") else { return }
        if let domain = Bundle.main.bundleIdentifier {
            UserDefaults.standard.removePersistentDomain(forName: domain)
        }
        // Loops and presets live in UserDefaults; drafts and My instruments are folders.
        for folder in ["PerformanceDrafts", "MyInstruments"] {
            try? FileManager.default.removeItem(
                at: URL.applicationSupportDirectory.appending(path: folder, directoryHint: .isDirectory))
        }
    }
}
#endif
