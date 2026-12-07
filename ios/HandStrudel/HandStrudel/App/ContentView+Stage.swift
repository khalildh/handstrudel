import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. The stage: its view, backdrop, status and the grid and drum surfaces.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    func playFirstNote(_ midi: Int) {
        if ProcessInfo.processInfo.arguments.contains("--uitesting") { return }
        if engine.scaleUseSoundFont,
           engine.soundFontEngine.startIfNeeded(program: engine.selectedSoundFontInstrument.program) {
            engine.soundFontEngine.oneShot(midi: midi, velocity: 0.75, duration: 0.48)
            AppAnalytics.shared.record(.firstNote)
        } else {
            engine.strudelBridge.playNote(midi: midi, waveform: engine.selectedWaveform,
                                          velocity: 0.75, duration: 0.48)
            if engine.strudelBridge.isReady { AppAnalytics.shared.record(.firstNote) }
        }
        engine.haptics.noteTrigger()
    }

    // MARK: - Weave inputs & melodic-active probe

    /// Music-reactive accent color, derived from the existing `strudelHue`.
    /// Saturation/brightness fixed so the color stays legible on black at any
    /// hue.
    var accentColor: Color {
        let h = strudelHue
        return Color(hue: h < 0 ? h + 1 : h, saturation: 0.68, brightness: 1.0)
    }

    /// Normalize a live musical parameter to 0…1 using its `PARAM_DEFS` range.
    /// Falls back to 0.5 when the param isn't registered (Weave keeps moving).
    func normalizedParam(_ id: String) -> Double {
        guard let def = PARAM_DEFS.first(where: { $0.id == id }) else { return 0.5 }
        let v = engine.smoothedParams[id] ?? def.defaultValue
        let range = def.max - def.min
        guard range > 0 else { return 0.5 }
        return max(0, min(1, (v - def.min) / range))
    }

    /// True when the active mode is a "melodic-family" mode (vanilla Melodic,
    /// Flow, Hybrid, Lead). These share the Weave + center-note display and
    /// support tap-to-hide HUD. All other modes have their own spatial UI.
    var melodicActive: Bool {
        !engine.gridModeEnabled && !engine.drumModeEnabled
            && !engine.learnModeEnabled && !engine.chordMelodyModeEnabled
            && !engine.radialChordMelodyModeEnabled && !engine.splitChordMelodyModeEnabled && !engine.scaleChordMelodyModeEnabled
            && !engine.soundFontModeEnabled && engine.surfaceInstrument == nil
    }

    // MARK: - Split / Scale overlay data helpers

    /// Lettered chord names per zone, with a "⁷" suffix in Scale mode to
    /// signal the 7th-chord voicing.
    func splitChordNames(zoneDegrees: [Int], rules: WheelRules) -> [String] {
        zoneDegrees.map {
            chordDisplayName(key: engine.selectedKey, scale: engine.selectedScale, degree: $0) + rules.chordNameSuffix
        }
    }

    /// MIDI notes the melody side maps to. Split: triad × 3 octaves (9 notes,
    /// chord-tone snap). Scale: one octave of the full diatonic scale (7).
    func splitMelodyMidis(melodyDegree: Int, rules: WheelRules) -> [Int] {
        rules.noteLanes(key: engine.selectedKey, scale: engine.selectedScale, chordDegree: melodyDegree)
    }

    /// Lane indices that are chord tones of the active chord (Scale mode only).
    /// The overlay colors these with the chord accent so the player can see
    /// safe targets — Split returns an empty set since every lane is already
    /// a chord tone.
    func splitChordToneLanes(melodyMidis: [Int], melodyDegree: Int, rules: WheelRules) -> Set<Int> {
        rules.chordToneLanes(key: engine.selectedKey, scale: engine.selectedScale,
                             chordDegree: melodyDegree, lanes: melodyMidis)
    }

    // MARK: - Performance View

    func randomizeSettings() {
        let allKeys = MusicKey.allCases
        let allScales = Scale.allCases.filter { $0.packId.map(storeManager.isUnlocked) ?? true }
        let waveformIds = WAVEFORMS.map(\.id)

        engine.selectedKey = allKeys.randomElement() ?? .C
        engine.selectedScale = allScales.randomElement() ?? .pentatonic
        engine.selectedWaveform = waveformIds.randomElement() ?? "sawtooth"
        engine.manualBPM = Double(Int.random(in: 80...160))
        engine.recomputeScaleNotes()

        withAnimation(.easeOut(duration: 0.2)) { showRandomizedToast = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
            withAnimation(.easeOut(duration: 0.3)) { showRandomizedToast = false }
        }
    }

    /// The stage. Every layer that draws or measures in the camera picture is framed to `stage.canvas`
    /// (section 2.1); the HUD is the iPhone's bars, or the two rails beside the canvas in rails chrome (2.5).
    var performanceView: some View {
        stageCommands(stageBody)
            .environment(\.stageScale, stage.scale)
            .onChange(of: stage.panelPresentation) { presentation in
                // A window that became too narrow for the inline panel closes it; it is not re-presented as a sheet.
                if presentation == .sheet { stageUI.panelOpen = false }
            }
            .onChange(of: stage.container) { size in stageSizeChanged(size) }
    }

    var stageBody: some View {
        ZStack {
            // The stage's own window, for the watermark and the take region of a take (iPad may have several).
            WindowReader { stageUI.window = $0 }
                .frame(width: 0, height: 0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)

            // Shake-to-randomize detector
            ShakeDetectorView { randomizeSettings() }
                .frame(width: 0, height: 0)
                .allowsHitTesting(false)

            performanceBackdrop

            // The Weave — the music made visible. Lives under the hand
            // skeleton so your hands stay the clear instrument. Melodic-family
            // modes only; the other modes have their own spatial UI.
            if melodicActive {
                WeaveView(
                    hue: strudelHue,
                    energy: normalizedParam("gain"),
                    space: normalizedParam("reverb"),
                    brightness: normalizedParam("lpf"),
                    speed: max(0, min(1, (engine.bpm - 50) / 155)),
                    complexity: max(normalizedParam("crush"), normalizedParam("shape"))
                )
                .stageFrame(stage.canvas)
            }

            // Current note at the heart of the weave. Stays visible when the
            // HUD is hidden — it's content, not chrome.
            if melodicActive {
                Text(engine.noteDisplay)
                    .font(.system(size: 72 * stage.scale, weight: .ultraLight))
                    .foregroundColor(.white.opacity(0.92))
                    .shadow(color: accentColor.opacity(0.6), radius: 24)
                    .scaleEffect(engine.currentBeat == 0 ? 1.06 : 1.0)
                    .animation(.spring(response: 0.2, dampingFraction: 0.6), value: engine.currentBeat)
                    .allowsHitTesting(false)
                    .centredOnStageCanvas(stage)
            }

            // Hand skeleton overlay with glow (aspect-corrected)
            HandOverlayView(
                handsState: engine.handsState,
                videoAspect: engine.handTracker.videoWidth / engine.handTracker.videoHeight,
                theme: engine.selectedHandTheme
            )
                .stageFrame(stage.canvas)
                .allowsHitTesting(false)
                .opacity(isRecording && hideSkeletonWhenRecording ? 0 : 1)

            #if DEBUG
            if UITestNoteLog.isEnabled {
                // Exposes the notes actually sent to the synths to UI tests.
                TimelineView(.periodic(from: .now, by: 0.2)) { _ in
                    Text("notes")
                        .font(.system(size: 2))
                        .opacity(0.02)
                        .accessibilityIdentifier("uitest-note-log")
                        .accessibilityValue(UITestNoteLog.shared.snapshot)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .allowsHitTesting(false)
            }
            #endif

            // Grid mode note lanes overlay (tappable for one-hand play)
            if engine.gridModeEnabled {
                noteGridOverlay
                    .stageFrame(stage.canvas)
            }

            // Drum zone overlay (tappable pads)
            if engine.drumModeEnabled {
                drumZoneOverlay
                    .stageFrame(stage.canvas)
            }

            // Chord+Melody / SoundFont mode overlay (chord zones + melody lanes).
            // Both modes share the same two-hand interaction and chordMelody*
            // UI state, so they render the same overlay.
            if engine.chordMelodyModeEnabled || engine.soundFontModeEnabled {
                ChordMelodyOverlayView(
                    zoneDegrees: engine.chordMelodyModeManager.zoneDegrees,
                    currentChordZone: engine.chordMelodyChordHandLane,
                    chordHandPinching: engine.chordMelodyModeManager.isChordHandPinching,
                    currentOctaveShift: engine.chordMelodyOctaveShift,
                    currentChordName: engine.chordMelodyCurrentChordName.isEmpty ? ""
                        : engine.chordMelodyCurrentChordName + engine.chordVoicing.chordNameSuffix,
                    melodyLane: engine.chordMelodyMelodyLane,
                    melodyHandPinching: engine.chordMelodyModeManager.isMelodyHandPinching,
                    melodyLaneCount: engine.wheelMelodyLanes(degree: engine.chordMelodyCurrentDegree ?? 0).count,
                    swapHands: engine.chordMelodySwapHands,
                    lanePadding: chordMelodyLanePadding
                )
                .stageFrame(stage.canvas)
            }

            // Radial chord+melody overlay (one centered wheel: chords on the
            // outer ring, melody on the inner ring, rest in the middle).
            if engine.radialChordMelodyModeEnabled {
                let zoneDegrees = engine.chordMelodyModeManager.zoneDegrees
                let chordNames = zoneDegrees.map { engine.wheelChordName(degree: $0) }
                let melodyDegree = engine.chordMelodyCurrentDegree ?? zoneDegrees.first ?? 0
                let melodyMidis = engine.wheelMelodyLanes(degree: melodyDegree)
                let melodyNames = melodyMidis.map { pitchClassName($0) }
                RadialChordMelodyOverlayView(
                    zoneDegrees: zoneDegrees,
                    chordNames: chordNames,
                    currentChordZone: engine.chordMelodyChordHandLane,
                    chordHandPinching: engine.chordMelodyModeManager.isChordHandPinching,
                    chordResting: engine.chordMelodyModeManager.chordResting,
                    currentChordName: engine.chordMelodyCurrentChordName,
                    melodyNames: melodyNames,
                    melodyLane: engine.chordMelodyMelodyLane,
                    melodyHandPinching: engine.chordMelodyModeManager.isMelodyHandPinching,
                    melodyResting: engine.chordMelodyModeManager.melodyResting
                )
                .stageFrame(stage.canvas)
            }

            // Split / Scale chord+melody overlay (single circle cut in half).
            // Scale mode has 7 melody wedges = one octave of the scale; Split
            // has 3 octaves of chord tones (9 wedges, 12 with 7ths). The overlay
            // takes the same shape either way; what differs is the melody
            // labels + the count.
            if engine.splitChordMelodyModeEnabled || engine.scaleChordMelodyModeEnabled {
                let rules = engine.wheelRules
                let swapHands = engine.wheelSwapHands
                let zoneDegrees = engine.chordMelodyModeManager.zoneDegrees
                let chordNames = splitChordNames(zoneDegrees: zoneDegrees, rules: rules)
                let melodyDegree = engine.chordMelodyCurrentDegree ?? zoneDegrees.first ?? 0
                let melodyMidis = splitMelodyMidis(melodyDegree: melodyDegree, rules: rules)
                let melodyNames = melodyMidis.map { pitchClassName($0) }
                let melodyCount = melodyMidis.count
                let chordToneLanes = splitChordToneLanes(melodyMidis: melodyMidis, melodyDegree: melodyDegree, rules: rules)
                SplitChordMelodyOverlayView(
                    zoneDegrees: zoneDegrees,
                    chordNames: chordNames,
                    currentChordZone: engine.chordMelodyChordHandLane,
                    chordHandPinching: engine.chordMelodyModeManager.isChordHandPinching,
                    chordResting: engine.chordMelodyModeManager.chordResting,
                    currentChordName: engine.chordMelodyCurrentChordName,
                    chordOctaveShift: engine.chordMelodyOctaveShift,
                    melodyNames: melodyNames,
                    melodyLane: engine.chordMelodyMelodyLane,
                    melodyHandPinching: engine.chordMelodyModeManager.isMelodyHandPinching,
                    melodyResting: engine.chordMelodyModeManager.melodyResting,
                    swapHands: swapHands,
                    touchedChordSubzones: splitTouchChordZones,
                    touchedMelodyNotes: splitTouchMelodyNotes,
                    chordToneLanes: chordToneLanes,
                    melodyOctaveShift: engine.chordMelodyModeManager.currentMelodyOctaveShift,
                    scaleLayout: rules.notesOctaveBand,
                    geometry: rules.geometry
                )
                .stageFrame(stage.canvas)
                .accessibilityHidden(true)

                // Multitouch / drag layer on top of the visualization. Each
                // finger lights up its zone and re-fires when it crosses into
                // a new one — same feel as the grid mode multitouch.
                SplitTouchOverlay(
                    zoneCount: max(1, zoneDegrees.count),
                    melodyCount: melodyCount,
                    swapHands: swapHands,
                    enabled: !engine.isPaused && scenePhase == .active,
                    chordLabels: chordNames,
                    melodyLabels: melodyMidis.map { midiNoteName($0) },
                    melodyOctaveBand: rules.notesOctaveBand,
                    geometry: rules.geometry,
                    onZoneEnter: { voice, zone in splitTouchEnter(parentVoice: voice, zone: zone) },
                    onZoneExit: { voice in splitTouchExit(parentVoice: voice) },
                    touchedChordSubzones: $splitTouchChordZones,
                    touchedMelodyNotes: $splitTouchMelodyNotes
                )
                .stageFrame(stage.canvas)
            }

            // Format 2 instruments (grid, keys, pads, orbs, …) on the generic renderer.
            if engine.surfaceInstrument != nil {
                InstrumentSurfaceView(player: engine.instrumentSurface,
                                      enabled: !engine.isPaused && scenePhase == .active,
                                      barsOverCanvas: stage.barsOverCanvas, regular: layout.isRegular)
                    .stageFrame(stage.canvas)
            }
            #if DEBUG
            EngineNoteLogProbe()
            #endif

            // Learn mode overlay (Guitar Hero scrolling notes)
            if engine.learnModeEnabled {
                let gridNotes = scaleNotes(key: engine.selectedKey, scale: engine.selectedScale,
                                          baseOctave: engine.gridBaseOctave, octaveRange: engine.gridOctaveRange)
                LearnOverlayView(
                    noteCount: gridNotes.count,
                    scaleNotes: gridNotes,
                    visibleNotes: engine.learnVisibleNotes,
                    hitEffects: engine.learnHitEffects,
                    score: engine.learnScore,
                    songComplete: engine.learnSongComplete,
                    songName: engine.currentLearnSong?.name ?? "",
                    leftPinchX: engine.handsState.left?.pinchX,
                    leftPinchY: engine.handsState.left?.pinchY,
                    rightPinchX: engine.handsState.right?.pinchX,
                    rightPinchY: engine.handsState.right?.pinchY,
                    leftPinching: (engine.handsState.left?.pinch ?? 0) > 0.8,
                    rightPinching: (engine.handsState.right?.pinch ?? 0) > 0.8,
                    videoAspect: engine.handTracker.videoWidth / engine.handTracker.videoHeight,
                    countdownValue: engine.learnModeManager.countdownValue,
                    isCountingDown: engine.learnModeManager.isCountingDown,
                    onPlayAgain: {
                        if let song = engine.currentLearnSong { engine.loadLearnSong(song) }
                    },
                    onPickSong: { showLearnPicker = true },
                    onTapLane: engine.tapLearnLane,
                    onViewportChange: engine.updateLearnViewport,
                    laneTop: Double(stage.laneTop),
                    laneBottom: Double(stage.laneBottom)
                )
                .stageFrame(stage.canvas)
            }

            // Tap an empty area (melodic mode only) to hide/show the HUD for a
            // clean view of the camera + Weave. Sits below the floating UI so
            // buttons still receive their own taps; when the HUD is hidden it
            // captures the next tap to bring it back.
            if melodicActive {
                Color.clear
                    .contentShape(Rectangle())
                    .ignoresSafeArea()
                    .onTapGesture {
                        withAnimation(.easeInOut(duration: 0.25)) { chromeVisible.toggle() }
                    }
            }

            // Floating UI overlays
            if stage.chrome == .rails {
                railsHUD
            } else {
                barsHUD
            }

            if isRecording || recordCountdown > 0, takeRegion != stage.canvas {
                TakeRegionMask(canvas: stage.canvas, region: takeRegion)
                    .stageFrame(CGRect(origin: .zero, size: stage.container))
            }

            inlineSettingsPanel

            #if DEBUG
            if LayoutTestHooks.isUITesting {
                Color.clear
                    .frame(width: 1, height: 1)
                    .allowsHitTesting(false)
                    .accessibilityElement()
                    .accessibilityLabel("Stage layout")
                    .accessibilityValue(stageProbeValue)
                    .accessibilityIdentifier("stage-layout-probe")
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
            #endif
        }
        .sheet(isPresented: $showLearnPicker) {
            LearnSongPicker { song in
                engine.loadLearnSong(song)
                showLearnPicker = false
            }
        }
        .sheet(isPresented: $showSheet) {
            ControlSheet(engine: engine, storeManager: storeManager,
                         playInput: Binding(get: { engine.playInput }, set: changePlayInput),
                         hideSkeletonWhenRecording: $hideSkeletonWhenRecording,
                         recordPerformanceMicrophone: $recordPerformanceMicrophone)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .onAppear { engine.pause() }
                .onDisappear { engine.resume() }
        }
    }

    /// Bars chrome: today's top bar and bottom controls, over the canvas on every iPhone. In regular width they
    /// are centred and at most `barMaxWidth` wide; with the inline panel open they stay beside it.
    var barsHUD: some View {
            VStack {
                // Top bar: close button + beat dots
                stageTopBar
                    .padding(.horizontal, 16)
                    .padding(.top, 8)

                // Jam session indicator
                JamStatus(jam: engine.jamSession)
                if let backing, !isRecording, !recorderBusy, recordCountdown == 0 {
                    backingControls(backing)
                        .padding(.horizontal, 16)
                        .stageMaxWidth(layout.isRegular ? 420 : nil)
                }
                if let replyTarget, !isRecording, !recorderBusy, recordCountdown == 0 {
                    ReplyingToPill(target: replyTarget) { self.replyTarget = nil }
                }
                if !isRecording, !recorderBusy, recordCountdown == 0,
                    hasSeenOnboarding || !engine.scaleChordMelodyModeEnabled {
                    cameraInputStatus
                        .stageMaxWidth(layout.isRegular ? 420 : nil)
                }
                if let issue = engine.auxiliaryAudioIssue, !isRecording, recordCountdown == 0 {
                    Text(issue)
                        .font(.caption).multilineTextAlignment(.center)
                        .padding(.horizontal, 12).padding(.vertical, 7)
                        .background(.black.opacity(0.75), in: RoundedRectangle(cornerRadius: 12))
                        .padding(.horizontal, 16)
                        .allowsHitTesting(false)
                }

                // Floating code pill — hide in grid/drum/learn/chord/soundfont mode
                if !engine.gridModeEnabled && !engine.drumModeEnabled && !engine.learnModeEnabled && !engine.chordMelodyModeEnabled && !engine.radialChordMelodyModeEnabled && !engine.splitChordMelodyModeEnabled && !engine.scaleChordMelodyModeEnabled && !engine.soundFontModeEnabled && engine.surfaceInstrument == nil {
                    codePill
                        .padding(.horizontal, 20)
                        .padding(.top, 2)
                }

                Spacer()

                // Note badge — hide in grid/drum/learn/chord/soundfont mode
                if !engine.gridModeEnabled && !engine.drumModeEnabled && !engine.learnModeEnabled && !engine.chordMelodyModeEnabled && !engine.radialChordMelodyModeEnabled && !engine.splitChordMelodyModeEnabled && !engine.scaleChordMelodyModeEnabled && !engine.soundFontModeEnabled && engine.surfaceInstrument == nil {
                    noteBadge

                    beatRing
                        .padding(.bottom, 8)
                }

                // Grid quick controls (range + octave)
                if engine.gridModeEnabled {
                    gridQuickBar
                        .stageMaxWidth(layout.isRegular ? 520 : nil)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 4)
                }

                // Drum XY pad (bottom area, below drum lanes)
                if engine.drumModeEnabled {
                    drumXYPad
                        .stageMaxWidth(layout.isRegular ? 520 : nil)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 4)
                }

                // Bottom controls, or the "Make an instrument" panel in their place. In regular width there is
                // room for both, so the panel sits above the controls and the record button stays in reach.
                let makingInstrument = showMakeInstrument && canMakeInstrument
                if makingInstrument {
                    MakeInstrumentPanel(engine: engine, store: storeManager) { showMakeInstrument = false }
                        .stageMaxWidth(layout.isRegular ? 520 : nil)
                        .padding(.horizontal, 12)
                        .padding(.bottom, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
                if !makingInstrument || layout.isRegular {
                    bottomControls
                        .stageMaxWidth(layout.isRegular ? stage.barMaxWidth : nil)
                        .padding(.horizontal, 16)
                        .padding(.bottom, 16)
                }

                // Filter name toast
                if showFilterName {
                    Text(engine.selectedFilter.emoji + " " + engine.selectedFilter.name)
                        .font(.system(size: 16, weight: .bold, design: .rounded))
                        .foregroundColor(.white)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(Color.black.opacity(0.5)))
                        .transition(.opacity)
                }

                // Shake-to-randomize toast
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
            .opacity(melodicActive && !chromeVisible ? 0 : 1)
            .allowsHitTesting(chromeVisible || !melodicActive)
            .simultaneousGesture(
                DragGesture(minimumDistance: 50)
                    .onEnded { value in
                        // Don't swipe filters while using drum XY pad or grid
                        guard engine.playInput == .air, !engine.drumModeEnabled && !engine.gridModeEnabled && !showBackingMixer else { return }
                        guard abs(value.translation.width) > abs(value.translation.height) else { return }
                        let filters = CAMERA_FILTERS.filter { !$0.isPremium || storeManager.isUnlocked($0.packId ?? "") }
                        guard let currentIdx = filters.firstIndex(where: { $0.id == engine.selectedFilter.id }) else { return }

                        let newIdx: Int
                        if value.translation.width < 0 {
                            // Swipe left → next filter
                            newIdx = (currentIdx + 1) % filters.count
                        } else {
                            // Swipe right → previous filter
                            newIdx = (currentIdx - 1 + filters.count) % filters.count
                        }
                        engine.selectedFilter = filters[newIdx]

                        // Show filter name briefly
                        withAnimation(.easeOut(duration: 0.2)) { showFilterName = true }
                        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2) {
                            withAnimation(.easeOut(duration: 0.3)) { showFilterName = false }
                        }
                    }
            )
            .padding(.trailing, stage.panel.width)
    }

    /// The padding of the chord-melody lanes. Every iPhone keeps the symmetric 0.15 it has always drawn (the
    /// engine maps the melody hand with 0.15 / 0.20 there; changing the iPhone picture needs a decision in
    /// section 1.12). Everywhere else the lanes are drawn with the layout's padding, which the engine uses.
    var chordMelodyLanePadding: (top: CGFloat, bottom: CGFloat) {
        layout.isCompact && stage.barsOverCanvas ? (0.15, 0.15) : (stage.laneTop, stage.laneBottom)
    }

    /// The part of the canvas a take records (section 2.7): the canvas, or the centred square around a wheel
    /// in a landscape canvas.
    var takeRegion: CGRect {
        let wheel = engine.radialChordMelodyModeEnabled || engine.splitChordMelodyModeEnabled
            || engine.scaleChordMelodyModeEnabled
        return TakeFramer.takeRegion(canvas: stage.canvas, surface: wheel ? .wheel : .full)
    }

    #if DEBUG
    var stageProbeValue: String {
        let tracker = engine.handTracker
        return StageProbe.value(layout: stage, videoAspect: tracker.videoWidth / max(1, tracker.videoHeight),
                                take: takeRegion, watermark: watermarkView?.frame ?? .zero)
    }
    #endif

    @ViewBuilder var performanceBackdrop: some View {
        if engine.playInput == .air {
            ZStack {
                CameraView(handTracker: engine.handTracker)
                if let color = engine.selectedFilter.overlayColor {
                    color.opacity(engine.selectedFilter.overlayOpacity).blendMode(engine.selectedFilter.blendMode)
                }
            }
            .saturation(engine.selectedFilter.saturation)
            .contrast(engine.selectedFilter.contrast)
            .brightness(engine.selectedFilter.brightness)
            .hueRotation(.degrees(engine.selectedFilter.hueRotation))
            .stageFrame(stage.canvas)
        } else {
            RadialGradient(colors: [palette.mediaAccent.opacity(0.11), .black], center: .center, startRadius: 10,
                           endRadius: 350 * stage.scale)
                .stageFrame(stage.canvas)
                .allowsHitTesting(false)
        }
    }

    @ViewBuilder var cameraInputStatus: some View {
        if engine.playInput == .air {
            CameraRecoveryBanner(tracker: engine.handTracker, onRetry: engine.startCameraIfRequested) {
                changePlayInput(.touch)
            }
        } else {
            Label("Camera off", systemImage: "video.slash")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(.black.opacity(0.6), in: Capsule())
                .allowsHitTesting(false)
                .accessibilityIdentifier("touch-camera-off")
        }
    }

    /// Short label for the play mode a clip was recorded in (shown on posts).
    var currentModeName: String {
        if engine.scaleChordMelodyModeEnabled { return "scale" }
        if engine.splitChordMelodyModeEnabled { return "split" }
        if engine.radialChordMelodyModeEnabled { return "radial" }
        if engine.chordMelodyModeEnabled { return "chord-melody" }
        if engine.gridModeEnabled { return "grid" }
        if engine.drumModeEnabled { return "drums" }
        if engine.learnModeEnabled { return "learn" }
        return "melodic"
    }

    // MARK: - Note Grid Overlay

    var noteGridOverlay: some View {
        GeometryReader { geo in
            let notes = scaleNotes(key: engine.selectedKey, scale: engine.selectedScale, baseOctave: engine.gridBaseOctave, octaveRange: engine.gridOctaveRange)
            let count = notes.count
            // The lanes keep the layout's padding clear (0.15 / 0.20 on every iPhone; 0.10 / 0.16 when the
            // bars are beside the canvas), the same padding the engine maps hands with.
            let topPad = geo.size.height * stage.laneTop
            let bottomPad = geo.size.height * stage.laneBottom
            let usableHeight = geo.size.height - topPad - bottomPad
            let laneHeight = usableHeight / CGFloat(max(1, count))

            // The same aspect-fill correction as the hand skeleton and the engine.
            let projection = StageProjection(
                videoSize: CGSize(width: engine.handTracker.videoWidth, height: engine.handTracker.videoHeight),
                canvasSize: geo.size)
            let visualLane: (Double) -> Int = { pinchY in
                let y = projection.stage(fromCamera: CGPoint(x: 0.5, y: pinchY)).y
                return StageLanes.row(stageY: y, count: count, top: stage.laneTop, bottom: stage.laneBottom)
            }

            let leftVisualLane: Int? = engine.handsState.left.map { visualLane($0.pinchY) }
            let rightVisualLane: Int? = engine.handsState.right.map { visualLane($0.pinchY) }

            VStack(spacing: 0) {
                Spacer().frame(height: topPad)
                ForEach(0..<count, id: \.self) { i in
                    let noteIdx = count - 1 - i
                    let midi = notes[noteIdx]
                    let name = midiNoteName(midi)
                    let leftActive = leftVisualLane == i
                    let rightActive = rightVisualLane == i
                    let isEven = i % 2 == 0
                    let isTouchActive = touchActiveLanes.contains(i)

                    ZStack {
                        // Lane background — split left/right + touch highlight
                        HStack(spacing: 0) {
                            Rectangle()
                                .fill(isTouchActive ? Color.cyan.opacity(0.3)
                                      : leftActive ? Color.green.opacity(engine.gridModeManager.isLeftPinching ? 0.25 : 0.1)
                                      : Color.white.opacity(isEven ? 0.03 : 0.0))
                            Rectangle()
                                .fill(isTouchActive ? Color.cyan.opacity(0.3)
                                      : rightActive ? Color.pink.opacity(engine.gridModeManager.isRightPinching ? 0.25 : 0.1)
                                      : Color.white.opacity(isEven ? 0.03 : 0.0))
                        }

                        // Left label
                        HStack {
                            Text(name)
                                .font(.system(size: ((leftActive || isTouchActive) ? 14 : 11) * stage.scale, weight: (leftActive || isTouchActive) ? .black : .medium, design: .monospaced))
                                .foregroundColor(isTouchActive ? .cyan : leftActive ? .green : .white.opacity(0.5))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(Capsule().fill((leftActive || isTouchActive) ? Color.green.opacity(0.2) : Color.black.opacity(0.3)))
                            Spacer()
                            // Right label
                            Text(name)
                                .font(.system(size: ((rightActive || isTouchActive) ? 14 : 11) * stage.scale, weight: (rightActive || isTouchActive) ? .black : .medium, design: .monospaced))
                                .foregroundColor(isTouchActive ? .cyan : rightActive ? .pink : .white.opacity(0.3))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(Capsule().fill((rightActive || isTouchActive) ? Color.pink.opacity(0.2) : Color.black.opacity(0.2)))
                        }
                        .padding(.horizontal, 8)
                    }
                    .frame(height: laneHeight)
                    .overlay(alignment: .top) {
                        Rectangle()
                            .fill(Color.white.opacity(leftActive || rightActive || isTouchActive ? 0.2 : 0.06))
                            .frame(height: 1)
                    }
                }
                Spacer()
            }

            // Multitouch layer on top for two-finger play
            GridTouchOverlay(
                noteCount: count,
                topPad: topPad,
                bottomPad: bottomPad,
                notes: notes,
                waveform: engine.selectedWaveform,
                onNoteOn: { voice, midi, name in
                    engine.strudelBridge.noteOn(hand: voice, midi: midi, waveform: engine.selectedWaveform, velocity: 0.7)
                    engine.holdJamVoice(voice, pitches: [midi], velocity: 0.7)
                    engine.haptics.noteTrigger()
                    engine.lastGridNote = name
                    let elapsed = engine.startTime.map { Date().timeIntervalSince($0) } ?? 0
                    engine.loopRecorder.recordEvent(.noteOn(midi: midi, waveform: engine.selectedWaveform, velocity: 0.7), currentTime: elapsed)
                },
                onNoteOff: { voice in
                    engine.strudelBridge.noteOff(hand: voice)
                    engine.releaseJamVoice(voice)
                },
                onNoteSlide: { voice, midi, name in
                    engine.strudelBridge.noteSlide(hand: voice, midi: midi)
                    engine.slideJamVoice(voice, pitches: [midi])
                    engine.lastGridNote = name
                    engine.haptics.lightTap()
                },
                onHaptic: { },
                activeLanes: $touchActiveLanes
            )

        }
    }

    // MARK: - Drum Lane Overlay

    var drumZoneOverlay: some View {
        GeometryReader { geo in
            let topPad = geo.size.height * stage.laneTop
            let bottomPad = geo.size.height * stage.laneBottom
            let usableHeight = geo.size.height - topPad - bottomPad
            let laneHeight = usableHeight / CGFloat(drumLanes.count)

        VStack(spacing: 0) {
            Spacer().frame(height: topPad)

            ForEach(Array(drumLanes.enumerated()), id: \.element.id) { idx, lane in
                let leftTouched = activeDrumLanes.contains("L_\(lane.id)")
                let rightTouched = activeDrumLanes.contains("R_\(lane.id)")
                let leftHand = engine.drumLeftLane == idx
                let rightHand = engine.drumRightLane == idx
                let leftPinch = leftHand && engine.drumModeManager.isLeftPinching
                let rightPinch = rightHand && engine.drumModeManager.isRightPinching
                let leftActive = leftTouched || leftPinch
                let rightActive = rightTouched || rightPinch

                HStack(spacing: 0) {
                    // Left hand pad
                    ZStack {
                        Rectangle()
                            .fill(leftActive ? lane.color.opacity(0.35)
                                  : leftHand ? lane.color.opacity(0.1)
                                  : Color.white.opacity(0.03))

                        HStack(spacing: 6) {
                            Text(lane.emoji)
                                .font(.system(size: 20 * stage.scale))
                            Text(lane.name)
                                .font(.system(size: 12 * stage.scale, weight: .black, design: .rounded))
                                .foregroundColor(leftActive ? lane.color : .white.opacity(0.4))
                        }
                    }
                    .contentShape(Rectangle())
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { _ in
                                let key = "L_\(lane.id)"
                                if !activeDrumLanes.contains(key) {
                                    activeDrumLanes.insert(key)
                                    engine.strudelBridge.playHit(lane.hitType)
                                    engine.jamSession.sendEvent(.drumHit(hitType: lane.hitType))
                                    engine.haptics.drumHit()
                                }
                            }
                            .onEnded { _ in
                                activeDrumLanes.remove("L_\(lane.id)")
                            }
                    )

                    // Divider
                    Rectangle()
                        .fill(Color.white.opacity(0.06))
                        .frame(width: 1)

                    // Right hand pad
                    ZStack {
                        Rectangle()
                            .fill(rightActive ? lane.color.opacity(0.35)
                                  : rightHand ? lane.color.opacity(0.1)
                                  : Color.white.opacity(0.0))

                        HStack(spacing: 6) {
                            Text(lane.name)
                                .font(.system(size: 12 * stage.scale, weight: .black, design: .rounded))
                                .foregroundColor(rightActive ? lane.color : .white.opacity(0.4))
                            Text(lane.emoji)
                                .font(.system(size: 20 * stage.scale))
                        }
                    }
                    .contentShape(Rectangle())
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { _ in
                                let key = "R_\(lane.id)"
                                if !activeDrumLanes.contains(key) {
                                    activeDrumLanes.insert(key)
                                    engine.strudelBridge.playHit(lane.hitType)
                                    engine.jamSession.sendEvent(.drumHit(hitType: lane.hitType))
                                    engine.haptics.drumHit()
                                }
                            }
                            .onEnded { _ in
                                activeDrumLanes.remove("R_\(lane.id)")
                            }
                    )
                }
                .frame(height: laneHeight)
                .overlay(alignment: .top) {
                    Rectangle()
                        .fill(Color.white.opacity(leftActive || rightActive ? 0.15 : 0.04))
                        .frame(height: 1)
                }
                .animation(.easeOut(duration: 0.08), value: leftActive)
                .animation(.easeOut(duration: 0.08), value: rightActive)
            }

            Spacer()
        }
        }
    }
}
