import SwiftUI

/// Wires the AI song holder into the app root: account changes, refresh triggers, the library
/// sheet and the link alert (docs/ai-songs.md 2.2, 2.3, 2.12, 2.16). Renders nothing extra when
/// the feature is off.
private struct AISongsModifier: ViewModifier {
    @ObservedObject var auth: AuthManager
    let storeManager: StoreManager
    let drafts: RecordingDrafts
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.scenePhase) private var scenePhase

    private var ready: Bool { auth.isSignedIn && auth.profile != nil && !auth.needsProfileSetup }

    func body(content: Content) -> some View {
        content
            .onAppear {
                center.auth = auth
                center.storeManager = storeManager
                center.drafts = drafts
            }
            .task(id: "\(auth.userId?.uuidString ?? "-")|\(ready)") {
                center.auth = auth
                center.storeManager = storeManager
                center.drafts = drafts
                center.accountChanged(auth.userId, ready: ready)
                center.refreshSoon()
            }
            .onChange(of: scenePhase) { phase in
                center.scenePhaseChanged(active: phase == .active)
            }
            .sheet(isPresented: $center.libraryPresented, onDismiss: {
                center.resumeInstrument()
                restoreInstrumentAudio()
            }) {
                AISongLibraryView()
            }
            .alert("AI songs", isPresented: Binding(get: { center.linkAlert != nil },
                                                    set: { if !$0 { center.linkAlert = nil } })) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(center.linkAlert ?? "")
            }
    }
}

extension View {
    func aiSongs(auth: AuthManager, storeManager: StoreManager, drafts: RecordingDrafts) -> some View {
        modifier(AISongsModifier(auth: auth, storeManager: storeManager, drafts: drafts))
    }
}
