import Foundation
import AVFoundation
import AudioToolbox

/// Native SoundFont playback engine for the SoundFont mode.
///
/// Unlike the rest of the app — which synthesises sound in the bundled Strudel
/// WebView (`StrudelBridge`) — this mode plays real SoundFont (`.sf2`)
/// instruments through Apple's `AVAudioUnitSampler`. That gives us authentic
/// General MIDI timbres (grand piano, strings, etc.) decoded natively, fully
/// offline, with proper multi-velocity samples.
///
/// ## Voices and channels
/// Overlapping sustained voices on the same pitch use separate MIDI channels
/// so releasing one finger doesn't silence another. One-shot accents and
/// auto-strum hits go out on a dedicated channel and stop themselves after a
/// short duration.
///
/// ## The `.sf2` asset
/// A General MIDI SoundFont is **not** bundled in the repo (licensing + size is
/// the app owner's call). Drop a `.sf2` into
/// `Resources/soundfonts/` (see the README there) — the engine loads the first
/// one it finds. Until then the engine simply stays silent: every call is a
/// safe no-op, so the mode is still selectable and the UI works.
@MainActor
final class SoundFontEngine {

    private let engine = AVAudioEngine()
    private let sampler = AVAudioUnitSampler()
    var onNoteStarted: (() -> Void)?
    /// Records notes during a video take for "Learn to play". Set only on the main engine.
    var noteCapture: PerformanceNoteCapture?

    /// Whether a `.sf2` was found and the audio graph started successfully.
    private(set) var isAvailable = false

    /// The URL of the loaded SoundFont, if any (for logging/diagnostics).
    private(set) var soundFontURL: URL?

    /// GM program (0–127) currently loaded into the sampler.
    private(set) var currentProgram: UInt8 = 0

    // MARK: - Voice → channel routing

    private static let sustainedChannels: [UInt8] = (0...15).filter { $0 != 8 && $0 != 9 }
    private var voiceChannels: [String: UInt8] = [:]
    private var activeNotes: [String: (midi: UInt8, channel: UInt8)] = [:]
    private var voiceVelocity: [String: UInt8] = [:]
    private let oneShotChannel: UInt8 = 8
    private var accentReleases = SamplerAccentReleases()

    // GM "melodic" bank selectors used by loadSoundBankInstrument.
    private let bankMSB = UInt8(kAUSampler_DefaultMelodicBankMSB) // 0x79
    private let bankLSB = UInt8(kAUSampler_DefaultBankLSB)        // 0x00

    // MARK: - Lifecycle

    /// Locate the `.sf2`, wire up the audio graph and load the initial GM
    /// program. Safe to call repeatedly — only the first successful call does
    /// real work. Returns `true` once audio is ready.
    @discardableResult
    func startIfNeeded(program: UInt8) -> Bool {
        if isAvailable {
            if !engine.isRunning {
                allNotesOff()
                do { try engine.start() }
                catch { log("engine restart failed: \(error)"); return false }
            }
            return true
        }

        guard let url = Self.locateSoundFont() else {
            log("no .sf2 found in bundle — SoundFont mode will be silent")
            return false
        }
        soundFontURL = url

        #if DEBUG
        // Promo demo: render offline (no audio hardware), pumped in real time
        // into the capture file. The Simulator's audio server can deadlock
        // AVAudioEngine hardware output, and offline capture is sample-exact.
        if Self.demoOfflineRendering || ProcessInfo.processInfo.arguments.contains("--uitest-delayed-web-audio") {
            do {
                try engine.enableManualRenderingMode(.offline, format: Self.demoFormat,
                                                     maximumFrameCount: 4096)
            } catch {
                log("manual rendering mode failed: \(error)")
            }
        }
        #endif

        if !engine.attachedNodes.contains(sampler) {
            engine.attach(sampler)
            engine.connect(sampler, to: engine.mainMixerNode, format: nil)
        }

        do {
            if !engine.isRunning { try engine.start() }
        } catch {
            log("engine start failed: \(error)")
            return false
        }

        guard loadProgram(program, force: true) else { return false }

        #if DEBUG
        if Self.demoOfflineRendering { startDemoPump() }
        #endif

        isAvailable = true
        log("ready — soundfont=\(url.lastPathComponent) program=\(program)")
        return true
    }

