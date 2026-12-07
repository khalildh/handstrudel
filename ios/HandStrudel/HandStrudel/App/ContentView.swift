import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

extension String: @retroactive Identifiable {
    public var id: String { self }
}

struct CreatorReviewMilestones: Codable {
    private(set) var completedTakes: [UUID] = []
    private(set) var newTakes = 0
    private(set) var lastRequest: Date?
    private(set) var lastVersion: String?

    mutating func record(_ id: UUID) -> Bool {
        guard !completedTakes.contains(id) else { return false }
        completedTakes = Array((completedTakes + [id]).suffix(100))
        newTakes = min(newTakes + 1, 3)
        return true
    }

    func canRequest(version: String, now: Date) -> Bool {
        newTakes >= 3 && lastVersion != version
            && (lastRequest.map { now.timeIntervalSince($0) >= 90 * 24 * 60 * 60 } ?? true)
    }

    mutating func requested(version: String, now: Date) {
        newTakes = 0
        lastRequest = now
        lastVersion = version
    }
}

// Owner: integrator (frozen after the iPad foundation). What is left here is every stored property, the root
// content, the root presentations, the lifecycle and `body`. Everything else lives in the `ContentView+...`
// files, `AppShell.swift` and `StageSupportTypes.swift`, one owner each: docs/ipad-native.md, section 5.
struct ContentView: View {
    let theme: StudioTheme
    @Environment(\.studioPalette) var palette
    enum Destination: String, CaseIterable {
        case feed = "Feed"
        case music = "Music"
        case account = "Account"

        var icon: String {
            switch self {
            case .feed: return "play.rectangle"
            case .music: return "waveform"
            case .account: return "person"
            }
        }
    }

    @StateObject var engine = EngineController()
    @StateObject var storeManager = StoreManager()
    @StateObject var auth = AuthManager()
    @StateObject var drafts = RecordingDrafts()
    @ObservedObject var remoteConfig = RemoteConfig.shared
    /// Read early, so the holder exists (and a UI-test fake is seeded) before any editor opens.
    @ObservedObject var aiSongs = AISongCenter.shared
    @State var recorderEvents = RecorderEvents()
    @Environment(\.scenePhase) var scenePhase
    @Environment(\.requestReview) var requestReview
    @AppStorage("creatorReviewMilestones") var reviewData = Data()
    @State var reviewReadyThisSession = false
    @State var destination: Destination = .music
    @State var feedHasVideo = false
    @State var feedFullscreen = false
    @State var startingSession = false
    @State var showDrafts = false
    @State var showLoops = false
    @State var showSetups = false
    @State var soundError: String?
    /// A post whose notes to teach once the session opened with its sound is running.
    @State var pendingLearn: LearnToPlayRequest?
    /// "Reply with a take": the post the session's takes will answer, once its sound is running.
    @State var pendingReply: ReplyTarget?
    @State var replyTarget: ReplyTarget?
    /// A post opened from a "Challenge a friend" link, shown with the reply recorder ready.
    @State var linkedChallenge: Video?
    @State var learnLoad: Task<Void, Never>?
    /// A post's instrument to play once the session opened for it is running.
    @State var pendingInstrument: PlayInstrumentRequest?
    @State var showInstruments = false
    @State var instrumentsNotice: String?
    /// A posted Pro sound the viewer tapped without Pro; shows the unlock screen.
    @State var lockedSound: LockedSoundOffer?
    @State var lastLockedSound: LockedSoundOffer?
    @State var sharedSoundLoad: Task<Void, Never>?
    @State var linkedComments: Video?
    @State var linkedPerformance: Video?
    @State var draftPostToOpen: UUID?
    @State var backing: BackingTrack?
    @State var backingLoad: Task<Void, Never>?
    @State var backingAutoplayPending = false
    @State var backingPlaying = false
    @State var showBackingMixer = false
    @AppStorage("playAlongBackingVolume") var backingVolume = BackingTrackVolume.defaultValue
    @State var reviewingDraft: RecordingDraft?
    @State var draftPostNotice: String?
    @State var retakeRequested = false
    @AppStorage("hasSeenOnboarding") var hasSeenOnboarding = false
    @AppStorage("studioPlayInput") var preferredInput: StudioPlayInput = .air
    @State var showSheet = false
    @State var showMakeInstrument = false
    @State var isRecording = false
    @State var recordingUsesMicrophone = false
    @State var recorderBusy = false
    @State var captureTask: Task<Void, Never>?
    @State var activeDraft: RecordingDraft?
    @State var activeAudioLoop: CapturedLoopFile?
    @State var loopCaptureTask: Task<Void, Never>?
    @State var recordingError: String?
    @State var recordCountdown = 0
    @State var countInClick: AVAudioPlayer?
    @State var countingBeats = false
    @AppStorage("hideSkeletonWhenRecording") var hideSkeletonWhenRecording = true
    @AppStorage("recordPerformanceMicrophone") var recordPerformanceMicrophone = false
    @AppStorage("recordAtHalfSpeed") var recordAtHalfSpeed = false
    @State var filterName: String = ""
    @State var showFilterName = false
    @State var jamInvitation: JamInvitation?
    @State var jamError: String?
    @State var showLearnPicker = false
    @State var watermarkView: UIView?
    @State var showRandomizedToast = false
    /// In melodic mode, tapping the screen toggles the floating chrome (top
    /// bar, code pill, note badge, beat ring) off so the camera + Weave
    /// reads clean. Tap again to bring it back. Other modes always show
    /// their chrome since the controls are essential.
    @State var chromeVisible = true
    /// Touch-driven highlights for Split mode (UIKit multitouch overlay).
    @State var splitTouchChordZones: Set<ChordSubzone> = []
    @State var splitTouchMelodyNotes: Set<MelodySubzone> = []
    /// Stack of currently-held chord touches (parent voice ID + chord data).
    /// The last entry is the "live" touch chord — it overrides the camera so
    /// the melody snap follows whatever the player is touching.
    @State var splitTouchChordStack: [SplitTouchChord] = []

