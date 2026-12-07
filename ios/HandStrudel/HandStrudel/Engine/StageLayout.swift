import SwiftUI

// Owner: stage (written by the foundation). docs/ipad-native.md, section 2.1.

/// All geometry of the stage, as one pure function of the stage container.
/// Nothing on the stage reads the screen size; everything draws and measures in `canvas`.
struct StageLayout: Equatable {
    /// Where the stage buttons sit: top and bottom bars (as on iPhone), or rails left and right of the canvas.
    enum Chrome: Equatable { case bars, rails }
    /// How Music settings would open right now.
    enum PanelPresentation: Equatable { case inline, sheet }
    /// `wheel`: radial, split and scale layouts. `full`: everything else.
    enum Surface: Equatable { case wheel, full }

    static let railWidth: CGFloat = 96
    static let panelWidth: CGFloat = 380
    /// Height of the top bar with its padding.
    static let topBarBand: CGFloat = 64
    /// Height of the bottom controls with their padding.
    static let bottomBarBand: CGFloat = 110
    /// Narrowest canvas the inline panel may leave.
    static let minimumCanvasWidthBesidePanel: CGFloat = 320
    static let minimumCanvasAspect: CGFloat = 0.42
    static let maximumCanvasAspect: CGFloat = 4.0 / 3.0
    /// Bars chrome narrower than this uses the condensed top bar.
    static let condensedTopBarBelowWidth: CGFloat = 375
    /// Rails chrome shorter than this folds part of the leading rail into a More button.
    static let railOverflowBelowHeight: CGFloat = 600
    /// The canvas side at which labels, dots and strokes have their iPhone size.
    static let referenceSide: CGFloat = 390

    /// The stage view, edge to edge.
    var container: CGSize
    var chrome: Chrome
    /// Bars chrome with the bars drawn on top of the canvas (every iPhone).
    var barsOverCanvas: Bool
    var panelPresentation: PanelPresentation
    /// True only for an open inline panel.
    var panelOpen: Bool
    /// In container coordinates. Camera, skeleton, play surface and touch layer all use exactly this rectangle.
    var canvas: CGRect
    /// Bars chrome: band for the top bar. `.zero` in rails chrome.
    var topBar: CGRect
    /// Bars chrome: band for the bottom controls. `.zero` in rails chrome.
    var bottomBar: CGRect
    /// `.zero` in bars chrome.
    var leadingRail: CGRect
    /// `.zero` in bars chrome.
    var trailingRail: CGRect
    /// `.zero` unless `panelOpen`.
    var panel: CGRect
    /// Fraction of the canvas height kept clear above lanes.
    var laneTop: CGFloat
    /// Fraction of the canvas height kept clear below lanes.
    var laneBottom: CGFloat
    /// Size factor for labels, dots and strokes. Exactly 1 in compact mode.
    var scale: CGFloat
    /// Largest width of the top and bottom bars in bars chrome. `.infinity` in compact mode, 0 in rails chrome.
    var barMaxWidth: CGFloat
    /// Bars chrome and a container narrower than 375 pt.
    var condensedTopBar: Bool
    /// Rails chrome and a container shorter than 600 pt.
    var railOverflow: Bool

    /// - Parameters:
    ///   - container: size of the stage view, edge to edge, measured with the software keyboard ignored.
    ///   - safeArea: the window's safe area, without the keyboard.
    ///   - panelOpen: whether the settings panel is wanted open. It only opens inline; see `panelPresentation`.
    static func make(container: CGSize, safeArea: EdgeInsets, mode: LayoutMode, panelOpen: Bool) -> StageLayout {
        let regular = mode != .compact
        // 1. Chrome.
        let chrome: Chrome = regular && container.width > container.height ? .rails : .bars

        // 2. The rectangle left for the canvas.
        var available = CGRect(origin: .zero, size: container)
        if chrome == .rails {
            let left = railWidth + safeArea.leading
            let right = railWidth + safeArea.trailing
            available.origin.x += left
            available.size.width = max(0, available.width - left - right)
        }

        // 3. and 4. The settings panel.
        let presentation: PanelPresentation =
            regular && available.width - panelWidth >= minimumCanvasWidthBesidePanel ? .inline : .sheet
        let inlinePanelOpen = panelOpen && presentation == .inline
        var panel = CGRect.zero
        if inlinePanelOpen {
            panel = CGRect(x: container.width - panelWidth, y: 0, width: panelWidth, height: container.height)
            available.size.width -= panelWidth
        }

        // 5. Bar bands.
        let top = safeArea.top + topBarBand
        let bottom = safeArea.bottom + bottomBarBand
        var barsOverCanvas = false
        var topBar = CGRect.zero
        var bottomBar = CGRect.zero
        if chrome == .bars {
            // A wheel centred in `available` reaches under a bar when the window is too short for its width.
            barsOverCanvas = available.height - available.width >= 2 * max(top, bottom)
            // 7. The bands sit at the container's edges whether or not they overlap the canvas.
            topBar = CGRect(x: available.minX, y: 0, width: available.width, height: top)
            bottomBar = CGRect(x: available.minX, y: container.height - bottom, width: available.width, height: bottom)
            if !barsOverCanvas {
                available.origin.y += top
                available.size.height = max(0, available.height - top - bottom)
            }
        }

        // 6. The canvas: `available`, with its aspect kept between 0.42 and 4:3.
        var canvas = available
        if available.height > 0, available.width > 0 {
            let aspect = available.width / available.height
            if aspect > maximumCanvasAspect {
                canvas.size.width = (available.height * 4 / 3).rounded(.down)
                canvas.origin.x = roundHalfUp(available.minX + (available.width - canvas.width) / 2)
            } else if aspect < minimumCanvasAspect {
                canvas.size.height = (available.width / minimumCanvasAspect).rounded(.down)
                canvas.origin.y = roundHalfUp(available.minY + (available.height - canvas.height) / 2)
            }
        }

        var leadingRail = CGRect.zero
        var trailingRail = CGRect.zero
        if chrome == .rails {
            leadingRail = CGRect(x: safeArea.leading, y: 0, width: railWidth, height: container.height)
            trailingRail = CGRect(x: available.maxX, y: 0, width: railWidth, height: container.height)
        }

        // 9. In compact mode nothing is scaled.
        let scale = regular ? min(max(min(canvas.width, canvas.height) / referenceSide, 1.0), 1.6) : 1.0
        // 10.
        let barMaxWidth: CGFloat = chrome == .rails ? 0 : regular ? min(720, available.width - 32) : .infinity

        return StageLayout(
            container: container, chrome: chrome, barsOverCanvas: barsOverCanvas,
            panelPresentation: presentation, panelOpen: inlinePanelOpen, canvas: canvas,
            topBar: topBar, bottomBar: bottomBar, leadingRail: leadingRail, trailingRail: trailingRail, panel: panel,
            // 8. Today's lane padding when the bars cover the canvas; less when they do not.
            laneTop: barsOverCanvas ? 0.15 : 0.10, laneBottom: barsOverCanvas ? 0.20 : 0.16,
            scale: scale, barMaxWidth: barMaxWidth,
            // 11.
            condensedTopBar: chrome == .bars && container.width < condensedTopBarBelowWidth,
            railOverflow: chrome == .rails && container.height < railOverflowBelowHeight)
    }

    /// What every view that is not under a measured stage sees: an iPhone.
    static let phone = make(container: CGSize(width: 390, height: 844), safeArea: EdgeInsets(), mode: .compact, panelOpen: false)

    private static func roundHalfUp(_ value: CGFloat) -> CGFloat { (value + 0.5).rounded(.down) }
}
