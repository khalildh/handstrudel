import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. The stage controls: top bar, bottom controls, quick bars, loop and record buttons.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    // MARK: - Top Bar

    /// "Make an instrument" shows on the Scale and Split wheels when the
    /// remote flag (or a DEBUG override) turns it on, outside recording.
    var canMakeInstrument: Bool {
        remoteConfig.aiInstrumentsEnabled
            && (engine.scaleChordMelodyModeEnabled || engine.splitChordMelodyModeEnabled)
            && !isRecording && !recorderBusy && recordCountdown == 0
    }

    var topBar: some View {
        HStack {
            // Beat dots
            HStack(spacing: 5) {
                ForEach(0..<4, id: \.self) { i in
                    Circle()
                        .fill(i == engine.currentBeat
                              ? palette.mediaAccent
                              : Color.white.opacity(0.15))
                        .frame(width: 7, height: 7)
                        .scaleEffect(i == engine.currentBeat ? 1.5 : 1.0)
                        .animation(.easeOut(duration: 0.1), value: engine.currentBeat)
                }
            }

            Spacer(minLength: 8)

            HStack(spacing: 6) {
                Image(systemName: "waveform").foregroundStyle(palette.mediaAccent)
                Text("handstrudel").foregroundStyle(.white)
                    .lineLimit(1)
            }
            .font(.caption.monospaced().weight(.semibold))
            .padding(.horizontal, 11)
            .padding(.vertical, 7)
            .background(.black.opacity(0.55), in: Capsule())
            .accessibilityHidden(true)

            Spacer(minLength: 8)

            StageInstrumentChip(engine: engine)
            if canMakeInstrument {
                Button { showMakeInstrument.toggle() } label: {
                    Image(systemName: "sparkles")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .background(showMakeInstrument ? palette.mediaAccent.opacity(0.6) : .black.opacity(0.4), in: Circle())
                }
                .accessibilityLabel("Make an instrument")
                .accessibilityIdentifier("make-instrument-button")
            }

            Button { stageUI.showPresets = true } label: {
                Image(systemName: "square.stack")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 44, height: 44)
                    .background(.black.opacity(0.4), in: Circle())
            }
            .accessibilityLabel("Presets")
            .accessibilityIdentifier("studio-presets-button")
            .disabled(isRecording || recorderBusy || recordCountdown > 0 || activeAudioLoop != nil)
            .popoverAnchorSource(StageAnchor.presets)

            JamButton(jam: engine.jamSession, action: toggleJam)
                .disabled(activeDraft?.recordedAtHalfSpeed == true || recordCountdown > 0)

            // Close button
            Button(action: { cancelCountdown(); stopBacking(); engine.stop() }) {
                Image(systemName: "xmark")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(.white.opacity(0.85))
                    .frame(width: 44, height: 44)
                    .background(Color.black.opacity(0.4))
                    .clipShape(Circle())
            }
            .accessibilityLabel("End session")
            .disabled(isRecording || recorderBusy || activeAudioLoop != nil)
            .accessibilityIdentifier("close-button")
        }
    }

    func toggleJam() {
        let jam = engine.jamSession
        if jam.isActive {
            jam.leaveSession()
        } else if jam.canActivate {
            jam.startSession()
        } else {
            do {
                jamInvitation = JamInvitation(controller: try GroupActivitySharingController(HandStrudelActivity()))
            } catch {
                jamError = "SharePlay is unavailable. Start a FaceTime call, then try again."
            }
        }
    }

    // MARK: - Music-reactive color

    var strudelHue: Double {
        // Map note index (0-17) to hue (0-1), shift with beat for extra life
        let ni = engine.smoothedParams["noteIdx"] ?? 10
        let base = ni / 17.0
        let beatShift = Double(engine.currentBeat) * 0.03
        return (base + beatShift).truncatingRemainder(dividingBy: 1.0)
    }

    // MARK: - Code Pill

    var codePill: some View {
        Group {
            if !engine.codeDisplay.isEmpty {
                Text(engine.codeDisplay.components(separatedBy: "\n").prefix(3).joined(separator: "\n"))
                    .font(.system(size: 8, design: .monospaced))
                    .foregroundColor(.green.opacity(0.8))
                    .lineLimit(3)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(
                        RoundedRectangle(cornerRadius: 14)
                            .fill(Color.black.opacity(0.5))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14)
                                    .stroke(Color.green.opacity(0.12), lineWidth: 0.5)
                            )
                    )
                    .shadow(color: Color.green.opacity(0.25), radius: 8, x: 0, y: 0)
            }
        }
    }

    // MARK: - Note Badge

    var noteBadge: some View {
        Text(engine.noteDisplay)
            .font(.system(size: 28 * stage.scale, weight: .black, design: .rounded))
            .foregroundColor(.white)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
            .background(
                Capsule()
                    .fill(Color(hue: strudelHue, saturation: 0.6, brightness: 0.3).opacity(0.5))
                    .overlay(
                        Capsule()
                            .stroke(Color(hue: strudelHue, saturation: 0.8, brightness: 1.0).opacity(0.6), lineWidth: 2)
                    )
            )
            .shadow(color: Color(hue: strudelHue, saturation: 0.8, brightness: 1.0).opacity(0.5), radius: 12, x: 0, y: 0)
            .scaleEffect(engine.currentBeat == 0 ? 1.1 : 1.0)
            .animation(.spring(response: 0.15, dampingFraction: 0.5), value: engine.currentBeat)
    }

    // MARK: - Beat Ring

    var beatRing: some View {
        ZStack {
            Circle()
                .stroke(Color.white.opacity(0.04), lineWidth: 1.5)
                .frame(width: 50, height: 50)

            Circle()
                .stroke(
                    engine.currentBeat % 2 == 0 ? Color.green.opacity(0.6) : Color.pink.opacity(0.6),
                    lineWidth: 1.5
                )
                .frame(width: 50, height: 50)
                .scaleEffect(engine.currentBeat == 0 ? 1.15 : 1.0)
                .opacity(engine.currentBeat == 0 ? 0.4 : 0.8)
                .animation(.easeOut(duration: 0.3), value: engine.currentBeat)

            Text("\(Int(engine.bpm.rounded()))")
                .font(.system(size: 13, weight: .bold, design: .monospaced))
                .foregroundColor(.white.opacity(0.5))
        }
    }

    // MARK: - Drum XY Pad

    var drumXYPad: some View {
        GeometryReader { geo in
            let dotX = engine.drumComplexity * geo.size.width
            let dotY = (1 - engine.drumIntensity) * geo.size.height

            ZStack {
                // Background
                RoundedRectangle(cornerRadius: 12)
                    .fill(Color.black.opacity(0.4))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12)
                            .stroke(Color.white.opacity(0.1), lineWidth: 1)
                    )

                // Quadrant labels
                VStack {
                    HStack {
                        Text("SOFT")
                            .foregroundColor(.white.opacity(0.15))
                        Spacer()
                        Text("LOUD")
                            .foregroundColor(.white.opacity(0.15))
                    }
                    Spacer()
                    HStack {
                        Text("SIMPLE")
                            .foregroundColor(.white.opacity(0.15))
                        Spacer()
                        Text("COMPLEX")
                            .foregroundColor(.white.opacity(0.15))
                    }
                }
                .font(.system(size: 9, weight: .bold, design: .rounded))
                .padding(8)

                // Crosshair lines
                Rectangle()
                    .fill(Color.white.opacity(0.06))
                    .frame(width: 1)
                Rectangle()
                    .fill(Color.white.opacity(0.06))
                    .frame(height: 1)

                // Position dot
                Circle()
                    .fill(Color.green)
                    .frame(width: 20, height: 20)
                    .shadow(color: .green.opacity(0.5), radius: 8)
                    .position(x: dotX, y: dotY)
            }
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in
                        let cx: Double = value.location.x / geo.size.width
                        let cy: Double = 1.0 - value.location.y / geo.size.height
                        engine.drumComplexity = max(0, min(1, cx))
                        engine.drumIntensity = max(0, min(1, cy))
                    }
            )
        }
        .frame(height: layout.isRegular ? 96 : 80)
    }

    // MARK: - Grid Quick Bar

    var gridQuickBar: some View {
        HStack(spacing: 10) {
            // Finger count indicator (when finger octave is enabled)
            if engine.fingerOctaveEnabled {
                HStack(spacing: 3) {
                    // Show finger count visually
                    ForEach(1...5, id: \.self) { i in
                        Circle()
                            .fill(i <= engine.currentFingerCount ? Color.green : Color.white.opacity(0.15))
                            .frame(width: 8, height: 8)
                    }
                }
            }

            // Octave display
            Text("Oct \(engine.gridBaseOctave)")
                .font(.system(size: 12, weight: .bold, design: .monospaced))
                .foregroundColor(.green)

            // Manual octave controls (when finger control is off)
            if !engine.fingerOctaveEnabled {
                Button(action: { if engine.gridBaseOctave > 1 { engine.gridBaseOctave -= 1 } }) {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(.white.opacity(0.7))
                        .frame(width: 26, height: 26)
                        .background(Circle().fill(Color.white.opacity(0.1)))
                }
                Button(action: { if engine.gridBaseOctave < 6 { engine.gridBaseOctave += 1 } }) {
                    Image(systemName: "chevron.up")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(.white.opacity(0.7))
                        .frame(width: 26, height: 26)
                        .background(Circle().fill(Color.white.opacity(0.1)))
                }
            }

            Spacer()

            // Sync-to-beat (quantize) toggle
            Button(action: { engine.quantizeEnabled.toggle() }) {
                Image(systemName: engine.quantizeEnabled ? "metronome.fill" : "metronome")
                    .font(.system(size: 12))
                    .foregroundColor(engine.quantizeEnabled ? .green : .white.opacity(0.5))
                    .frame(width: 26, height: 26)
                    .background(Circle().fill(engine.quantizeEnabled ? Color.green.opacity(0.15) : Color.white.opacity(0.1)))
            }

            // Finger octave toggle
            Button(action: { engine.fingerOctaveEnabled.toggle() }) {
                Image(systemName: engine.fingerOctaveEnabled ? "hand.raised.fingers.spread" : "hand.raised.slash")
                    .font(.system(size: 12))
                    .foregroundColor(engine.fingerOctaveEnabled ? .green : .white.opacity(0.5))
                    .frame(width: 26, height: 26)
                    .background(Circle().fill(engine.fingerOctaveEnabled ? Color.green.opacity(0.15) : Color.white.opacity(0.1)))
            }

            // Range pills
            ForEach([1, 2, 3], id: \.self) { range in
                Button(action: { engine.gridOctaveRange = range }) {
                    Text("\(range)")
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .foregroundColor(engine.gridOctaveRange == range ? .black : .white.opacity(0.6))
                        .frame(width: 26, height: 26)
                        .background(
                            Circle().fill(engine.gridOctaveRange == range ? Color.green : Color.white.opacity(0.1))
                        )
                }
                .accessibilityLabel(range == 1 ? "One octave" : "\(range) octaves")
                .accessibilityIdentifier("grid-range-\(range)")
                .accessibilityAddTraits(engine.gridOctaveRange == range ? .isSelected : [])
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(
            Capsule().fill(Color.black.opacity(0.5))
        )
    }

    // MARK: - Bottom Controls

    var bottomControls: some View {
        HStack(spacing: 16) {
            // Loop record button
            VStack(spacing: 2) {
                loopRecordButton
                Button("Loops") { stageUI.showLoops = true }
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.white)
                    .frame(minWidth: 44, minHeight: 28)
                    .background(.black.opacity(0.64), in: Capsule())
                    .accessibilityIdentifier("stage-loop-shelf")
                    .disabled(activeAudioLoop != nil || isRecording || recorderBusy || recordCountdown > 0)
                    .popoverAnchorSource(StageAnchor.loops)
            }

            Spacer()

            // Video record button
            VStack(spacing: 4) {
                if !isRecording, !recorderBusy, recordCountdown == 0 {
                    Button {
                        recordAtHalfSpeed.toggle()
                    } label: {
                        Label("½×", systemImage: "tortoise")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(recordAtHalfSpeed ? palette.mediaOnAccent : .white)
                            .padding(.horizontal, 10)
                            .frame(minHeight: 32)
                            .background(recordAtHalfSpeed ? palette.mediaAccent : .black.opacity(0.55), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Half-speed recording")
                    .accessibilityValue(recordAtHalfSpeed ? "On" : "Off")
                    .accessibilityIdentifier("half-speed-recording")
                }
                recordButton
            }

            Spacer()

            // Settings button
            // In regular width the inline panel opens beside the stage; the button shows that it is open.
            // In compact width (iPhone) the panel is a sheet and `panelOpen` stays false: unchanged.
            Button(action: openStageSettings) {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(stageUI.panelOpen ? palette.mediaOnAccent : .white)
                    .frame(width: 44, height: 44)
                    .background(stageUI.panelOpen ? AnyShapeStyle(palette.mediaAccent) : AnyShapeStyle(Color.black.opacity(0.55)),
                                in: Circle())
            }
            .accessibilityLabel("Music settings")
            .accessibilityValue(stageUI.panelOpen ? "Open" : "")
            .accessibilityIdentifier("settings-button")
            .disabled(activeAudioLoop != nil || isRecording || recorderBusy || recordCountdown > 0)
        }
    }

    var loopRecordButton: some View { loopRecordControl(diameter: 44) }

    /// 44 pt in the bottom bar (unchanged on iPhone); `StageRailMetrics.button` with the rail icons' fill and
    /// glyph size on the trailing rail.
    func loopRecordControl(diameter: CGFloat) -> some View {
        let onRail = diameter != 44
        let k = diameter / 44
        return Button(action: toggleAudioLoop) {
            ZStack {
                Circle()
                    .fill(onRail ? Color.white.opacity(0.1) : Color.black.opacity(0.55))
                    .frame(width: diameter, height: diameter)

                if engine.isLoopRecording {
                    Circle()
                        .trim(from: 0, to: engine.loopRecordingProgress)
                        .stroke(Color.red, style: StrokeStyle(lineWidth: 3 * k, lineCap: .round))
                        .frame(width: diameter, height: diameter)
                        .rotationEffect(.degrees(-90))
                    Image(systemName: "stop.fill")
                        .font(.system(size: 13 * k, weight: .semibold))
                        .foregroundStyle(palette.recording)
                } else {
                    Image(systemName: "repeat")
                        .font(.system(size: onRail ? 21 : 17, weight: .semibold))
                        .foregroundStyle(.white)
                }

                // Loop count badge
                if !engine.savedLoops.isEmpty && !engine.isLoopRecording {
                    Text("\(engine.savedLoops.count)")
                        .font(.system(size: 10 * k, weight: .bold, design: .rounded))
                        .foregroundStyle(palette.mediaOnAccent)
                        .frame(width: 18 * k, height: 18 * k)
                        .background(Circle().fill(palette.mediaAccent))
                        .offset(x: 16 * k, y: -16 * k)
                }
            }
        }
        .disabled(engine.loopCaptureBusy || isRecording || recorderBusy || recordCountdown > 0)
        .accessibilityLabel(engine.isLoopRecording ? "Stop loop recording" : "Record audio loop")
        .overlay(alignment: .top) {
            // In rails chrome the notice is shown at the bottom of the canvas instead (section 2.5).
            if showLoopSaved && stage.chrome == .bars {
                HStack(spacing: 6) {
                    Image(systemName: loopMessage.contains("saved") ? "checkmark.circle.fill" : loopMessage.contains("Recording") ? "record.circle" : "info.circle.fill")
                        .font(.system(size: 12))
                    Text(loopMessage)
                        .font(.system(size: 11, weight: .semibold, design: .rounded))
                }
                .foregroundColor(loopMessage.contains("saved") ? .green : loopMessage.contains("Recording") ? .red : .orange)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(
                    Capsule()
                        .fill(Color.black.opacity(0.7))
                        .overlay(
                            Capsule().stroke(
                                loopMessage.contains("saved") ? Color.green.opacity(0.3) : Color.orange.opacity(0.3),
                                lineWidth: 1
                            )
                        )
                )
                .offset(y: -40)
                .transition(.opacity)
            }
        }
    }

    func backingControls(_ track: BackingTrack) -> some View {
        VStack(spacing: 4) {
            HStack(spacing: 0) {
                Button {
                    if track.player.isPlaying { track.player.pause(); backingPlaying = false }
                    else { playBacking(track) }
                } label: {
                    Label("Play along with @\(track.credit.username)", systemImage: backingPlaying ? "pause.fill" : "play.fill")
                        .lineLimit(1)
                        .padding(.horizontal, 12)
                        .frame(minHeight: 44)
                }
                .accessibilityLabel(backingPlaying ? "Pause backing track" : "Play backing track")
                .accessibilityHint("Performance by @\(track.credit.username)")

                Button {
                    showBackingMixer.toggle()
                } label: {
                    Image(systemName: backingVolume == 0 ? "speaker.slash.fill" : "slider.horizontal.3")
                        .frame(width: 44, height: 44)
                        .background(.white.opacity(showBackingMixer ? 0.12 : 0), in: Circle())
                }
                .accessibilityLabel(showBackingMixer ? "Hide backing mixer" : "Show backing mixer")
            }

            if showBackingMixer {
                VStack(spacing: 0) {
                    HStack {
                        Text("Backing volume")
                        Spacer()
                        Text(BackingTrackVolume.clamped(backingVolume), format: .percent.precision(.fractionLength(0)))
                            .monospacedDigit()
                    }
                    .foregroundStyle(.white)
                    .accessibilityHidden(true)
                    Slider(value: $backingVolume, in: 0...1, step: 0.05) {
                        Text("Backing volume")
                    }
                    .tint(palette.mediaAccent)
                    .frame(minHeight: 44)
                }
                .frame(maxWidth: 228)
                .padding(.horizontal, 12)
                .padding(.bottom, 4)
            }
        }
        .font(.caption.weight(.semibold))
        .buttonStyle(.plain)
        .foregroundStyle(palette.mediaAccent)
        .background(.black.opacity(0.78), in: RoundedRectangle(cornerRadius: 22))
    }

    var recordButton: some View {
        Button {
            if isRecording { stopRecording() }
            else if recordCountdown > 0 { cancelCountdown() }
            else { startRecordingCountdown() }
        } label: {
            ZStack {
                Circle().fill(.black.opacity(0.55))
                Circle().strokeBorder(.white.opacity(0.8), lineWidth: 1.5)
                if recorderBusy {
                    ProgressView().tint(.white)
                } else if isRecording {
                    RoundedRectangle(cornerRadius: 6).fill(palette.recording).frame(width: 27, height: 27)
                } else if recordCountdown > 0 {
                    VStack(spacing: 0) {
                        Text("\(recordCountdown)")
                            .font(.title3.monospacedDigit().weight(.semibold))
                        if countingBeats {
                            Text("\(recordCountdown == 1 ? "Beat" : "Beats")")
                                .font(.system(size: 10, weight: .semibold))
                        }
                    }
                    .foregroundStyle(.white)
                } else {
                    Circle().fill(palette.recording).padding(7)
                }
            }
            .frame(width: 62, height: 62)
        }
        .buttonStyle(.plain)
        .disabled(recorderBusy || activeAudioLoop != nil)
        .accessibilityLabel(isRecording ? "Stop recording" : recordCountdown > 0 ? "Cancel countdown" : "Record video")
        .accessibilityValue(recordCountdown == 0 ? "" : countingBeats ? "\(recordCountdown) beats remaining" : "\(recordCountdown) seconds remaining")
        .accessibilityIdentifier("record-button")
    }
}

/// Ids of the stage controls that a popover points at (`popoverAnchorSource`).
enum StageAnchor {
    static let presets = "stage-presets"
    static let loops = "stage-loops"
}

// MARK: - iPad: chrome, rails, panel and commands (docs/ipad-native.md, sections 2.1, 2.5, 2.6)

extension ContentView {
    /// The geometry of the stage for the current window. On an iPhone the canvas is the whole window.
    var stage: StageLayout { stageUI.layout }

    var stageControlsLocked: Bool { activeAudioLoop != nil || isRecording || recorderBusy || recordCountdown > 0 }

    /// The top bar, or under 375 pt the condensed one (section 2.5; 1.12 item 8).
    @ViewBuilder var stageTopBar: some View {
        if stage.condensedTopBar {
            condensedTopBar
        } else {
            topBar.stageMaxWidth(layout.isRegular ? stage.barMaxWidth : nil)
        }
    }

    /// At most 4 x 44 + 3 x 8 = 200 pt: the instrument as an icon, Make an instrument, a More menu with
    /// Presets and SharePlay, and the close button.
    var condensedTopBar: some View {
        HStack(spacing: 8) {
            StageInstrumentChip(engine: engine, iconOnly: true)
            if canMakeInstrument {
                Button { showMakeInstrument.toggle() } label: {
                    Image(systemName: "sparkles")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .background(showMakeInstrument ? palette.mediaAccent.opacity(0.6) : .black.opacity(0.4), in: Circle())
                }
                .accessibilityLabel("Make an instrument")
                .accessibilityIdentifier("make-instrument-button")
            }
            Menu {
                Button { stageUI.showPresets = true } label: { Label("Presets", systemImage: "square.stack") }
                    .accessibilityIdentifier("studio-presets-button")
                    .disabled(isRecording || recorderBusy || recordCountdown > 0 || activeAudioLoop != nil)
                Button(action: toggleJam) {
                    Label(engine.jamSession.isActive ? "Leave SharePlay" : "SharePlay", systemImage: "shareplay")
                }
                .disabled(activeDraft?.recordedAtHalfSpeed == true || recordCountdown > 0 || engine.jamSession.isConnecting)
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 44, height: 44)
                    .background(.black.opacity(0.4), in: Circle())
            }
            .accessibilityLabel("More")
            .accessibilityIdentifier("stage-top-more")
            .popoverAnchorSource(StageAnchor.presets)
            Spacer(minLength: 0)
            Button(action: endStageSession) {
                Image(systemName: "xmark")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(.white.opacity(0.85))
                    .frame(width: 44, height: 44)
                    .background(Color.black.opacity(0.4))
                    .clipShape(Circle())
            }
            .accessibilityLabel("End session")
            .disabled(isRecording || recorderBusy || activeAudioLoop != nil)
            .accessibilityIdentifier("close-button")
        }
    }

    func endStageSession() {
        cancelCountdown()
        stopBacking()
        engine.stop()
    }

    /// Settings: the inline panel beside the live stage where there is room, the sheet otherwise (section 2.6).
    func openStageSettings() {
        guard !stageControlsLocked else { return }
        if stage.panelPresentation == .inline {
            withAnimation(.easeInOut(duration: 0.25)) { stageUI.panelOpen.toggle() }
        } else {
            showSheet = true
        }
    }

    func closeStagePanel() {
        guard stageUI.panelOpen else { return }
        withAnimation(.easeInOut(duration: 0.25)) { stageUI.panelOpen = false }
    }

    /// Escape and Cmd-.: close the panel, else cancel a countdown. Never ends a session or stops a take.
    func stageEscape() {
        if stageUI.panelOpen { closeStagePanel() }
        else if recordCountdown > 0 { cancelCountdown() }
    }

    /// The next (`step` 1) or previous (`step` -1) camera filter the player owns, as the swipe does.
    func cycleFilter(_ step: Int) {
        let filters = CAMERA_FILTERS.filter { !$0.isPremium || storeManager.isUnlocked($0.packId ?? "") }
        guard !filters.isEmpty else { return }
        let current = filters.firstIndex(where: { $0.id == engine.selectedFilter.id }) ?? 0
        engine.selectedFilter = filters[((current + step) % filters.count + filters.count) % filters.count]
        withAnimation(.easeOut(duration: 0.2)) { showFilterName = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            withAnimation(.easeOut(duration: 0.3)) { showFilterName = false }
        }
    }

    func toggleRecordTake() {
        if isRecording { stopRecording() }
        else if recordCountdown > 0 { cancelCountdown() }
        else { startRecordingCountdown() }
    }

    // MARK: Rails

    var beatDots: some View {
        HStack(spacing: 5) {
            ForEach(0..<4, id: \.self) { i in
                Circle()
                    .fill(i == engine.currentBeat ? palette.mediaAccent : Color.white.opacity(0.15))
                    .frame(width: 7, height: 7)
                    .scaleEffect(i == engine.currentBeat ? 1.5 : 1.0)
                    .animation(.easeOut(duration: 0.1), value: engine.currentBeat)
            }
        }
        .accessibilityHidden(true)
    }

    /// Top to bottom after the window-controls clearance: close, beat dots, instrument, Make an instrument,
    /// Presets, filter, randomize, SharePlay. Under 600 pt of height the last three fold into a More menu.
    var leadingStageRail: some View {
        StageRail(edge: .leading) {
            VStack(spacing: StageRailMetrics.leadingSpacing) {
                Button(action: endStageSession) {
                    StageRailIcon(systemName: "xmark", tint: .white.opacity(0.9))
                }
                .buttonStyle(.plain)
                .hoverHighlight(Circle())
                .accessibilityLabel("End session")
                .disabled(isRecording || recorderBusy || activeAudioLoop != nil)
                .accessibilityIdentifier("close-button")

                beatDots.frame(height: 20)

                StageInstrumentChip(engine: engine, iconOnly: true)

                if canMakeInstrument {
                    Button { showMakeInstrument.toggle() } label: {
                        StageRailIcon(systemName: "sparkles",
                                      fill: showMakeInstrument ? palette.mediaAccent.opacity(0.6) : Color.white.opacity(0.1))
                    }
                    .buttonStyle(.plain)
                    .hoverHighlight(Circle())
                    .accessibilityLabel("Make an instrument")
                    .accessibilityIdentifier("make-instrument-button")
                }

                Button { stageUI.showPresets = true } label: { StageRailIcon(systemName: "square.stack") }
                    .buttonStyle(.plain)
                    .hoverHighlight(Circle())
                    .accessibilityLabel("Presets")
                    .accessibilityIdentifier("studio-presets-button")
                    .disabled(isRecording || recorderBusy || recordCountdown > 0 || activeAudioLoop != nil)
                    .popoverAnchorSource(StageAnchor.presets)

                if stage.railOverflow {
                    Menu {
                        Button { cycleFilter(1) } label: { Label("Next filter", systemImage: "camera.filters") }
                        Button(action: randomizeSettings) { Label("Randomize sound", systemImage: "dice") }
                            .disabled(isRecording || recordCountdown > 0)
                        Button(action: toggleJam) {
                            Label(engine.jamSession.isActive ? "Leave SharePlay" : "SharePlay", systemImage: "shareplay")
                        }
                        .disabled(activeDraft?.recordedAtHalfSpeed == true || recordCountdown > 0)
                    } label: {
                        StageRailIcon(systemName: "ellipsis")
                    }
                    .hoverHighlight(Circle())
                    .accessibilityLabel("More")
                    .accessibilityIdentifier("stage-rail-more")
                } else {
                    Button { cycleFilter(1) } label: { StageRailIcon(systemName: "camera.filters") }
                        .buttonStyle(.plain)
                        .hoverHighlight(Circle())
                        .accessibilityLabel("Next camera filter")
                        .accessibilityValue(engine.selectedFilter.name)
                        .accessibilityIdentifier("stage-filter-button")
                    Button(action: randomizeSettings) { StageRailIcon(systemName: "dice") }
                        .buttonStyle(.plain)
                        .hoverHighlight(Circle())
                        .accessibilityLabel("Randomize sound")
                        .accessibilityIdentifier("stage-randomize-button")
                        .disabled(isRecording || recordCountdown > 0)
                    JamButton(jam: engine.jamSession, action: toggleJam, diameter: StageRailMetrics.button)
                        .hoverHighlight(Circle())
                        .disabled(activeDraft?.recordedAtHalfSpeed == true || recordCountdown > 0)
                }
                Spacer(minLength: 0)
            }
            .padding(.top, layout.safeArea.top + LayoutMetrics.windowControlsClearance)
            .padding(.bottom, max(12, layout.safeArea.bottom))
        }
    }

    /// Vertically centred: settings, the loop shelf, loop recording, half speed and the record button.
    var trailingStageRail: some View {
        StageRail(edge: .trailing) {
            VStack(spacing: StageRailMetrics.trailingSpacing) {
                Spacer(minLength: 0)
                Button(action: openStageSettings) {
                    StageRailIcon(systemName: "slider.horizontal.3",
                                  fill: stageUI.panelOpen ? palette.mediaAccent.opacity(0.45) : Color.white.opacity(0.1))
                }
                .buttonStyle(.plain)
                .hoverHighlight(Circle())
                .accessibilityLabel("Music settings")
                .accessibilityValue(stageUI.panelOpen ? "Open" : "")
                .accessibilityIdentifier("settings-button")
                .disabled(stageControlsLocked)

                Button { stageUI.showLoops = true } label: { StageRailIcon(systemName: "tray.full") }
                    .buttonStyle(.plain)
                    .hoverHighlight(Circle())
                    .accessibilityLabel("Loops")
                    .accessibilityIdentifier("stage-loop-shelf")
                    .disabled(stageControlsLocked)
                    .popoverAnchorSource(StageAnchor.loops)

                loopRecordControl(diameter: StageRailMetrics.button)
                    .hoverHighlight(Circle())

                Button { recordAtHalfSpeed.toggle() } label: {
                    StageRailIcon(systemName: "tortoise",
                                  tint: recordAtHalfSpeed ? palette.mediaOnAccent : Color.white,
                                  fill: recordAtHalfSpeed ? palette.mediaAccent : Color.white.opacity(0.1))
                }
                .buttonStyle(.plain)
                .hoverHighlight(Circle())
                .accessibilityLabel("Half-speed recording")
                .accessibilityValue(recordAtHalfSpeed ? "On" : "Off")
                .accessibilityIdentifier("half-speed-recording")
                .opacity(isRecording || recorderBusy || recordCountdown > 0 ? 0.35 : 1)
                .disabled(isRecording || recorderBusy || recordCountdown > 0)

                recordButton
                    .hoverLift()
                Spacer(minLength: 0)
            }
            .padding(.vertical, 12)
        }
    }

    /// The loop notice of the bottom bar, on its own for the canvas in rails chrome.
    @ViewBuilder var loopToast: some View {
        if showLoopSaved {
            HStack(spacing: 6) {
                Image(systemName: loopMessage.contains("saved") ? "checkmark.circle.fill"
                      : loopMessage.contains("Recording") ? "record.circle" : "info.circle.fill")
                    .font(.system(size: 12))
                Text(loopMessage)
                    .font(.system(size: 11, weight: .semibold, design: .rounded))
            }
            .foregroundColor(loopMessage.contains("saved") ? .green : loopMessage.contains("Recording") ? .red : .orange)
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Capsule().fill(Color.black.opacity(0.7)))
            .transition(.opacity)
        }
    }

    @ViewBuilder var stageToasts: some View {
        loopToast
        if showFilterName {
            Text(engine.selectedFilter.emoji + " " + engine.selectedFilter.name)
                .font(.system(size: 16, weight: .bold, design: .rounded))
                .foregroundColor(.white)
                .padding(.horizontal, 20)
                .padding(.vertical, 10)
                .background(Capsule().fill(Color.black.opacity(0.5)))
                .transition(.opacity)
        }
        if showRandomizedToast {
            Text("\u{1F3B2} Randomized!")
                .font(.system(size: 16, weight: .bold, design: .rounded))
                .foregroundColor(.white)
                .padding(.horizontal, 20)
                .padding(.vertical, 10)
                .background(Capsule().fill(Color.purple.opacity(0.6)))
                .transition(.opacity)
        }
    }

    /// The status of the stage: SharePlay, the backing track, the reply target, the camera and the code.
    /// Rails chrome stacks it in the top-leading corner of the canvas.
    var railsStatusStack: some View {
        VStack(alignment: .leading, spacing: 8) {
            JamStatus(jam: engine.jamSession)
            if let backing, !isRecording, !recorderBusy, recordCountdown == 0 {
                backingControls(backing).frame(maxWidth: 300, alignment: .leading)
            }
            if let replyTarget, !isRecording, !recorderBusy, recordCountdown == 0 {
                ReplyingToPill(target: replyTarget) { self.replyTarget = nil }
            }
            if !isRecording, !recorderBusy, recordCountdown == 0,
               hasSeenOnboarding || !engine.scaleChordMelodyModeEnabled {
                cameraInputStatus.frame(maxWidth: 240, alignment: .leading)
            }
            if let issue = engine.auxiliaryAudioIssue, !isRecording, recordCountdown == 0 {
                Text(issue)
                    .font(.caption).multilineTextAlignment(.leading)
                    .padding(.horizontal, 12).padding(.vertical, 7)
                    .background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 12))
                    .frame(maxWidth: 240, alignment: .leading)
                    .allowsHitTesting(false)
            }
            if melodicActive {
                codePill.frame(maxWidth: 240, alignment: .leading)
            }
        }
    }

    /// Rails chrome: two rails beside the canvas, and the rest of the HUD against the canvas edges.
    var railsHUD: some View {
        let canvas = stage.canvas
        let bottomWidth = max(0, min(520, canvas.width - 32))
        return ZStack {
            leadingStageRail
                .stageHUDFrame(stage.leadingRail)
            trailingStageRail
                .stageHUDFrame(stage.trailingRail)

            ZStack {
                railsStatusStack
                    .padding(12)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)

                if melodicActive {
                    HStack(alignment: .bottom, spacing: 10) {
                        noteBadge
                        beatRing
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                    .allowsHitTesting(false)
                }

                VStack(spacing: 10) {
                    stageToasts
                    if engine.gridModeEnabled {
                        gridQuickBar.frame(maxWidth: bottomWidth)
                    }
                    if engine.drumModeEnabled {
                        drumXYPad.frame(maxWidth: bottomWidth)
                    }
                    if showMakeInstrument && canMakeInstrument {
                        MakeInstrumentPanel(engine: engine, store: storeManager) { showMakeInstrument = false }
                            .frame(maxWidth: bottomWidth)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                // Above the software keyboard, which covers the bottom of the canvas; the canvas does not move.
                .padding(.bottom, 16 + max(0, canvas.maxY - (stageUI.keyboardTop ?? .infinity)))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            }
            .stageHUDFrame(canvas)
            .opacity(melodicActive && !chromeVisible ? 0 : 1)
            .allowsHitTesting(chromeVisible || !melodicActive)
        }
    }

    // MARK: Inline settings panel

    @ViewBuilder var inlineSettingsPanel: some View {
        if stage.panelOpen {
            ControlSheet(engine: engine, storeManager: storeManager,
                         playInput: Binding(get: { engine.playInput }, set: changePlayInput),
                         hideSkeletonWhenRecording: $hideSkeletonWhenRecording,
                         recordPerformanceMicrophone: $recordPerformanceMicrophone,
                         onClose: closeStagePanel)
                .frame(width: stage.panel.width, height: stage.panel.height)
                .overlay(alignment: .leading) {
                    Rectangle().fill(palette.border).frame(width: 1).ignoresSafeArea()
                }
                .position(x: stage.panel.midX, y: stage.panel.midY)
                .ignoresSafeArea()
                .transition(.move(edge: .trailing))
        }
    }

    // MARK: Commands

    /// What the menu bar and the Command-key shortcuts may do on the stage right now (sections 1.8, 1.9).
    var stageCommandSet: Set<AppCommand> {
        guard engine.isRunning else { return [] }
        var commands: Set<AppCommand> = [.nextFilter, .previousFilter, .escape]
        let takeBusy = isRecording || recorderBusy || recordCountdown > 0
        if !recorderBusy && activeAudioLoop == nil { commands.insert(.recordTake) }
        if !takeBusy {
            commands.formUnion([.recordLoop, .showLoops, .showPresets, .randomizeSound, .toggleHalfSpeed])
            if activeAudioLoop == nil { commands.formUnion([.openSettings, .endSession]) }
        }
        if activeAudioLoop != nil { commands.insert(.recordLoop) }
        if canMakeInstrument { commands.insert(.makeInstrument) }
        return commands
    }

    func stageCommands<V: View>(_ content: V) -> some View {
        content
            .onAppCommand(.recordTake) { toggleRecordTake() }
            .onAppCommand(.recordLoop) { toggleAudioLoop() }
            .onAppCommand(.toggleHalfSpeed) { recordAtHalfSpeed.toggle() }
            .onAppCommand(.showLoops) { stageUI.showLoops = true }
            .onAppCommand(.showPresets) { stageUI.showPresets = true }
            .onAppCommand(.makeInstrument) { if canMakeInstrument { showMakeInstrument.toggle() } }
            .onAppCommand(.nextFilter) { cycleFilter(1) }
            .onAppCommand(.previousFilter) { cycleFilter(-1) }
            .onAppCommand(.randomizeSound) { randomizeSettings() }
            .onAppCommand(.endSession) { if !stageControlsLocked { endStageSession() } }
            .onAppCommand(.openSettings) { if engine.isRunning { openStageSettings() } }
            .onAppCommand(.escape) { stageEscape() }
            .onAppear { AppCommandRouter.shared.setEnabled(stageCommandSet, for: .stage) }
            .onChange(of: stageCommandSet) { AppCommandRouter.shared.setEnabled($0, for: .stage) }
            .onDisappear { AppCommandRouter.shared.setEnabled([], for: .stage) }
    }
}