    /// Switch the GM instrument. No-op if it's already loaded.
    func setInstrument(program: UInt8) {
        guard program != currentProgram || !isAvailable else { return }
        allNotesOff()
        _ = loadProgram(program, force: false)
    }

    @discardableResult
    private func loadProgram(_ program: UInt8, force: Bool) -> Bool {
        guard let url = soundFontURL else { return false }
        do {
            try sampler.loadSoundBankInstrument(
                at: url, program: program, bankMSB: bankMSB, bankLSB: bankLSB
            )
            currentProgram = program
            return true
        } catch {
            // Some SoundFonts don't define every GM program; fall back to 0.
            log("load program \(program) failed: \(error)")
            if program != 0 && force {
                return loadProgram(0, force: false)
            }
            return false
        }
    }

    // MARK: - Note control

    /// Start (or re-strike) a sustained voice. `velocity` is 0…1.
    func noteOn(voice: String, midi: Int, velocity: Double) {
        #if DEBUG
        if !voice.hasPrefix("jam-") { EngineNoteLog.record("on:\(midiNoteName(max(0, min(127, midi))))") }
        #endif
        guard isAvailable else { return }
        let note = clampMidi(midi)
        let vel = clampVelocity(velocity)
        if let active = activeNotes.removeValue(forKey: voice) {
            sampler.stopNote(active.midi, onChannel: active.channel)
        }
        guard let channel = channel(for: voice, note: note) else { return }
        sampler.startNote(note, withVelocity: vel, onChannel: channel)
        activeNotes[voice] = (note, channel)
        #if DEBUG
        MIDIProbe.record(Int(note))
        #endif
        voiceVelocity[voice] = vel
        onNoteStarted?()
        noteCapture?.noteOn(voice: voice, midi: Int(note), role: PerformanceNoteCapture.role(forVoice: voice))
        #if DEBUG
        UITestNoteLog.shared.noteOn(voice: voice, midi: Int(note))
        #endif
    }

    /// Release a sustained voice.
    func noteOff(voice: String) {
        guard isAvailable, let active = activeNotes[voice] else { return }
        sampler.stopNote(active.midi, onChannel: active.channel)
        activeNotes[voice] = nil
        noteCapture?.noteOff(voice: voice)
    }

    /// Remote voice IDs are temporary, so release their routing as well as the note.
    func releaseTemporaryVoice(_ voice: String) {
        noteOff(voice: voice)
        voiceChannels[voice] = nil
        voiceVelocity[voice] = nil
    }

    /// Hard-cut a sustained voice: release it AND send MIDI "all sound off"
    /// (CC 120) on its channel so the SF2 release envelope is bypassed.
    /// Use this when the pad needs to go silent immediately — e.g. the chord
    /// hand disappears — so pad-y instruments (Choir, Strings, synth pads
    /// with 2-4s releases) don't linger and read as "still playing."
    func hardStop(voice: String) {
        guard isAvailable, let active = activeNotes.removeValue(forKey: voice) else { return }
        noteCapture?.noteOff(voice: voice)
        let ch = active.channel
        sampler.stopNote(active.midi, onChannel: ch)
        // CC 120 = All Sound Off. Cuts the envelope tail on this channel
        // regardless of the SF2's release time. CC 123 (All Notes Off)
        // would still respect the release; 120 is the hard variant.
        if !activeNotes.values.contains(where: { $0.channel == ch }) {
            sampler.sendController(120, withValue: 0, onChannel: ch)
        }
    }

