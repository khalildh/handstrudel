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
}
