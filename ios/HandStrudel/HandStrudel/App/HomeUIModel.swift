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
    /// Music home has a sheet or popover of its own up (sound setup, appearance, a picker). Reported by
    /// `StartOverlayView`, so the menu commands that present from the root wait until it closes.
    @Published var musicHomePresenting = false

    /// The commands home answers while no session runs (sections 1.8 and 1.9). Pure, so it can be tested.
    /// `sheetOpen`: the root or Music home has a sheet, popover, alert or importer up. Store, Open Instrument
    /// and Start Session present from the root, where SwiftUI shows one presentation at a time, so they wait
    /// until it closes; "Start Session" goes to Music home first, so it works from every tab.
    static func enabledCommands(sessionRunning: Bool, starting: Bool, sheetOpen: Bool) -> Set<AppCommand> {
        guard !sessionRunning, !starting else { return [] }
        var commands: Set<AppCommand> = [.openSettings]
        if !sheetOpen { commands.formUnion([.openStore, .openInstrumentFile, .startSession]) }
        return commands
    }

    /// Something the shell shows covers Music home: another tab, a session, a session starting, or a
    /// presentation of the root.
    static func shellCoversHome(onMusic: Bool, sessionRunning: Bool, starting: Bool, sheetOpen: Bool) -> Bool {
        !onMusic || sessionRunning || starting || sheetOpen
    }

    /// Return and the arrow keys act on Music home (section 1.8): nothing of the shell covers it, no session
    /// is starting, and Music home has none of its own sheets or popovers up.
    static func homeKeysActive(shellCovers: Bool, starting: Bool, homePresentationOpen: Bool) -> Bool {
        !shellCovers && !starting && !homePresentationOpen
    }
}