    // Stored properties that used to be declared next to the code that uses them. An extension cannot hold
    // a stored property, so they live here now that the code is in the `ContentView+...` files.

    /// Sustained voice IDs spawned per touch zone, so we can `noteOff` exactly
    /// what we started when the touch lifts or moves to a new zone. Each entry
    /// is the list of underlying voice strings (one per chord note for chord
    /// touches; one entry for melody touches).
    @State var splitVoiceSubvoices: [String: (native: Bool, voices: [String])] = [:]

    @State var touchedLane: Int? = nil  // legacy, kept for compat
    @State var touchActiveLanes: Set<Int> = []

    @State var activeDrumLanes = Set<String>()

    struct DrumLane: Identifiable {
        let id: String
        let name: String
        let hitType: String
        let emoji: String
        let color: Color
    }

    let drumLanes: [DrumLane] = [
        DrumLane(id: "crash", name: "CRASH", hitType: "crash", emoji: "💥", color: .yellow),
        DrumLane(id: "hihat", name: "HI-HAT", hitType: "hihat", emoji: "🔔", color: .cyan),
        DrumLane(id: "snare", name: "SNARE", hitType: "snare", emoji: "🥁", color: .orange),
        DrumLane(id: "ride", name: "RIDE", hitType: "ride", emoji: "🛎️", color: .pink),
        DrumLane(id: "tom", name: "TOM", hitType: "tom", emoji: "🪘", color: .purple),
        DrumLane(id: "kick", name: "KICK", hitType: "kick", emoji: "🦶", color: .red),
    ]

    @State var showLoopSaved = false
    @State var loopMessage = ""

    // Added for iPad (docs/ipad-native.md, section 4.5). New state does not go here: it goes into
    // `StageUIModel` or `HomeUIModel`.
    @Environment(\.layoutContext) var layout
    @StateObject var stageUI = StageUIModel()
    @StateObject var homeUI = HomeUIModel()

    // Song mode removed

    /// The feed tab, unless remote config has switched it off (`feed.enabled`).
    var feedAvailable: Bool { SocialConfig.isConfigured && remoteConfig.feedEnabled }

    var canShowReview: Bool {
        reviewReadyThisSession && scenePhase == .active && destination == .music
            && !engine.isRunning && !startingSession && !showDrafts && !showLoops && !showSetups && reviewingDraft == nil
            && linkedComments == nil && linkedPerformance == nil && linkedChallenge == nil && draftPostToOpen == nil && soundError == nil && recordingError == nil
            && jamInvitation == nil && jamError == nil
    }

