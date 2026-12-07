import SwiftUI
import XCTest
@testable import HandStrudel

// Owner: stage (written by the foundation). The table of docs/ipad-native.md, section 2.1, and its side conditions.

final class StageLayoutTests: XCTestCase {
    private func make(_ width: CGFloat, _ height: CGFloat, _ mode: LayoutMode, panel: Bool = false,
                      top: CGFloat = 0, bottom: CGFloat = 0) -> StageLayout {
        StageLayout.make(container: CGSize(width: width, height: height),
                         safeArea: EdgeInsets(top: top, leading: 0, bottom: bottom, trailing: 0),
                         mode: mode, panelOpen: panel)
    }

    private func expect(_ layout: StageLayout, _ chrome: StageLayout.Chrome, over: Bool,
                        x: CGFloat, y: CGFloat, w: CGFloat, h: CGFloat,
                        _ presentation: StageLayout.PanelPresentation, scale: CGFloat,
                        file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(layout.chrome, chrome, "chrome", file: file, line: line)
        XCTAssertEqual(layout.barsOverCanvas, over, "bars over canvas", file: file, line: line)
        XCTAssertEqual(layout.canvas, CGRect(x: x, y: y, width: w, height: h), "canvas", file: file, line: line)
        XCTAssertEqual(layout.panelPresentation, presentation, "panel presentation", file: file, line: line)
        XCTAssertEqual(layout.laneTop, over ? 0.15 : 0.10, accuracy: 1e-9, "lane top", file: file, line: line)
        XCTAssertEqual(layout.laneBottom, over ? 0.20 : 0.16, accuracy: 1e-9, "lane bottom", file: file, line: line)
        XCTAssertEqual(layout.scale, scale, accuracy: 0.01, "scale", file: file, line: line)
    }

    func testPhones() {
        expect(make(390, 844, .compact), .bars, over: true, x: 0, y: 0, w: 390, h: 844, .sheet, scale: 1.0)
        expect(make(390, 844, .compact, top: 59, bottom: 34), .bars, over: true, x: 0, y: 0, w: 390, h: 844, .sheet, scale: 1.0)
        expect(make(375, 667, .compact), .bars, over: true, x: 0, y: 0, w: 375, h: 667, .sheet, scale: 1.0)
        expect(make(320, 568, .compact), .bars, over: true, x: 0, y: 0, w: 320, h: 568, .sheet, scale: 1.0)
    }

    func testPadPortrait() {
        expect(make(834, 1194, .regular), .bars, over: true, x: 0, y: 0, w: 834, h: 1194, .inline, scale: 1.6)
        expect(make(834, 1194, .regular, panel: true), .bars, over: true, x: 0, y: 57, w: 454, h: 1080, .inline, scale: 1.16)
        expect(make(744, 1133, .regular, panel: true), .bars, over: true, x: 0, y: 134, w: 364, h: 866, .inline, scale: 1.0)
    }

    func testPadLandscape() {
        expect(make(1194, 834, .wide), .rails, over: false, x: 96, y: 0, w: 1002, h: 834, .inline, scale: 1.6)
        expect(make(1194, 834, .wide, panel: true), .rails, over: false, x: 96, y: 0, w: 622, h: 834, .inline, scale: 1.59)
        expect(make(1366, 1024, .wide), .rails, over: false, x: 96, y: 0, w: 1174, h: 1024, .inline, scale: 1.6)
        expect(make(1133, 744, .wide), .rails, over: false, x: 96, y: 0, w: 941, h: 744, .inline, scale: 1.6)
    }

    func testResizableWindows() {
        expect(make(1000, 480, .wide), .rails, over: false, x: 180, y: 0, w: 640, h: 480, .inline, scale: 1.23)
        expect(make(700, 600, .regular), .rails, over: false, x: 96, y: 0, w: 508, h: 600, .sheet, scale: 1.30)
        expect(make(640, 480, .regular), .rails, over: false, x: 96, y: 0, w: 448, h: 480, .sheet, scale: 1.15)
        expect(make(700, 720, .regular), .bars, over: false, x: 0, y: 64, w: 700, h: 546, .inline, scale: 1.40)
        expect(make(782, 834, .regular), .bars, over: false, x: 0, y: 64, w: 782, h: 660, .inline, scale: 1.6)
        expect(make(782, 834, .regular, top: 24, bottom: 20), .bars, over: false, x: 0, y: 88, w: 782, h: 616, .inline, scale: 1.58)
    }

    func testCompactWindowsOnPad() {
        expect(make(590, 834, .compact), .bars, over: true, x: 0, y: 0, w: 590, h: 834, .sheet, scale: 1.0)
        expect(make(590, 834, .compact, top: 24, bottom: 20), .bars, over: false, x: 0, y: 88, w: 590, h: 616, .sheet, scale: 1.0)
        expect(make(600, 480, .compact), .bars, over: false, x: 96, y: 64, w: 408, h: 306, .sheet, scale: 1.0)
        expect(make(320, 1100, .compact), .bars, over: true, x: 0, y: 170, w: 320, h: 761, .sheet, scale: 1.0)
        expect(make(320, 480, .compact), .bars, over: false, x: 0, y: 64, w: 320, h: 306, .sheet, scale: 1.0)
    }

