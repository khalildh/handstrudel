import XCTest

// Owner: home. The iPad smoke tests of this workstream (docs/ipad-native.md, section 4.8):
// testHomeSharesAndDialogs, testHomeColumns.
// `IPadSmokeTests.swift` itself is frozen; its helpers (`launch`, `probe`, `rotate`) are there to be used here.

extension IPadSmokeTests {
    /// Wide Music home has the sound settings inline; regular portrait opens them in a sheet.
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

        rotate(.portrait)
        XCTAssertTrue(waitForLayoutMode("regular"), probe())
        XCTAssertFalse(element("home-sound-panel").exists, "no inline settings in one column")
        XCTAssertFalse(element("sounds-instrument").exists, "the settings wait for Change sound")
        tap("home-next-instrument")
        XCTAssertTrue(app.buttons["Change sound"].waitForExistence(timeout: 5))
        app.buttons["Change sound"].tap()
        XCTAssertTrue(element("sounds-instrument").waitForExistence(timeout: 5), "the Change sound sheet")
        // A picker opened from the sheet is a popover, not a second sheet: the sheet's rows stay on screen.
        element("sounds-instrument").tap()
        XCTAssertTrue(app.navigationBars["Instrument"].waitForExistence(timeout: 5), "the instrument picker")
        XCTAssertTrue(element("scale-picker").exists, "the sheet under the picker popover")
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
        dismissPopover()
        XCTAssertTrue(actions.waitForExistence(timeout: 5), "back on the loop shelf")
        XCTAssertEqual(app.state, .runningForeground)

        // Delete: the dialog opens from the row and goes away without deleting.
        actions.tap()
        let delete = app.buttons["Delete"].firstMatch
        XCTAssertTrue(delete.waitForExistence(timeout: 5), "the delete item")
        delete.tap()
        XCTAssertTrue(app.staticTexts["Delete this loop?"].firstMatch.waitForExistence(timeout: 5), "the delete dialog")
        dismissPopover()
        XCTAssertTrue(actions.waitForExistence(timeout: 5), "the loop is still there")
        XCTAssertEqual(app.state, .runningForeground)
    }

    /// A tap outside a popover closes it (a dialog shown as a popover has no Cancel button). The tap goes to
    /// the window's leading edge, outside both the loop shelf's form sheet and the popover; the centre of the
    /// "PopoverDismissRegion" element can fall inside the sheet, where it closes nothing.
    private func dismissPopover() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5)).tap()
        Thread.sleep(forTimeInterval: 0.8)
    }
}
