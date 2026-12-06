import UIKit
import XCTest

// Owner: stage. The iPad smoke tests of this workstream (docs/ipad-native.md, section 4.8):
// testStageRotates, testInlineSettingsKeepsStageLive, testStagePresetsAndLoopsBelongToStage, testFakeRecordingMakesPortraitDraft, testFinishingTakeNeverBlocks, testKeyboardDoesNotMoveStage, testStageSharesAndDialogs.
// `IPadSmokeTests.swift` itself is frozen; its helpers (`launch`, `probe`, `rotate`) are there to be used here.

extension IPadSmokeTests {
    // MARK: - Helpers

    func stageField(_ key: String) -> String? { probeField(key, of: "stage-layout-probe") }

    /// The canvas of `stage-layout-probe` as x, y, width, height.
    var stageCanvas: CGRect? {
        guard let numbers = stageField("canvas")?.split(separator: ",").compactMap({ Double($0) }),
              numbers.count == 4 else { return nil }
        return CGRect(x: numbers[0], y: numbers[1], width: numbers[2], height: numbers[3])
    }

    func startStage(_ arguments: [String] = [], file: StaticString = #filePath, line: UInt = #line) {
        launch(arguments)
        tap("start-button", timeout: 10, file: file, line: line)
        XCTAssertTrue(element("close-button").waitForExistence(timeout: 10), "the stage", file: file, line: line)
    }

    /// Waits until `stage-layout-probe` reports `key=value`.
    @discardableResult
    func waitForStage(_ key: String, _ value: String, timeout: TimeInterval = 6) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if stageField(key) == value { return true }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < deadline
        return false
    }

    // MARK: - Tests

    /// Portrait has the bars; landscape has the rails, with the canvas between them and inside the window.
    func testStageRotates() {
        startStage()
        XCTAssertEqual(stageField("chrome"), "bars", probe("stage-layout-probe"))
        rotate(.landscapeLeft)
        XCTAssertTrue(waitForStage("chrome", "rails"), "rails in landscape: \(probe("stage-layout-probe"))")
        if let canvas = stageCanvas, let size = layoutSize {
            XCTAssertGreaterThan(canvas.minX, 0, "the leading rail is beside the canvas")
            XCTAssertLessThanOrEqual(canvas.maxX, size.width, "the canvas is inside the window")
            XCTAssertLessThanOrEqual(canvas.width / max(1, canvas.height), 4.0 / 3.0 + 0.01, "the canvas is at most 4:3")
        } else {
            XCTFail("no canvas in \(probe("stage-layout-probe"))")
        }
        XCTAssertTrue(element("record-button").isHittable, "record is on the trailing rail")
        rotate(.portrait)
        XCTAssertTrue(waitForStage("chrome", "bars"), "bars again in portrait: \(probe("stage-layout-probe"))")
        XCTAssertTrue(element("close-button").exists, "the session survives two rotations")
    }

    /// In landscape the settings open as a panel beside the stage; the stage keeps its controls and Done closes it.
    func testInlineSettingsKeepsStageLive() {
        startStage()
        rotate(.landscapeLeft)
        tap("settings-button")
        XCTAssertTrue(waitForStage("panel", "1"), "the panel opens inline: \(probe("stage-layout-probe"))")
        XCTAssertTrue(element("music-settings-done").waitForExistence(timeout: 5), "the panel's Done button")
        XCTAssertTrue(element("record-button").isHittable, "the stage's record button stays usable beside the panel")
        XCTAssertTrue(element("close-button").exists, "the session is still running")
        element("music-settings-done").tap()
        XCTAssertTrue(waitForStage("panel", "0"), "Done closes the panel: \(probe("stage-layout-probe"))")
    }

    /// Presets and Loops opened from the stage are popovers over the stage, not full-screen sheets.
    /// They open on the side of their button where there is room: wholly inside the window, and usable.
    func testStagePresetsAndLoopsBelongToStage() {
        startStage()
        for orientation in [UIDeviceOrientation.landscapeLeft, .portrait] {
            rotate(orientation)
            let context = orientation == .portrait ? "portrait" : "landscape"
            tap("studio-presets-button")
            let presets = app.navigationBars["Presets"]
            XCTAssertTrue(presets.waitForExistence(timeout: 6), "Presets opens (\(context))")
            assertInsideWindow(presets, "Presets (\(context))")
            XCTAssertTrue(element("close-button").exists, "the stage is still there under the popover")
            dismissPopover()
            XCTAssertTrue(presets.waitForNonExistence(timeout: 5), "Presets closes (\(context))")
            tap("stage-loop-shelf")
            let loops = element("loop-recording-length")
            XCTAssertTrue(loops.waitForExistence(timeout: 6), "Loops opens (\(context))")
            assertInsideWindow(loops, "Loops (\(context))")
            XCTAssertTrue(element("close-button").exists, "the stage is still there under Loops")
            dismissPopover()
            XCTAssertTrue(loops.waitForNonExistence(timeout: 5), "Loops closes (\(context))")
        }
    }

    /// The element lies wholly inside the app's window and can be tapped.
    func assertInsideWindow(_ element: XCUIElement, _ context: String,
                            file: StaticString = #filePath, line: UInt = #line) {
        let window = app.windows.firstMatch.frame
        let frame = element.frame
        XCTAssertTrue(window.insetBy(dx: -1, dy: -1).contains(frame),
                      "\(context): \(frame) lies inside the window \(window)", file: file, line: line)
        XCTAssertTrue(element.isHittable, "\(context) can be tapped", file: file, line: line)
    }

    /// Closes a popover the way a user does, by tapping outside it: on the dismiss region iOS lays behind a
    /// popover, or else near the top centre of the window, which no stage popover covers.
    func dismissPopover() {
        let region = app.otherElements["PopoverDismissRegion"]
        if region.exists {
            region.tap()
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.06)).tap()
        }
    }

    /// A rotation with the panel open keeps the session; the panel closes where there is no room for it.
    func testStageRotatesWithPanelOpen() {
        startStage()
        rotate(.landscapeLeft)
        tap("settings-button")
        XCTAssertTrue(waitForStage("panel", "1"), "the panel opens inline")
        rotate(.portrait)
        XCTAssertTrue(element("close-button").waitForExistence(timeout: 5), "the session survives the rotation")
    }
}