    // The root view is built in stages: one modifier chain this long is more than the Swift
    // compiler can type-check in reasonable time.
    //
    // One view tree for every layout mode. A change of mode only alters padding and which navigation
    // chrome is drawn, so resizing a window never rebuilds the feed, a destination or the stage.
    var rootContent: some View {
        ZStack {
            (engine.isRunning || feedFullscreen ? Color.black : palette.background).ignoresSafeArea()

            if feedAvailable {
                FeedView(auth: auth, isActive: destination == .feed && !engine.isRunning, isFullscreen: $feedFullscreen,
                         onMakeMusic: { destination = .music }, onTrySound: trySharedSound,
                         onPlayAlong: prepareBacking, onVideoAvailabilityChanged: { feedHasVideo = $0 },
                         // The feed draws the bottom bar only in compact. In regular width the rail replaces it.
                         navigation: { overVideo in Group { if layout.isCompact { destinationTabs(overVideo: overVideo) } } })
                    .padding(.leading, navRailInset)
                    .opacity(destination == .feed && !engine.isRunning ? 1 : 0)
                    .allowsHitTesting(destination == .feed && !engine.isRunning)
                    .accessibilityHidden(destination != .feed || engine.isRunning)
            }

            if !engine.isRunning && (destination != .feed || !feedAvailable) {
                destinations
                    .padding(.leading, navRailInset)
            }

            if showsNavRail {
                NavRail(selection: $destination, disabled: startingSession)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            }

            if engine.isRunning {
                performanceView
                    .overlay {
                        if !hasSeenOnboarding && engine.scaleChordMelodyModeEnabled {
                            let notes = scaleNotesOneOctave(key: engine.selectedKey, scale: engine.selectedScale)
                            let midi = notes.isEmpty ? 60 : notes[notes.count / 2]
                            framedToStageCanvas(
                                OnboardingView(hasSeenOnboarding: $hasSeenOnboarding,
                                               noteName: pitchClassName(midi), melodyLaneCount: notes.count,
                                               swapHands: engine.wheelSwapHands,
                                               cameraEnabled: engine.playInput == .air, tracker: engine.handTracker) {
                                    playFirstNote(midi)
                                })
                                .transition(.opacity)
                        }
                    }
            }

            // Hidden WebView for audio (must be in view hierarchy)
            WebViewContainer(webView: engine.strudelBridge.view)
                .frame(width: 1, height: 1)
                .opacity(0.01)
                .allowsHitTesting(false)
        }
        .overlay(alignment: .top) { draftNoticeOverlay }
        .task(id: draftPostNotice) {
            guard draftPostNotice != nil else { return }
            do { try await Task.sleep(for: .seconds(4)) } catch { return }
            if !Task.isCancelled { draftPostNotice = nil }
        }
        .onChange(of: auth.userId) { _ in draftPostNotice = nil }
        .onAppear {
            if scenePhase == .active { AppAnalytics.shared.recordActiveDay() }
            recorderEvents.onInterruption = { error in
                if let activeAudioLoop {
                    if engine.isLoopRecording { resolveAudioLoop(activeAudioLoop, interruption: error) }
                    else { activeAudioLoop.fail(error) }
                    return
                }
                guard isRecording, !recorderBusy, let draft = activeDraft else { return }
                finishRecordingUI()
                if (try? completeLiveRecording(draft)) != nil {
                    recordingError = "Recording interrupted. Check Private drafts for the saved take."
                } else {
                    drafts.discardUnfinished(draft)
                    recordingError = "Recording stopped before the take could be saved. \(error.localizedDescription)"
                }
            }
            RPScreenRecorder.shared().delegate = recorderEvents
            if ProcessInfo.processInfo.arguments.contains("--reset-onboarding") {
                hasSeenOnboarding = false
            }
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--reset-studio-input") { preferredInput = .air }
            startDemoIfRequested()
            engine.importLoopFixtureIfRequested()
            // Open a sample take in the simulator, which cannot record with ReplayKit.
            if !ProcessInfo.processInfo.arguments.contains("--uitest-draft-after-start"),
               !ProcessInfo.processInfo.arguments.contains("--uitest-no-auto-review"),
               let path = ProcessInfo.processInfo.environment["HANDSTRUDEL_TEST_CLIP"] {
                DispatchQueue.main.async { openSampleDraft(at: URL(fileURLWithPath: path)) }
            } else if AISongUITestScenario.current?.opensSampleTake == true {
                // AI song UI tests: a short AAC take the app writes itself (docs/ai-songs.md 11.2).
                DispatchQueue.main.async {
                    do {
                        openSampleDraft(at: try AISongUITestScenario.makeSampleTake())
                    } catch {
                        recordingError = error.localizedDescription
                    }
                }
            }
            runUITestHooks()
            #endif
            // Only resume what the AI song screens paused themselves.
            var pausedForAISong = false
            AISongCenter.shared.pauseInstrument = { [engine] in
                guard engine.isRunning, !engine.isPaused else { return }
                engine.pause()
                pausedForAISong = true
            }
            AISongCenter.shared.resumeInstrument = { [engine] in
                guard pausedForAISong else { return }
                pausedForAISong = false
                if engine.isRunning && engine.isPaused { engine.resume() }
            }
        }
    }