    /// No iPhone is changed by the rules: with its real safe area the canvas is the whole screen.
    func testEveryPhoneScreenKeepsItsWholeScreen() {
        let screens: [[CGFloat]] = [
            [320, 568, 20, 0], [375, 667, 20, 0], [414, 736, 20, 0], [375, 812, 50, 34], [390, 844, 59, 34],
            [393, 852, 59, 34], [402, 874, 62, 34], [414, 896, 48, 34], [428, 926, 47, 34], [430, 932, 59, 34],
            [440, 956, 62, 34], [320, 693, 59, 34],
        ]
        for screen in screens {
            let layout = make(screen[0], screen[1], .compact, top: screen[2], bottom: screen[3])
            let name = "\(Int(screen[0])) x \(Int(screen[1]))"
            XCTAssertEqual(layout.canvas, CGRect(x: 0, y: 0, width: screen[0], height: screen[1]), name)
            XCTAssertTrue(layout.barsOverCanvas, name)
            XCTAssertEqual(layout.chrome, .bars, name)
            XCTAssertEqual(layout.laneTop, 0.15, accuracy: 1e-9, name)
            XCTAssertEqual(layout.laneBottom, 0.20, accuracy: 1e-9, name)
            XCTAssertEqual(layout.scale, 1.0, name)
            XCTAssertEqual(layout.barMaxWidth, .infinity, name)
            XCTAssertFalse(layout.panelOpen, name)
        }
    }

    func testPhoneConstant() {
        XCTAssertEqual(StageLayout.phone, make(390, 844, .compact))
    }

    func testRailsAreBesideTheCanvas() {
        let layout = make(1194, 834, .wide)
        XCTAssertEqual(layout.leadingRail, CGRect(x: 0, y: 0, width: 96, height: 834))
        XCTAssertEqual(layout.trailingRail, CGRect(x: 1098, y: 0, width: 96, height: 834))
        XCTAssertEqual(layout.leadingRail.maxX, layout.canvas.minX)
        XCTAssertEqual(layout.trailingRail.minX, layout.canvas.maxX)
        XCTAssertEqual(layout.topBar, .zero)
        XCTAssertEqual(layout.bottomBar, .zero)
        XCTAssertEqual(layout.panel, .zero)
        XCTAssertEqual(layout.barMaxWidth, 0)
    }

    func testOpenInlinePanelInRailsChrome() {
        let layout = make(1194, 834, .wide, panel: true)
        XCTAssertTrue(layout.panelOpen)
        XCTAssertEqual(layout.panel, CGRect(x: 1194 - 380, y: 0, width: 380, height: 834))
        XCTAssertEqual(layout.trailingRail.maxX, layout.panel.minX)
        XCTAssertEqual(layout.trailingRail.minX, layout.canvas.maxX)
    }

    func testPanelOnlyOpensInline() {
        // Where settings is a sheet, asking for an open panel changes nothing.
        XCTAssertEqual(make(390, 844, .compact, panel: true), make(390, 844, .compact))
        XCTAssertEqual(make(700, 600, .regular, panel: true), make(700, 600, .regular))
        XCTAssertFalse(make(700, 600, .regular, panel: true).panelOpen)
    }

    func testBarsBesideTheCanvas() {
        let layout = make(700, 720, .regular)
        XCTAssertFalse(layout.barsOverCanvas)
        XCTAssertEqual(layout.topBar, CGRect(x: 0, y: 0, width: 700, height: 64))
        XCTAssertEqual(layout.bottomBar, CGRect(x: 0, y: 610, width: 700, height: 110))
        XCTAssertLessThanOrEqual(layout.topBar.maxY, layout.canvas.minY)
        XCTAssertGreaterThanOrEqual(layout.bottomBar.minY, layout.canvas.maxY)
        XCTAssertEqual(layout.barMaxWidth, 668)
        XCTAssertEqual(make(834, 1194, .regular).barMaxWidth, 720)
    }

    func testBarsOverTheCanvasKeepTheirBands() {
        let layout = make(390, 844, .compact, top: 59, bottom: 34)
        XCTAssertEqual(layout.topBar, CGRect(x: 0, y: 0, width: 390, height: 123))
        XCTAssertEqual(layout.bottomBar, CGRect(x: 0, y: 700, width: 390, height: 144))
    }

    func testCondensedTopBarAndRailOverflow() {
        XCTAssertTrue(make(320, 568, .compact).condensedTopBar)
        XCTAssertTrue(make(374, 800, .compact).condensedTopBar)
        XCTAssertFalse(make(375, 667, .compact).condensedTopBar)
        XCTAssertFalse(make(1194, 834, .wide).condensedTopBar)
        XCTAssertTrue(make(1000, 480, .wide).railOverflow)
        XCTAssertTrue(make(640, 480, .regular).railOverflow)
        XCTAssertFalse(make(700, 600, .regular).railOverflow)
        XCTAssertFalse(make(320, 480, .compact).railOverflow)
    }

    /// Over every window size the app can have, the canvas stays inside the stage, keeps a playable shape
    /// and never gets smaller than 200 pt on a side.
    func testCanvasStaysUsableAtEverySize() {
        for mode in [LayoutMode.compact, .regular, .wide] {
            for panel in [false, true] {
                for width in stride(from: CGFloat(320), through: 1400, by: 20) {
                    for height in stride(from: CGFloat(480), through: 1400, by: 20) {
                        let layout = make(width, height, mode, panel: panel)
                        let canvas = layout.canvas
                        let name = "\(mode) \(Int(width)) x \(Int(height)) panel \(panel)"
                        let aspect = canvas.width / canvas.height
                        guard aspect >= StageLayout.minimumCanvasAspect - 1e-6,
                              aspect <= StageLayout.maximumCanvasAspect + 1e-6,
                              canvas.width >= 200, canvas.height >= 200,
                              canvas.minX >= 0, canvas.minY >= 0,
                              canvas.maxX <= width, canvas.maxY <= height else {
                            XCTFail("\(name): canvas \(canvas)")
                            return
                        }
                        if mode == .compact, layout.scale != 1 {
                            XCTFail("\(name): scale \(layout.scale)")
                            return
                        }
                    }
                }
            }
        }
    }
}
