import SwiftUI

// Owner: stage. Small pieces of the stage that fit no other file (the project file is frozen):
// the canvas framing, the label scale, the layout probe and the stage's command set.
// docs/ipad-native.md, sections 2.1, 2.4 and 4.6.

// MARK: - Label scale

private struct StageScaleKey: EnvironmentKey {
    static let defaultValue: CGFloat = 1
}

extension EnvironmentValues {
    /// `StageLayout.scale`: the size factor of labels, dots and strokes on the play surfaces.
    /// Exactly 1 on every iPhone and in every view that is not on the stage.
    var stageScale: CGFloat {
        get { self[StageScaleKey.self] }
        set { self[StageScaleKey.self] = newValue }
    }
}

// MARK: - Lanes

/// The note lanes of the grid, drums and Learn as the views draw them, normalised to the canvas. The engine
/// maps hands with the same padding: `EngineController.updateStageLayout` copies `StageLayout.laneTop` and
/// `laneBottom` into every lane manager, and the views read them from the same layout (section 2.3).
enum StageLanes {
    /// The drawn row (0 is the top lane) under a canvas-normalised `y`, clamped to the lanes.
    static func row(stageY: CGFloat, count: Int, top: CGFloat, bottom: CGFloat) -> Int {
        guard count > 0 else { return 0 }
        let usable = max(0.0001, 1 - top - bottom)
        let position = (stageY - top) / usable * CGFloat(count)
        guard position.isFinite else { return 0 }
        return max(0, min(count - 1, Int(position)))
    }

    /// The drawn rectangle of row `row` (0 is the top lane), normalised to the canvas.
    static func rowRect(_ row: Int, count: Int, top: CGFloat, bottom: CGFloat) -> CGRect {
        let height = (1 - top - bottom) / CGFloat(max(1, count))
        return CGRect(x: 0, y: top + CGFloat(row) * height, width: 1, height: height)
    }
}

// MARK: - Canvas framing

extension StageLayout {
    /// The canvas is the whole stage container: every iPhone, and a full-screen iPad in portrait.
    var canvasIsWholeContainer: Bool {
        abs(canvas.minX) < 0.5 && abs(canvas.minY) < 0.5
            && abs(canvas.width - container.width) < 0.5 && abs(canvas.height - container.height) < 0.5
    }

    /// Lane padding as the lane managers take it.
    var lanePadding: (top: Double, bottom: Double) { (Double(laneTop), Double(laneBottom)) }
}

extension View {
    /// Lays a stage layer out in exactly `rect`, a rectangle in stage-container (window) coordinates.
    /// The layer ignores the safe area inside the rectangle, as every play surface always has.
    /// When `rect` is the whole container this is what `.ignoresSafeArea()` alone does.
    func stageFrame(_ rect: CGRect) -> some View {
        ignoresSafeArea()
            .frame(width: max(0, rect.width), height: max(0, rect.height))
            .position(x: rect.midX, y: rect.midY)
            .ignoresSafeArea()
    }

    /// Lays a piece of the HUD out in `rect` (stage-container coordinates). Unlike `stageFrame` the content
    /// keeps the safe area where `rect` overlaps it.
    func stageHUDFrame(_ rect: CGRect, alignment: Alignment = .center) -> some View {
        frame(width: max(0, rect.width), height: max(0, rect.height), alignment: alignment)
            .position(x: rect.midX, y: rect.midY)
            .ignoresSafeArea()
    }

    /// Centres a layer that is laid out in the safe area (a note name, a card) on the canvas. Where the canvas
    /// is the whole container, which is every iPhone, nothing changes.
    @ViewBuilder
    func centredOnStageCanvas(_ stage: StageLayout) -> some View {
        if stage.canvasIsWholeContainer {
            self
        } else {
            frame(width: max(0, stage.canvas.width), height: max(0, stage.canvas.height))
                .position(x: stage.canvas.midX, y: stage.canvas.midY)
                .ignoresSafeArea()
        }
    }

    /// `maxWidth` in regular width, nothing at all in compact (so an iPhone lays out exactly as before).
    @ViewBuilder
    func stageMaxWidth(_ maxWidth: CGFloat?) -> some View {
        if let maxWidth, maxWidth.isFinite {
            frame(maxWidth: maxWidth)
        } else {
            self
        }
    }
}

// MARK: - The take region on screen

/// While a take is being counted in or recorded and the take region is smaller than the canvas, the canvas
/// outside the region is dimmed and the region gets corner brackets (section 2.7, item 3). Both lie outside
/// the region, so they are never in the video.
struct TakeRegionMask: View {
    let canvas: CGRect
    let region: CGRect

    var body: some View {
        Canvas { context, _ in
            var outside = Path(canvas)
            outside.addRect(region)
            context.fill(outside, with: .color(.black.opacity(0.45)), style: FillStyle(eoFill: true))
            let arm: CGFloat = min(28, region.width / 6, region.height / 6)
            let r = region.insetBy(dx: -3, dy: -3)
            var brackets = Path()
            let corners: [(CGPoint, CGFloat, CGFloat)] = [
                (CGPoint(x: r.minX, y: r.minY), 1, 1), (CGPoint(x: r.maxX, y: r.minY), -1, 1),
                (CGPoint(x: r.minX, y: r.maxY), 1, -1), (CGPoint(x: r.maxX, y: r.maxY), -1, -1),
            ]
            for (corner, dx, dy) in corners {
                brackets.move(to: CGPoint(x: corner.x + arm * dx, y: corner.y))
                brackets.addLine(to: corner)
                brackets.addLine(to: CGPoint(x: corner.x, y: corner.y + arm * dy))
            }
            context.stroke(brackets, with: .color(.white.opacity(0.85)), lineWidth: 2)
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

// MARK: - Layout probe (UI tests)

enum StageProbe {
    /// The value of `stage-layout-probe`:
    /// `chrome=<bars|rails>;over=<0|1>;canvas=<x>,<y>,<w>,<h>;panel=<0|1>;video=<aspect>;take=<x>,<y>,<w>,<h>;wm=<x>,<y>,<w>,<h>`.
    static func value(layout: StageLayout, videoAspect: CGFloat, take: CGRect, watermark: CGRect) -> String {
        let chrome = layout.chrome == .rails ? "rails" : "bars"
        return "chrome=\(chrome);over=\(layout.barsOverCanvas ? 1 : 0);canvas=\(rect(layout.canvas));"
            + "panel=\(layout.panelOpen ? 1 : 0);video=\(String(format: "%.3f", Double(videoAspect)));"
            + "take=\(rect(take));wm=\(rect(watermark))"
    }

    static func rect(_ r: CGRect) -> String {
        guard r.width.isFinite, r.height.isFinite, r.minX.isFinite, r.minY.isFinite else { return "0,0,0,0" }
        return [r.minX, r.minY, r.width, r.height].map { String(Int($0.rounded())) }.joined(separator: ",")
    }
}
