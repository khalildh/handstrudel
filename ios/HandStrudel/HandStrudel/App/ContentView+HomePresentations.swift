import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: home. Music home's sheets and alerts.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    /// Loops and Presets opened from Music home, the sound alert, My instruments and the unlock screen.
    func homePresentations<V: View>(_ content: V) -> some View {
        content
        .sheet(isPresented: $showLoops) {
            LoopShelfView(engine: engine)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showSetups) {
            SoundSetupsView(engine: engine, store: storeManager) { setup in
                showSetups = false
                trySharedSound(setup)
            }
        }
        .alert("HandStrudel", isPresented: Binding(
            get: { soundError != nil }, set: { if !$0 { soundError = nil } }
        )) {
            Button("OK", role: .cancel) {}
        } message: { Text(soundError ?? "") }
        .sheet(isPresented: $showInstruments, onDismiss: { instrumentsNotice = nil }) {
            MyInstrumentsView(notice: instrumentsNotice)
        }
        .sheet(item: $lockedSound, onDismiss: resumeUnlockedSound) { offer in
            proPaywall(storeManager: storeManager, title: offer.title, detail: offer.detail)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
    }

    #if DEBUG
    /// `--uitest-open=<route>` for the screens home owns. Returns false for a route it does not know.
    func homeUITestRoute(_ route: String) -> Bool {
        switch route {
        case "loops": showLoops = true
        case "presets": showSetups = true
        case "instruments": showInstruments = true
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
