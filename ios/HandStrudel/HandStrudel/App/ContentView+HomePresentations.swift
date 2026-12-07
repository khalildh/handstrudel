import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation
import UniformTypeIdentifiers

// Owner: home. Music home's sheets and alerts, the Store, Open Instrument and instrument files dropped on the
// window, and the menu commands home answers. Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    /// Loops and Presets opened from Music home, the sound alert, My instruments and the unlock screen.
    /// In regular width each is a form sheet; in compact each is exactly today's sheet.
    func homePresentations<V: View>(_ content: V) -> some View {
        homeCommands(homeFiles(content
        .sheet(isPresented: $showLoops) {
            LoopShelfView(engine: engine)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .regularSheetSizing(when: layout.isRegular)
        }
        .sheet(isPresented: $showSetups) {
            SoundSetupsView(engine: engine, store: storeManager) { setup in
                showSetups = false
                trySharedSound(setup)
            }
            .regularSheetSizing(when: layout.isRegular)
        }
        .alert("HandStrudel", isPresented: Binding(
            get: { soundError != nil }, set: { if !$0 { soundError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: { Text(soundError ?? "") }
        .sheet(isPresented: $showInstruments, onDismiss: { instrumentsNotice = nil }) {
            MyInstrumentsView(notice: instrumentsNotice)
                .regularSheetSizing(when: layout.isRegular)
        }
        .sheet(item: $lockedSound, onDismiss: resumeUnlockedSound) { offer in
            proPaywall(storeManager: storeManager, title: offer.title, detail: offer.detail)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                // Regular width: a page sheet, so the plan cards and their buttons fit without scrolling.
                .regularSheetSizing(.page, when: layout.isRegular)
        }
        // "Store..." in the app menu, and the Store row of the Account settings list in regular width.
        .sheet(isPresented: $homeUI.showStore) {
            StoreView(storeManager: storeManager)
                .regularSheetSizing(.page, when: layout.isRegular)
        }))
    }

    /// Open Instrument (Command-O) and instrument files dropped anywhere on the window. Both end in
    /// `openInstrumentFile`, which adds the file to My instruments and shows it.
    private func homeFiles<V: View>(_ content: V) -> some View {
        content
            .fileImporter(isPresented: $homeUI.showInstrumentImporter,
                          allowedContentTypes: [InstrumentDocument.fileType]) { result in
                switch result {
                case .success(let url): openInstrumentFile(url)
                case .failure(let error): soundError = error.localizedDescription
                }
            }
            .onDrop(of: [InstrumentDocument.fileType], isTargeted: nil) { providers in
                acceptDroppedInstrument(providers)
            }
    }

    /// A take or its countdown is never interrupted by a drop: the drop is refused.
    private func acceptDroppedInstrument(_ providers: [NSItemProvider]) -> Bool {
        guard !isRecording, recordCountdown == 0, !recorderBusy,
              let provider = providers.first(where: {
                  $0.hasItemConformingToTypeIdentifier(InstrumentDocument.fileType.identifier)
              }) else { return false }
        _ = provider.loadFileRepresentation(forTypeIdentifier: InstrumentDocument.fileType.identifier) { url, _ in
            // The file is only lent for the length of this callback: keep a copy to read on the main actor.
            guard let url, let copy = Self.copyDroppedFile(url) else { return }
            DispatchQueue.main.async {
                openInstrumentFile(copy)
                try? FileManager.default.removeItem(at: copy.deletingLastPathComponent())
            }
        }
        return true
    }

    private nonisolated static func copyDroppedFile(_ url: URL) -> URL? {
        let folder = FileManager.default.temporaryDirectory.appending(path: "dropped-\(UUID().uuidString)",
                                                                     directoryHint: .isDirectory)
        let name = url.pathExtension.lowercased() == InstrumentDocument.fileExtension
            ? url.lastPathComponent : "Instrument.\(InstrumentDocument.fileExtension)"
        let copy = folder.appending(path: name)
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try FileManager.default.copyItem(at: url, to: copy)
            return copy
        } catch {
            return nil
        }
    }

    /// The menu items home answers (sections 1.8 and 1.9): Settings (the Account tab while no session
    /// runs; the stage answers it during a session), Store, Open Instrument and Start Session.
    private func homeCommands<V: View>(_ content: V) -> some View {
        content
            .onAppCommand(.openSettings) {
                guard !engine.isRunning else { return }
                destination = .account
            }
            .onAppCommand(.openStore) {
                guard !engine.isRunning, !homePresentationOpen else { return }
                homeUI.showStore = true
            }
            .onAppCommand(.openInstrumentFile) {
                guard !engine.isRunning, !homePresentationOpen else { return }
                homeUI.showInstrumentImporter = true
            }
            .onAppCommand(.startSession) {
                guard !engine.isRunning, !startingSession, !homePresentationOpen else { return }
                destination = .music
                startSession()
            }
            .onAppear { updateHomeCommands() }
            .onChange(of: engine.isRunning) { _ in updateHomeCommands() }
            .onChange(of: startingSession) { _ in updateHomeCommands() }
            .onChange(of: rootSheetOpen) { _ in updateHomeCommands() }
            .onChange(of: homeUI.musicHomePresenting) { _ in updateHomeCommands() }
    }

    /// A presentation of the root or of Music home itself is up. The Store and the importer are presented
    /// by the root, which shows one presentation at a time, so their commands wait for it to close.
    var homePresentationOpen: Bool {
        rootSheetOpen || homeUI.musicHomePresenting
    }

    func updateHomeCommands() {
        AppCommandRouter.shared.setEnabled(
            HomeUIModel.enabledCommands(sessionRunning: engine.isRunning, starting: startingSession,
                                        sheetOpen: homePresentationOpen),
            for: .home)
    }

    #if DEBUG
    /// `--uitest-open=<route>` for the screens home owns. Returns false for a route it does not know.
    func homeUITestRoute(_ route: String) -> Bool {
        switch route {
        case "loops": showLoops = true
        case "presets": showSetups = true
        case "instruments": showInstruments = true
        case "store": homeUI.showStore = true
        default: return false
        }
        return true
    }
    #endif
}

/// The Pro sound a viewer wanted to play, for the unlock screen's headline.
struct LockedSoundOffer: Identifiable {
    let id = UUID()
    let setup: SoundSetup

    var title: String { setup.instrumentName.map { "Unlock \($0)" } ?? "Unlock this sound" }
    var detail: String {
        "\(setup.presetDetails). This sound uses Pro: unlock every instrument, scale, and chord progression."
    }
}
