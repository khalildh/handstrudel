import SwiftUI

// Owner: home. docs/ipad-native.md, section 4.5.

/// View state of Music home and the shell. The home workstream adds its properties here, never to
/// `ContentView`, whose stored properties are frozen. `ContentView` holds one as `homeUI`.
@MainActor
final class HomeUIModel: ObservableObject {
    /// The file importer of Open Instrument (Command-O).
    @Published var showInstrumentImporter = false
    /// The Store opened from the app menu ("Store...") or from the Account settings list.
    @Published var showStore = false

    /// The commands home answers while no session runs (sections 1.8 and 1.9). Pure, so it can be tested.
    /// `sheetOpen`: the root has a sheet, alert or importer up. "Start Session" goes to Music home first, so
    /// it works from every tab, but never from behind a presentation.
    static func enabledCommands(sessionRunning: Bool, starting: Bool, sheetOpen: Bool) -> Set<AppCommand> {
        guard !sessionRunning, !starting else { return [] }
        var commands: Set<AppCommand> = [.openSettings, .openStore, .openInstrumentFile]
        if !sheetOpen { commands.insert(.startSession) }
        return commands
    }
}