    /// Move a sustained voice to a new pitch. `AVAudioUnitSampler` has no
    /// portamento, so this re-articulates at the voice's last velocity — close
    /// enough for melody glides and pad voicing changes.
    func slide(voice: String, midi: Int) {
        guard isAvailable else { return }
        let note = clampMidi(midi)
        if let active = activeNotes[voice], active.midi == note { return }
        if let active = activeNotes.removeValue(forKey: voice) {
            sampler.stopNote(active.midi, onChannel: active.channel)
        }
        guard let channel = channel(for: voice, note: note) else { return }
        let vel = voiceVelocity[voice] ?? clampVelocity(0.6)
        sampler.startNote(note, withVelocity: vel, onChannel: channel)
        activeNotes[voice] = (note, channel)
        noteCapture?.slide(voice: voice, midi: Int(note))
    }

    /// Fire-and-forget note used for chord accents and auto-strum. Stops itself
    /// after `duration` seconds on a dedicated channel so it never interferes
    /// with the sustained pad/melody voices.
    func oneShot(midi: Int, velocity: Double, duration: Double, capture role: NoteCaptureRole = .melody) {
        guard isAvailable else { return }
        let note = clampMidi(midi)
        noteCapture?.oneShot(midi: Int(note), duration: duration, role: role)
        let vel = clampVelocity(velocity)
        let strike = accentReleases.strike(note)
        if strike.replacesEarlierStrike { sampler.stopNote(note, onChannel: oneShotChannel) }
        sampler.startNote(note, withVelocity: vel, onChannel: oneShotChannel)
        let delay = duration.isFinite ? min(60, max(0.05, duration)) : 0.05
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self, accentReleases.shouldRelease(note, token: strike.token) else { return }
            sampler.stopNote(note, onChannel: oneShotChannel)
        }
    }

    /// Silence everything — sustained voices and any lingering one-shots.
    func allNotesOff() {
        accentReleases.clear()
        guard isAvailable else { return }
        for (_, active) in activeNotes {
            sampler.stopNote(active.midi, onChannel: active.channel)
        }
        activeNotes.removeAll()
        // MIDI "all notes off" (CC 123) on every channel as a safety net.
        for ch in UInt8(0)...UInt8(15) {
            sampler.sendController(123, withValue: 0, onChannel: ch)
        }
    }

    // MARK: - Helpers

    private func channel(for voice: String, note: UInt8) -> UInt8? {
        guard let ch = Self.sustainedChannel(for: note, preferred: voiceChannels[voice], active: Array(activeNotes.values)) else { return nil }
        voiceChannels[voice] = ch
        return ch
    }

    static func sustainedChannel(for note: UInt8, preferred: UInt8?, active: [(midi: UInt8, channel: UInt8)]) -> UInt8? {
        let busy = Set(active.map(\.channel))
        if let preferred, sustainedChannels.contains(preferred), !busy.contains(preferred) { return preferred }
        if let idle = sustainedChannels.first(where: { !busy.contains($0) }) { return idle }
        let samePitch = Set(active.filter { $0.midi == note }.map(\.channel))
        if let preferred, sustainedChannels.contains(preferred), !samePitch.contains(preferred) { return preferred }
        return sustainedChannels.first { !samePitch.contains($0) }
    }

    private func clampMidi(_ midi: Int) -> UInt8 {
        UInt8(max(0, min(127, midi)))
    }

    private func clampVelocity(_ v: Double) -> UInt8 {
        UInt8(max(1, min(127, Int((v * 127).rounded()))))
    }

    /// Search the app bundle for a usable SoundFont. Prefers a file in the
    /// `soundfonts/` folder reference, then any `.sf2`/`.dls` anywhere in the
    /// bundle, so the owner can drop one in without renaming.
    private static func locateSoundFont() -> URL? {
        let bundle = Bundle.main
        for ext in ["sf2", "dls"] {
            if let urls = bundle.urls(forResourcesWithExtension: ext, subdirectory: "soundfonts"),
               let first = urls.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }).first {
                return first
            }
        }
        for ext in ["sf2", "dls"] {
            if let urls = bundle.urls(forResourcesWithExtension: ext, subdirectory: nil),
               let first = urls.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }).first {
                return first
            }
        }
        return nil
    }

    private func log(_ msg: String) {
        #if DEBUG
        print("[soundfont] \(msg)")
        #endif
    }
}

