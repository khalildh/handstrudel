import XCTest

// Owner: home. The iPad smoke tests of this workstream (docs/ipad-native.md, section 4.8):
// testHomeSharesAndDialogs, testHomeColumns.
// `IPadSmokeTests.swift` itself is frozen; its helpers (`launch`, `probe`, `rotate`) are there to be used here.

extension IPadSmokeTests {
    /// Music home in regular width has the sound settings inline, in the trailing column (wide) or under the
    /// carousel (one column); "Change sound" brings them into view instead of opening a sheet.
    func testHomeColumns() {
        launch()
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 8), "Music home")

        rotate(.landscapeLeft)
        XCTAssertTrue(waitForLayoutMode("wide"), probe())
        XCTAssertTrue(element("home-sound-panel").waitForExistence(timeout: 5), "the inline sound settings")
        XCTAssertTrue(element("sounds-instrument").exists, "sounds-instrument without opening anything")
        XCTAssertTrue(element("start-button").isHittable, "Start in the leading column")
        // The library is in the trailing column, and every shortcut is there.
        for id in ["private-drafts-button", "music-presets-button", "music-loop-shelf"] {
            XCTAssertTrue(element(id).exists, id)
        }

        // One regular column also has the settings and the library under the carousel (no sheet).
        rotate(.portrait)
        XCTAssertTrue(waitForLayoutMode("regular"), probe())
        XCTAssertTrue(element("home-sound-panel").waitForExistence(timeout: 5), "the inline sound settings")
        tap("home-next-instrument")
        XCTAssertTrue(app.buttons["Change sound"].waitForExistence(timeout: 5))
        app.buttons["Change sound"].tap()
        XCTAssertTrue(element("sounds-instrument").waitForExistence(timeout: 5), "the inline sound settings")
        XCTAssertFalse(app.navigationBars["Sound setup"].exists, "Change sound opened no sheet")
        // A picker opened from the inline rows is a popover over Music home.
        element("sounds-instrument").tap()
        XCTAssertTrue(app.navigationBars["Instrument"].waitForExistence(timeout: 5), "the instrument picker")
        XCTAssertTrue(element("scale-picker").exists, "the rows under the picker popover")

        // The rows move to the trailing column when the window gets wide: the picker that belonged to the
        // old rows closes instead of staying flagged open with nothing on screen.
        rotate(.landscapeLeft)
        XCTAssertTrue(waitForLayoutMode("wide"), probe())
        XCTAssertTrue(app.navigationBars["Instrument"].waitForNonExistence(timeout: 5), "the picker closed")
        XCTAssertTrue(element("home-sound-panel").waitForExistence(timeout: 5), "the trailing column")
        element("sounds-instrument").tap()
        XCTAssertTrue(app.navigationBars["Instrument"].waitForExistence(timeout: 5), "the picker opens again")
    }

    /// The loop shelf's share and delete dialog open from the row and close again without leaving the app.
    func testHomeSharesAndDialogs() throws {
        let clip = FileManager.default.temporaryDirectory.appendingPathComponent("smoke-loop-\(UUID().uuidString).wav")
        try ScreenshotSuite.sineWAV(seconds: 1).write(to: clip)
        launch(environment: ["HANDSTRUDEL_TEST_LOOP_CLIP": clip.path,
                             "HANDSTRUDEL_TEST_LOOP_ID": UUID().uuidString])
        rotate(.landscapeLeft)
        tap("music-loop-shelf")
        let actions = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Actions for'")).firstMatch
        XCTAssertTrue(actions.waitForExistence(timeout: 8), "the loop row")

        // Share: the activity view opens as a popover and closes with a tap outside it.
        actions.tap()
        let export = app.buttons["Export original WAV"].firstMatch
        XCTAssertTrue(export.waitForExistence(timeout: 5), "the export item")
        export.tap()
        let activity = app.otherElements["ActivityListView"]
        XCTAssertTrue(activity.waitForExistence(timeout: 10) || app.navigationBars["UIActivityContentView"].exists,
                      "the share sheet")
        dismissPopoverAtLeadingEdge()
        XCTAssertTrue(actions.waitForExistence(timeout: 5), "back on the loop shelf")
        XCTAssertEqual(app.state, .runningForeground)

        // Delete: the dialog opens from the row and goes away without deleting.
        actions.tap()
        let delete = app.buttons["Delete"].firstMatch
        XCTAssertTrue(delete.waitForExistence(timeout: 5), "the delete item")
        delete.tap()
        XCTAssertTrue(app.staticTexts["Delete this loop?"].firstMatch.waitForExistence(timeout: 5), "the delete dialog")
        dismissPopoverAtLeadingEdge()
        XCTAssertTrue(actions.waitForExistence(timeout: 5), "the loop is still there")
        XCTAssertEqual(app.state, .runningForeground)
    }

    /// A tap outside a popover closes it (a dialog shown as a popover has no Cancel button). The tap goes to
    /// the window's leading edge, outside both the loop shelf's form sheet and the popover; the centre of the
    /// "PopoverDismissRegion" element can fall inside the sheet, where it closes nothing.
    private func dismissPopoverAtLeadingEdge() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5)).tap()
        Thread.sleep(forTimeInterval: 0.8)
    }
}
