import SwiftUI
import XCTest
@testable import HandStrudel

// Owner: integrator. docs/ipad-native.md, sections 1.4 and 4.3.

final class LayoutContextTests: XCTestCase {
    private func mode(_ width: CGFloat, _ sizeClass: UserInterfaceSizeClass?) -> LayoutMode {
        LayoutContext.mode(width: width, horizontalSizeClass: sizeClass)
    }

    func testCompactSizeClassIsAlwaysCompact() {
        XCTAssertEqual(mode(393, .compact), .compact)
        XCTAssertEqual(mode(590, .compact), .compact)
        XCTAssertEqual(mode(320, .compact), .compact)
        XCTAssertEqual(mode(1200, .compact), .compact)
        XCTAssertEqual(mode(834, nil), .compact)
    }

    func testRegularSizeClassFollowsWidth() {
        XCTAssertEqual(mode(639, .regular), .compact)
        XCTAssertEqual(mode(640, .regular), .regular)
        XCTAssertEqual(mode(678, .regular), .regular)
        XCTAssertEqual(mode(834, .regular), .regular)
        XCTAssertEqual(mode(999.5, .regular), .regular)
        XCTAssertEqual(mode(1000, .regular), .wide)
        XCTAssertEqual(mode(1024, .regular), .wide)
        XCTAssertEqual(mode(1194, .regular), .wide)
    }

    func testFlagsAndGutter() {
        let size = CGSize(width: 800, height: 600)
        let compact = LayoutContext(mode: .compact, size: size, safeArea: EdgeInsets())
        let regular = LayoutContext(mode: .regular, size: size, safeArea: EdgeInsets())
        let wide = LayoutContext(mode: .wide, size: size, safeArea: EdgeInsets())
        XCTAssertEqual(compact.gutter, 16)
        XCTAssertEqual(regular.gutter, 24)
        XCTAssertEqual(wide.gutter, 32)
        XCTAssertTrue(compact.isCompact)
        XCTAssertFalse(compact.isRegular)
        XCTAssertFalse(compact.isWide)
        XCTAssertTrue(regular.isRegular)
        XCTAssertFalse(regular.isCompact)
        XCTAssertFalse(regular.isWide)
        XCTAssertTrue(wide.isRegular)
        XCTAssertTrue(wide.isWide)
    }

    func testAViewOutsideTheLayoutRootSeesAPhone() {
        XCTAssertEqual(EnvironmentValues().layoutContext, .phone)
        XCTAssertEqual(LayoutContext.phone.mode, .compact)
        XCTAssertEqual(LayoutContext.phone.size, CGSize(width: 390, height: 844))
    }

    func testSharedNumbers() {
        XCTAssertEqual(LayoutMetrics.navRailWidth, 88)
        XCTAssertEqual(LayoutMetrics.sidePanelWidth, StageLayout.panelWidth)
        XCTAssertEqual(LayoutMetrics.stageRailWidth, StageLayout.railWidth)
        XCTAssertEqual(LayoutMetrics.minimumWindowSize, CGSize(width: 320, height: 480))
    }

    #if DEBUG
    func testTestWindowSizesAreParsed() {
        XCTAssertEqual(LayoutTestHooks.parse("375x812"), [CGSize(width: 375, height: 812)])
        XCTAssertEqual(LayoutTestHooks.parse("834x1194,600x1194,834x1194").count, 3)
        XCTAssertEqual(LayoutTestHooks.parse("834x1194,600x1194")[1], CGSize(width: 600, height: 1194))
        XCTAssertEqual(LayoutTestHooks.parse("nonsense"), [])
        XCTAssertEqual(LayoutTestHooks.parse("0x100"), [])
    }

    func testProbeValue() {
        let context = LayoutContext(mode: .wide, size: CGSize(width: 1194, height: 834), safeArea: EdgeInsets())
        XCTAssertEqual(LayoutTestHooks.probeValue(context), "wide;1194x834")
        XCTAssertEqual(LayoutTestHooks.probeValue(.phone), "compact;390x844")
    }
    #endif
}