    /// Every sheet, alert and link handler of the root, grouped by the workstream that owns it.
    var rootPresentations: some View {
        socialPresentations(homePresentations(stagePresentations(rootContent)))
    }

    var rootLifecycle: some View {
        rootPresentations
        .task { await engine.jamSession.listenForSessions() }
        .task(id: canShowReview) {
            guard canShowReview else { return }
            do { try await Task.sleep(for: .seconds(2)) } catch { return }
            guard canShowReview, !Task.isCancelled else { return }
            let now = Date()
            let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
            var milestones = (try? JSONDecoder().decode(CreatorReviewMilestones.self, from: reviewData)) ?? .init()
            guard milestones.canRequest(version: version, now: now) else { return }
            milestones.requested(version: version, now: now)
            reviewData = (try? JSONEncoder().encode(milestones)) ?? reviewData
            reviewReadyThisSession = false
            requestReview()
        }
        .onReceive(engine.jamSession.$isActive.removeDuplicates()) { active in
            guard active else { return }
            // A jam during a take makes it ineligible for AI songs (docs/ai-songs.md 2.4). Not only
            // once capture runs: the take exists from startRecording on, while ReplayKit may
            // still be waiting for the screen-recording permission.
            if let take = AISongEligibility.markedForJam(activeDraft) {
                activeDraft = take
                try? drafts.recordCaptureContext(take)
            }
            if activeDraft?.recordedAtHalfSpeed == true { stopRecording() }
            jamInvitation = nil
            if !isRecording { restoreInstrumentAudio() }
            if !engine.isRunning { startSession() }
        }
        .onReceive(engine.jamSession.$errorMessage.compactMap { $0 }) { message in
            jamError = message
            engine.jamSession.errorMessage = nil
        }
        .statusBarHidden(engine.isRunning || feedFullscreen)
        .preferredColorScheme(destination == .feed && feedHasVideo && !engine.isRunning ? .dark : theme.colorScheme)
        .onChange(of: engine.isRunning) { running in
            if running {
                ListenPresence.shared.close()
                startingSession = false
                replyTarget = pendingReply
                pendingReply = nil
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("--uitest-draft-after-start"),
                   let path = ProcessInfo.processInfo.environment["HANDSTRUDEL_TEST_CLIP"] {
                    openSampleDraft(at: URL(fileURLWithPath: path))
                }
                #endif
                if backingAutoplayPending, let backing {
                    backingAutoplayPending = false
                    if scenePhase == .active { playBacking(backing) }
                }
                if let learn = pendingLearn {
                    pendingLearn = nil
                    beginLearnToPlay(learn)
                }
                if let instrument = pendingInstrument {
                    pendingInstrument = nil
                    playInstrument(instrument)
                }
            } else {
                replyTarget = nil
                learnLoad?.cancel()
                cancelCountdown()
                backingLoad?.cancel()
                stopBacking()
            }
        }
        .onChange(of: backingVolume) { volume in
            backing?.player.volume = Float(BackingTrackVolume.clamped(volume))
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { AppAnalytics.shared.recordActiveDay() }
            engine.setLearnSceneActive(phase == .active)
            if phase == .background {
                backingLoad?.cancel()
                backingAutoplayPending = false
                backing?.player.pause()
                backingPlaying = false
                if isRecording { stopRecording() }
                else if engine.isLoopRecording, activeAudioLoop != nil { finishAudioLoop() }
                else if !recorderBusy { cancelCountdown() }
            }
            if phase == .active, engine.isRunning, engine.handTracker.cameraIssue != nil {
                engine.startCameraIfRequested()
            }
        }
        .onChange(of: engine.status) { status in
            if status.hasPrefix("error:") { startingSession = false; stopBacking() }
        }
        .onChange(of: destination) { tab in
            if tab != .feed { feedFullscreen = false }
        }
    }

    /// The parts of the root that exist for iPad: the stage geometry of the current window, the menu and
    /// keyboard commands of the shell, and the system overlays.
    var rootShell: some View {
        shellCommands(rootLifecycle)
        .onAppear { applyStageLayout(stageLayoutForWindow) }
        .onChange(of: stageLayoutForWindow) { applyStageLayout($0) }
        .persistentSystemOverlays(systemOverlays)
    }

