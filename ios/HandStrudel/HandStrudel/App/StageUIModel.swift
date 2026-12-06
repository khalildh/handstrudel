import SwiftUI
import UIKit

// Owner: stage. docs/ipad-native.md, section 4.5.

/// View state of the stage. The stage workstream adds its properties here, never to `ContentView`,
/// whose stored properties are frozen. `ContentView` holds one as `stageUI`.
@MainActor
final class StageUIModel: ObservableObject {
    /// The geometry of the stage for the current window. Kept up to date by the root while a session runs.
    @Published var layout: StageLayout = .phone
    /// The inline settings panel is wanted open.
    @Published var panelOpen = false
    /// Loops opened from the stage.
    @Published var showLoops = false
    /// Presets opened from the stage.
    @Published var showPresets = false
    /// The stage container's size when the current take's countdown started; nil outside a take.
    @Published var sizeAtTakeStart: CGSize?
    /// The window the stage is in.
    weak var window: UIWindow?
    /// The take in progress was stopped because the stage changed size (section 2.7, item 7).
    var takeEndedByResize = false
    /// Presets paused the engine when it opened (as a sheet, compact width); a popover keeps the stage live.
    var presetsPausedEngine = false
    /// The top of the software keyboard in the stage window's coordinates; nil while no keyboard covers the window.
    /// The stage itself never moves for the keyboard (its canvas ignores it); the rails HUD lifts the
    /// Make an instrument panel above it instead.
    @Published private(set) var keyboardTop: CGFloat?
    private var keyboardObservers: [NSObjectProtocol] = []

    init() {
        let center = NotificationCenter.default
        keyboardObservers.append(center.addObserver(
            forName: UIResponder.keyboardWillChangeFrameNotification, object: nil, queue: .main
        ) { [weak self] note in
            let end = (note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? NSValue)?.cgRectValue
            Task { @MainActor in self?.keyboardMoved(to: end) }
        })
        keyboardObservers.append(center.addObserver(
            forName: UIResponder.keyboardWillHideNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.keyboardMoved(to: nil) }
        })
    }

    deinit {
        for observer in keyboardObservers { NotificationCenter.default.removeObserver(observer) }
    }

    /// `screenFrame` is the keyboard's end frame in screen coordinates.
    private func keyboardMoved(to screenFrame: CGRect?) {
        guard let screenFrame, let window, let screen = window.windowScene?.screen else {
            keyboardTop = nil
            return
        }
        let frame = window.coordinateSpace.convert(screenFrame, from: screen.coordinateSpace)
        let covered = frame.intersection(window.bounds)
        keyboardTop = covered.isNull || covered.height < 1 ? nil : covered.minY
    }
}