/// Only the timer for the latest strike of a pitch may release it.
struct SamplerAccentReleases {
    private var tokens: [UInt8: UUID] = [:]

    mutating func strike(_ note: UInt8) -> (token: UUID, replacesEarlierStrike: Bool) {
        let token = UUID()
        return (token, tokens.updateValue(token, forKey: note) != nil)
    }

    mutating func shouldRelease(_ note: UInt8, token: UUID) -> Bool {
        guard tokens[note] == token else { return false }
        tokens[note] = nil
        return true
    }

    mutating func clear() { tokens.removeAll() }
}

#if DEBUG
// MARK: - Promo capture (DEBUG only)

/// Offline-render state for promo capture. File-scoped so the extension can
/// hold it without touching the main class's stored properties.
@MainActor private var demoPumpTimer: Timer?
@MainActor private var demoPumpStart: CFTimeInterval = 0
@MainActor private var demoFramesRendered: AVAudioFramePosition = 0
@MainActor private var demoCaptureFile: AVAudioFile?

extension SoundFontEngine {
    static let demoOfflineRendering =
        ProcessInfo.processInfo.environment["HANDSTRUDEL_DEMO_SCRIPT"] != nil
    static let demoFormat = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 2)!

    /// Pull audio out of the offline engine at wall-clock pace so notes
    /// triggered by the (real-time) hand pipeline land at the right moment.
    fileprivate func startDemoPump() {
        demoPumpStart = CACurrentMediaTime()
        demoFramesRendered = 0
        let buffer = AVAudioPCMBuffer(pcmFormat: engine.manualRenderingFormat,
                                      frameCapacity: engine.manualRenderingMaximumFrameCount)!
        let t = Timer(timeInterval: 0.004, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                let target = AVAudioFramePosition((CACurrentMediaTime() - demoPumpStart) * Self.demoFormat.sampleRate)
                while demoFramesRendered < target {
                    let n = AVAudioFrameCount(min(Int64(buffer.frameCapacity), target - demoFramesRendered))
                    guard let status = try? self.engine.renderOffline(n, to: buffer), status == .success else { return }
                    demoFramesRendered += AVAudioFramePosition(buffer.frameLength)
                    if let file = demoCaptureFile { try? file.write(from: buffer) }
                }
            }
        }
        RunLoop.main.add(t, forMode: .common)
        demoPumpTimer = t
        log("offline demo pump running")
    }

    /// Record everything the sampler plays to `url` (CAF, float PCM).
    func startCapture(to url: URL) {
        demoCaptureFile = try? AVAudioFile(forWriting: url, settings: Self.demoFormat.settings,
                                           commonFormat: .pcmFormatFloat32, interleaved: false)
        log(demoCaptureFile == nil ? "capture: could not open \(url.path)" : "capture started → \(url.path)")
    }

    func stopCapture() {
        demoCaptureFile = nil // closes + flushes the file
        log("capture stopped")
    }
}
#endif

#if DEBUG
/// UI tests launched with `--uitest-note-log` read back the notes the app
/// actually sent to its synths (SoundFont sampler and WebView), so they can
/// assert what was played rather than what was drawn.
final class UITestNoteLog: @unchecked Sendable {
    static let shared = UITestNoteLog()
    static let isEnabled = ProcessInfo.processInfo.arguments.contains("--uitest-note-log")

    private let lock = NSLock()
    private var entries: [String] = []

    func noteOn(voice: String, midi: Int) {
        guard Self.isEnabled else { return }
        lock.lock(); defer { lock.unlock() }
        entries.append("\(voice)=\(midi)")
        print("[uitest-note] \(voice)=\(midi)")
        if entries.count > 200 { entries.removeFirst(entries.count - 200) }
    }

    /// Space-separated `voice=midi` entries, oldest first.
    var snapshot: String {
        lock.lock(); defer { lock.unlock() }
        return entries.joined(separator: " ")
    }
}
#endif