    /// The stage covers the whole window, so its container is the window.
    var stageLayoutForWindow: StageLayout {
        StageLayout.make(container: layout.size, safeArea: layout.safeArea, mode: layout.mode, panelOpen: stageUI.panelOpen)
    }

    func applyStageLayout(_ new: StageLayout) {
        stageUI.layout = new
        engine.updateStageLayout(new)
    }

    /// On iPhone the home indicator and the other system overlays stay hidden everywhere, as they always
    /// have. Elsewhere they are hidden only on the stage and in the feed's theater mode, so the home
    /// indicator and the iPadOS window controls behave normally on the three tabs. This is one of the two
    /// allowed idiom checks (section 1.2); it changes no layout.
    var systemOverlays: Visibility {
        if UIDevice.current.userInterfaceIdiom == .phone { return .hidden }
        return engine.isRunning || feedFullscreen ? .hidden : .automatic
    }

    /// The first-note coach is laid out in the stage canvas. Where the canvas is the whole stage, which is
    /// every iPhone, nothing is framed and it sits exactly where it always has.
    func framedToStageCanvas<V: View>(_ view: V) -> some View {
        let stage = stageUI.layout
        let whole = stage.canvas == CGRect(origin: .zero, size: stage.container)
        // The overlay is centred in the safe area; the canvas is in window coordinates.
        let safe = layout.safeArea
        let centre = CGPoint(x: safe.leading + (layout.size.width - safe.leading - safe.trailing) / 2,
                             y: safe.top + (layout.size.height - safe.top - safe.bottom) / 2)
        return view
            .frame(width: whole ? nil : stage.canvas.width, height: whole ? nil : stage.canvas.height)
            .offset(x: whole ? 0 : stage.canvas.midX - centre.x, y: whole ? 0 : stage.canvas.midY - centre.y)
    }

    var body: some View {
        rootShell
        .onReceive(NotificationCenter.default.publisher(for: .siriStartPreset)) { notification in
            guard !engine.isRunning, let presetId = notification.object as? String else { return }
            if let preset = PRESETS.first(where: { $0.id == presetId }) {
                limitScaleToEntitlement()
                engine.start(config: preset.mapping, advanced: false, input: preferredInput)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .siriStartMode)) { notification in
            guard let mode = notification.object as? String else { return }
            if !engine.isRunning {
                // Start with default preset first
                limitScaleToEntitlement()
                engine.start(config: DEFAULT_MAPPING, advanced: false, input: preferredInput)
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
                switch mode {
                case "grid": engine.switchMode(grid: true, drums: false, learn: false)
                case "drums": engine.switchMode(grid: false, drums: true, learn: false)
                default: break
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .toggleLoopRecording)) { _ in
            guard engine.isRunning else { return }
            toggleAudioLoop()
        }
        .onReceive(NotificationCenter.default.publisher(for: .playPostInstrument)) { notification in
            guard let request = notification.object as? PlayInstrumentRequest else { return }
            openInstrument(request)
        }
        .task(id: auth.userId) {
            MyInstrumentsStore.shared.setAccount(auth.userId)
            #if DEBUG
            if let path = ProcessInfo.processInfo.environment["HANDSTRUDEL_TEST_OPEN_FILE"] {
                openSocialLink(URL(fileURLWithPath: path))
            }
            #endif
            await MyInstrumentsStore.shared.sync()
        }
        .onReceive(NotificationCenter.default.publisher(for: .learnToPlayPost)) { notification in
            guard let request = notification.object as? LearnToPlayRequest else { return }
            pendingLearn = request
        }
        .onReceive(NotificationCenter.default.publisher(for: .replyWithTake)) { notification in
            guard let request = notification.object as? ReplyTakeRequest else { return }
            pendingReply = request.target
        }
        .environment(\.isSoundLocked) { setup in setup.isLocked(unlocked: storeManager.isUnlocked) }
        .task(id: auth.userId) {
            guard SocialConfig.isConfigured else { return }
            if auth.userId == nil { DailySoundStore.shared.clear() }
            await DailySoundStore.shared.refresh(viewer: auth.userId, maxAge: 30)
        }
        .onReceive(DailySoundStore.shared.$themeLoan) { loan in
            storeManager.streakThemeLoan = loan
            if !storeManager.isUnlocked(theme: engine.selectedHandTheme) { engine.selectedHandTheme = HAND_THEMES[0] }
        }
        .remoteUpdates(showsBanner: !engine.isRunning)
    }
}
