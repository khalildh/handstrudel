import Combine
import SwiftUI

// Owner: home (written by the foundation). The types and signatures are fixed by docs/ipad-native.md,
// section 4.5; home owns the menus, their enablement and the shortcut list (sections 1.8 and 1.9).

/// Everything a menu item or a Command-key shortcut can ask for.
enum AppCommand: String, CaseIterable {
    case showFeed, showMusic, showAccount, openSettings, openStore, openInstrumentFile
    case startSession, recordTake, recordLoop, toggleHalfSpeed, showLoops, showPresets, makeInstrument
    case nextFilter, previousFilter, randomizeSound, endSession
    case feedNext, feedPrevious, feedPlayPause, feedSearch, feedRefresh, feedShare, feedTheater
    case escape
}

/// Carries commands from the menus to the screen that handles them. Each owner says which of its commands are
/// possible right now; a command nobody has enabled is disabled in the menu and dropped by `send`.
@MainActor
final class AppCommandRouter: ObservableObject {
    enum Owner: Hashable { case shell, home, stage, feed }

    static let shared = AppCommandRouter()

    let events = PassthroughSubject<AppCommand, Never>()
    @Published private(set) var enabled: Set<AppCommand> = []

    private var enabledByOwner: [Owner: Set<AppCommand>] = [:]

    init() {}

    /// Dropped when the command is not enabled.
    func send(_ command: AppCommand) {
        guard enabled.contains(command) else { return }
        events.send(command)
    }

    /// Replaces that owner's set. The other owners' sets are untouched.
    func setEnabled(_ commands: Set<AppCommand>, for owner: Owner) {
        guard enabledByOwner[owner] != commands else { return }
        enabledByOwner[owner] = commands
        let all = enabledByOwner.values.reduce(into: Set<AppCommand>()) { $0.formUnion($1) }
        if all != enabled { enabled = all }
    }
}

extension View {
    /// Runs `perform` each time the router sends `command`.
    @MainActor
    func onAppCommand(_ command: AppCommand, perform: @escaping () -> Void) -> some View {
        onReceive(AppCommandRouter.shared.events.filter { $0 == command }) { _ in perform() }
    }
}

/// The menu bar on iPadOS 26 and on a Mac; the Command-key shortcut list on earlier iPadOS.
struct AppCommands: Commands {
    private let router: AppCommandRouter

    init(router: AppCommandRouter) {
        self.router = router
    }

    var body: some Commands {
        CommandGroup(replacing: .appSettings) {
            item("Settings...", .openSettings).keyboardShortcut(",", modifiers: .command)
            item("Store...", .openStore)
        }
        CommandGroup(replacing: .newItem) {
            item("Open Instrument...", .openInstrumentFile).keyboardShortcut("o", modifiers: .command)
        }
        CommandMenu("Go") {
            item("Feed", .showFeed).keyboardShortcut("1", modifiers: .command)
            item("Music", .showMusic).keyboardShortcut("2", modifiers: .command)
            item("Account", .showAccount).keyboardShortcut("3", modifiers: .command)
        }
        CommandMenu("Stage") {
            item("Start Session", .startSession)
            item("Record Take", .recordTake).keyboardShortcut("r", modifiers: .command)
            item("Record Loop", .recordLoop).keyboardShortcut("l", modifiers: .command)
            item("Half-Speed Recording", .toggleHalfSpeed)
            Divider()
            item("Loops", .showLoops).keyboardShortcut("l", modifiers: [.command, .shift])
            item("Presets", .showPresets).keyboardShortcut("p", modifiers: [.command, .shift])
            item("Make an Instrument", .makeInstrument).keyboardShortcut("i", modifiers: .command)
            Divider()
            item("Next Filter", .nextFilter).keyboardShortcut("]", modifiers: .command)
            item("Previous Filter", .previousFilter).keyboardShortcut("[", modifiers: .command)
            item("Randomize Sound", .randomizeSound).keyboardShortcut("k", modifiers: .command)
            Divider()
            item("End Session", .endSession).keyboardShortcut("e", modifiers: [.command, .shift])
        }
        CommandMenu("Feed") {
            item("Next Clip", .feedNext).keyboardShortcut(.downArrow, modifiers: .command)
            item("Previous Clip", .feedPrevious).keyboardShortcut(.upArrow, modifiers: .command)
            item("Play/Pause", .feedPlayPause)
            Divider()
            item("Search", .feedSearch).keyboardShortcut("f", modifiers: .command)
            item("Refresh Feed", .feedRefresh).keyboardShortcut("r", modifiers: [.command, .shift])
            item("Share Clip...", .feedShare).keyboardShortcut("s", modifiers: [.command, .shift])
            item("Theater Mode", .feedTheater)
        }
    }

    @MainActor
    private func item(_ title: String, _ command: AppCommand) -> AppCommandButton {
        AppCommandButton(router: router, title: title, command: command)
    }
}

/// One menu item. A view of its own so it is redrawn when the router's enabled set changes.
private struct AppCommandButton: View {
    @ObservedObject var router: AppCommandRouter
    let title: String
    let command: AppCommand

    var body: some View {
        Button(title) { router.send(command) }
            .disabled(!router.enabled.contains(command))
    }
}
