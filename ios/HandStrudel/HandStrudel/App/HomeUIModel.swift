import SwiftUI

// Owner: home. docs/ipad-native.md, section 4.5.

/// View state of Music home and the shell. The home workstream adds its properties here, never to
/// `ContentView`, whose stored properties are frozen. `ContentView` holds one as `homeUI`.
@MainActor
final class HomeUIModel: ObservableObject {
    /// The file importer of Open Instrument (Command-O).
    @Published var showInstrumentImporter = false
}
