import CoreGraphics
import XCTest
@testable import HandStrudel

// Owner: social (written by the foundation). The table of docs/ipad-native.md, section 3.3.
// Still to be added by social, with the type it tests: `FeedInspectorState.afterPageChange`.

final class FeedLayoutTests: XCTestCase {
    private func rect(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
        CGRect(x: x, y: y, width: w, height: h)
    }

    /// One row of the table: the content size, then the stage and the rail with the inspector closed and open.
    /// `open` is nil where an inspector is not a column at that size; opening it then changes nothing.
    private func expect(_ width: CGFloat, _ height: CGFloat, _ mode: LayoutMode,
                        closed: CGRect, railOutside: Bool, open: CGRect?, railOutsideWhenOpen: Bool = false,
                        file: StaticString = #filePath, line: UInt = #line) {
        let content = CGSize(width: width, height: height)
        let without = FeedLayout.make(content: content, mode: mode, inspectorOpen: false)
        XCTAssertEqual(without.stage, closed, "stage, closed", file: file, line: line)
        XCTAssertEqual(without.railOutside, railOutside, "rail, closed", file: file, line: line)
        XCTAssertEqual(without.inspectorInline, open != nil, "inline", file: file, line: line)
        XCTAssertEqual(without.inspector, .zero, "inspector, closed", file: file, line: line)

        let with = FeedLayout.make(content: content, mode: mode, inspectorOpen: true)
        XCTAssertEqual(with.inspectorInline, open != nil, "inline", file: file, line: line)
        if let open {
            XCTAssertEqual(with.stage, open, "stage, open", file: file, line: line)
            XCTAssertEqual(with.railOutside, railOutsideWhenOpen, "rail, open", file: file, line: line)
            XCTAssertEqual(with.inspector, rect(width - 380, 0, 380, height), "inspector, open", file: file, line: line)
        } else {
            XCTAssertEqual(with, without, "an inspector that is not inline takes no room", file: file, line: line)
        }
    }

    func testLandscape() {
        expect(1106, 834, .wide, closed: rect(361, 0, 384, 834), railOutside: true,
               open: rect(171, 0, 384, 834), railOutsideWhenOpen: true)
        expect(1045, 744, .wide, closed: rect(351, 0, 343, 744), railOutside: true,
               open: rect(161, 0, 343, 744), railOutsideWhenOpen: true)
        expect(1278, 1024, .wide, closed: rect(403, 0, 472, 1024), railOutside: true,
               open: rect(213, 0, 472, 1024), railOutsideWhenOpen: true)
    }

    func testPortrait() {
        expect(732, 1180, .regular, closed: rect(94, 0, 544, 1180), railOutside: true, open: rect(0, 209, 352, 762))
        expect(746, 1194, .regular, closed: rect(98, 0, 551, 1194), railOutside: true, open: rect(0, 201, 366, 793))
        expect(656, 1133, .regular, closed: rect(67, 0, 522, 1133), railOutside: false, open: nil)
        expect(936, 1366, .wide, closed: rect(153, 0, 630, 1366), railOutside: true, open: rect(0, 81, 556, 1204))
    }

    func testResizableWindows() {
        expect(700, 900, .regular, closed: rect(143, 0, 415, 900), railOutside: true, open: rect(0, 104, 320, 693))
        expect(612, 600, .regular, closed: rect(168, 0, 276, 600), railOutside: true, open: nil)
        expect(552, 480, .regular, closed: rect(166, 0, 221, 480), railOutside: true, open: nil)
    }

    func testCompactIsThePhoneLayout() {
        for open in [false, true] {
            let result = FeedLayout.make(content: CGSize(width: 390, height: 844), mode: .compact, inspectorOpen: open)
            XCTAssertEqual(result.stage, rect(0, 0, 390, 844))
            XCTAssertFalse(result.railOutside)
            XCTAssertFalse(result.inspectorInline)
            XCTAssertEqual(result.inspector, .zero)
        }
    }

    func testInspectorIsAColumnFrom700Points() {
        XCTAssertFalse(FeedLayout.make(content: CGSize(width: 699, height: 900), mode: .regular, inspectorOpen: true).inspectorInline)
        XCTAssertTrue(FeedLayout.make(content: CGSize(width: 700, height: 900), mode: .regular, inspectorOpen: true).inspectorInline)
    }

    func testClipsCloseToTheViewportFillIt() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 0.4621, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 1.5, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4621, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.5625, viewportAspect: 0.4615, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.5622, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.45, viewportAspect: 0.4615, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4604, requestedFit: false), .fill)
    }

    func testOtherClipsAreFittedOverBlur() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.6985, viewportAspect: 0.4615, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.333, viewportAspect: 0.4615, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.7074, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.778, viewportAspect: 0.4621, requestedFit: false), .fitOverBlur)
    }

    func testARequestedFitIsAlwaysPlainFit() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 0.4621, requestedFit: true), .fit)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4621, requestedFit: true), .fit)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.778, viewportAspect: 0.4621, requestedFit: true), .fit)
    }
}
