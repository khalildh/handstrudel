import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. The sheets and alerts of the stage, the drafts list and the review screen.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    /// Drafts, review, the recording and SharePlay alerts, and Loops and Presets opened from the stage.
    func stagePresentations<V: View>(_ content: V) -> some View {
        content
        .sheet(isPresented: $showDrafts, onDismiss: openDraftPostAfterDismissal) {
            RecordingDraftsView(store: drafts, auth: auth, openedDraft: nil, onRetake: nil,
                                onSuccessfulTake: recordReviewMilestone, onViewPost: viewDraftPost,
                                onReturnToMusic: returnToMusicAfterPosting, onPostUpdate: showDraftPostUpdate)
        }
        .sheet(item: $reviewingDraft, onDismiss: {
            if engine.isRunning { engine.resume() }
            if retakeRequested {
                retakeRequested = false
                startRecordingCountdown()
            }
            openDraftPostAfterDismissal()
        }) { draft in
            RecordingDraftsView(store: drafts, auth: auth, openedDraft: draft, onRetake: engine.isRunning ? {
                retakeRequested = true
                reviewingDraft = nil
            } : nil, onSuccessfulTake: recordReviewMilestone, onViewPost: viewDraftPost,
                onReturnToMusic: returnToMusicAfterPosting, onPostUpdate: showDraftPostUpdate)
                // Regular width: a page sheet, tall enough for the portrait take beside its controls (3.2).
                .regularSheetSizing(.page, when: layout.isRegular)
                .onAppear { engine.pause() }
        }
        .alert("Recording", isPresented: Binding(
            get: { recordingError != nil }, set: { if !$0 { recordingError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: { Text(recordingError ?? "") }
        .sheet(item: $jamInvitation) { invitation in
            invitation
        }
        .alert("SharePlay", isPresented: Binding(
            get: { jamError != nil }, set: { if !$0 { jamError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(jamError ?? "")
        }
        // Loops and Presets opened from the stage have their own flags, so no presentation has two owners.
        // Music home's are in `homePresentations`. Compact: sheets, as before. Regular: popovers anchored to
        // the button that opened them (bar or rail), with the stage left playing (section 2.6).
        // `arrowEdge` is the edge of the popover that carries the arrow, so it names the side that faces the
        // button: Presets (leading rail, top bar) opens to the right of the rail or below the bar; Loops
        // (trailing rail, bottom bar) opens to the left of the rail or above the bar.
        .anchoredPresentation(to: StageAnchor.loops) { anchor in
            anchor.adaptivePopover(isPresented: $stageUI.showLoops, size: LayoutMetrics.pickerPopover,
                                   arrowEdge: stage.chrome == .rails ? .trailing : .bottom) {
                LoopShelfView(engine: engine)
                    .presentationDetents([.large])
                    .presentationDragIndicator(.visible)
                    // Regular width: the raised surface, so the popover stands out from the dark stage.
                    .pickerPopoverSurface(palette, when: layout.isRegular)
            }
        }
        .anchoredPresentation(to: StageAnchor.presets) { anchor in
            anchor.adaptivePopover(isPresented: $stageUI.showPresets, size: LayoutMetrics.pickerPopover,
                                   arrowEdge: stage.chrome == .rails ? .leading : .top) {
                SoundSetupsView(engine: engine, store: storeManager) { setup in
                    stageUI.showPresets = false
                    engine.applySoundSetup(setup, store: storeManager)
                }
                .pickerPopoverSurface(palette, when: layout.isRegular)
                .onAppear {
                    guard !layout.isRegular else { return }
                    stageUI.presetsPausedEngine = true
                    engine.pause()
                    backing?.player.pause()
                    backingPlaying = false
                }
                .onDisappear {
                    guard stageUI.presetsPausedEngine else { return }
                    stageUI.presetsPausedEngine = false
                    if engine.isRunning { engine.resume() }
                }
            }
        }
        .onChange(of: engine.isRunning) { running in
            guard !running else { return }
            stageUI.showLoops = false
            stageUI.showPresets = false
            stageUI.panelOpen = false
        }
    }

    func viewDraftPost(_ id: UUID) {
        draftPostToOpen = id
        if reviewingDraft != nil { reviewingDraft = nil }
        else { showDrafts = false }
    }

    func returnToMusicAfterPosting() {
        destination = .music
        reviewingDraft = nil
        showDrafts = false
    }

    func showDraftPostUpdate(_ update: DraftPostUpdate) {
        switch update {
        case .checking: draftPostNotice = "Video submitted for checking."
        case .posted: draftPostNotice = "Video posted."; InviteManager.shared.postPublished()
        case .failed(let detail): draftPostNotice = detail
        }
    }

    func openDraftPostAfterDismissal() {
        guard let id = draftPostToOpen else { return }
        draftPostToOpen = nil
        openPerformance(.watch(id))
    }

    #if DEBUG
    /// `--uitest-open=<route>` for the screens stage owns. Returns false for a route it does not know.
    func stageUITestRoute(_ route: String) -> Bool {
        switch route {
        case "drafts": showDrafts = true
        case "stage-presets": stageUI.showPresets = true
        case "stage-loops": stageUI.showLoops = true
        case "learn-picker": showLearnPicker = true
        case "stage-settings": openStageSettings()
        case "review":
            guard let path = ProcessInfo.processInfo.environment["HANDSTRUDEL_TEST_CLIP"] else { return false }
            openSampleDraft(at: URL(fileURLWithPath: path))
        default: return false
        }
        return true
    }
    #endif
}
