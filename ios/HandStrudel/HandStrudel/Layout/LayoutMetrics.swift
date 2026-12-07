import CoreGraphics

// Owner: integrator (frozen). docs/ipad-native.md, section 1.4.

/// Numbers shared by more than one screen, in points. `LayoutContext.gutter` holds the outer padding.
enum LayoutMetrics {
    /// The leading navigation rail in regular width.
    static let navRailWidth: CGFloat = 88
    /// Blank space at the top of any leading-edge chrome in regular width, so the iPadOS 26 window
    /// controls never sit on a button.
    static let windowControlsClearance: CGFloat = 52
    /// Single-column text, forms and lists.
    static let readableWidth: CGFloat = 640
    /// The stage settings panel and the feed inspector.
    static let sidePanelWidth: CGFloat = 380
    /// Music home's second column.
    static let homeTrailingColumn: CGFloat = 400
    /// Account's profile and settings column.
    static let accountLeadingColumn: CGFloat = 340
    /// Each stage rail.
    static let stageRailWidth: CGFloat = 96
    /// The smallest control in regular width.
    static let minHitTarget: CGFloat = 44
    /// The smallest window the app lays out for.
    static let minimumWindowSize = CGSize(width: 320, height: 480)
    /// Instrument, progression and scale pickers; Loops and Presets on the stage.
    static let pickerPopover = CGSize(width: 400, height: 560)
    /// The appearance picker.
    static let smallPopover = CGSize(width: 360, height: 460)
    /// The custom scale editor.
    static let editorPopover = CGSize(width: 420, height: 600)
    /// The draft name editor.
    static let renamePopover = CGSize(width: 360, height: 200)
}
