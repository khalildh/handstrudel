import UIKit
import XCTest

// Owner: stage. The iPad smoke tests of this workstream (docs/ipad-native.md, section 4.8):
// testStageRotates, testInlineSettingsKeepsStageLive, testStagePresetsAndLoopsBelongToStage, testStageRotatesWithPanelOpen,
// testFakeRecordingMakesPortraitDraft, testFinishingTakeNeverBlocks, testKeyboardDoesNotMoveStage, testStageSharesAndDialogs.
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
        let region = app.otherElements["PopoverDismissRegion"].firstMatch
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

    // MARK: - Recording (section 2.7)

    /// A rectangle field of `stage-layout-probe` (`take`, `wm`, `canvas`).
    func stageRect(_ key: String) -> CGRect? {
        guard let numbers = stageField(key)?.split(separator: ",").compactMap({ Double($0) }),
              numbers.count == 4 else { return nil }
        return CGRect(x: numbers[0], y: numbers[1], width: numbers[2], height: numbers[3])
    }

    /// Taps record and waits until the take runs (after the count-in). Returns the stop button.
    func startFakeTake(file: StaticString = #filePath, line: UInt = #line) -> XCUIElement {
        tap("record-button", file: file, line: line)
        let stop = app.buttons.matching(NSPredicate(format: "identifier == 'record-button' AND label == 'Stop recording'"))
            .firstMatch
        XCTAssertTrue(stop.waitForExistence(timeout: 20), "the take starts after the count-in", file: file, line: line)
        return stop
    }

    /// Waits until the element's `isEnabled` is the given value.
    @discardableResult
    func waitForEnabled(_ element: XCUIElement, _ enabled: Bool, timeout: TimeInterval = 10) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: NSPredicate(format: "enabled == %@", NSNumber(value: enabled)),
                                                    object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    /// Opens the first draft of the Private drafts list.
    func openFirstDraft(file: StaticString = #filePath, line: UInt = #line) {
        tap("private-draft-row", file: file, line: line)
        XCTAssertTrue(element("rename-private-draft").waitForExistence(timeout: 8), "the draft opens", file: file, line: line)
    }

    /// Save to Photos waits for the take exactly as Post and Share do (`canExport`); Post is only shown when the
    /// social backend is configured.
    var exportButton: XCUIElement { app.buttons["Save to Photos"].firstMatch }

    /// Landscape take: the watermark sits inside the take region at the iPhone's share of its width, and the
    /// draft becomes a 720 x 1560 portrait video cut from the window.
    func testFakeRecordingMakesPortraitDraft() {
        startStage(["--uitest-fake-recorder"])
        rotate(.landscapeLeft)
        XCTAssertTrue(waitForStage("chrome", "rails"), probe("stage-layout-probe"))
        let stop = startFakeTake()
        Thread.sleep(forTimeInterval: 0.5)
        guard let take = stageRect("take"), let mark = stageRect("wm") else {
            return XCTFail("no take or watermark in \(probe("stage-layout-probe"))")
        }
        XCTAssertTrue(take.insetBy(dx: -1, dy: -1).contains(mark), "the watermark \(mark) lies inside the take \(take)")
        XCTAssertEqual(mark.width, 140 * take.width / 390, accuracy: 1, "the watermark's share of the take")
        Thread.sleep(forTimeInterval: 1.5)
        stop.tap()
        XCTAssertTrue(app.navigationBars["Review take"].waitForExistence(timeout: 30), "the review opens")
        XCTAssertTrue(element("finishing-take").waitForNonExistence(timeout: 120), "the take is finished")
        let readout = element("take-capture-readout")
        XCTAssertTrue(readout.waitForExistence(timeout: 10), "take-capture-readout")
        XCTAssertTrue(readout.label.contains("match=window"), readout.label)
        XCTAssertTrue(readout.label.contains("final=720x1560"), readout.label)
    }

    /// The review opens at once while the take is finishing; export waits, Rename does not. A reframe that fails
    /// twice leaves an ordinary draft holding the whole capture.
    func testFinishingTakeNeverBlocks() {
        // Portrait: the whole iPad window is wider than 9:16, so its take is reframed too.
        startStage(["--uitest-fake-recorder", "--uitest-reframe=hold"])
        var stop = startFakeTake()
        Thread.sleep(forTimeInterval: 1)
        stop.tap()
        XCTAssertTrue(app.navigationBars["Review take"].waitForExistence(timeout: 30), "the review opens")
        XCTAssertTrue(element("finishing-take").waitForExistence(timeout: 5), "Finishing take")
        XCTAssertTrue(exportButton.waitForExistence(timeout: 5), "Save to Photos")
        XCTAssertFalse(exportButton.isEnabled, "export waits for the finished take")
        tap("rename-private-draft")
        let name = element("private-draft-name")
        XCTAssertTrue(name.waitForExistence(timeout: 5), "the name sheet")
        name.tap()
        name.typeText("Held take")
        app.navigationBars["Private draft name"].buttons["Save"].tap()
        XCTAssertTrue(app.staticTexts["Held take"].waitForExistence(timeout: 5), "Rename works while finishing")
        tap("uitest-release-reframe")
        XCTAssertTrue(element("finishing-take").waitForNonExistence(timeout: 120), "the take is finished")
        XCTAssertTrue(waitForEnabled(exportButton, true, timeout: 20), "export is enabled once finished")

        // Fail twice: once when the take is complete, once when the draft is opened again.
        startStage(["--uitest-fake-recorder", "--uitest-reframe=fail"])
        stop = startFakeTake()
        Thread.sleep(forTimeInterval: 1)
        stop.tap()
        XCTAssertTrue(app.navigationBars["Review take"].waitForExistence(timeout: 30), "the review opens")
        Thread.sleep(forTimeInterval: 1)
        app.navigationBars["Review take"].buttons["Done"].tap()
        tap("close-button")
        let drafts = element("private-drafts-button")
        XCTAssertTrue(drafts.waitForExistence(timeout: 10), "private-drafts-button")
        if !drafts.isHittable { app.swipeUp() }
        drafts.tap()
        openFirstDraft()
        XCTAssertTrue(element("finishing-take").waitForNonExistence(timeout: 30), "the draft does not stay locked")
        XCTAssertTrue(waitForEnabled(exportButton, true, timeout: 20), "export is enabled after the fallback")
        let readout = element("take-capture-readout")
        XCTAssertTrue(readout.waitForExistence(timeout: 10), "take-capture-readout")
        XCTAssertTrue(readout.label.contains("fallback=1"), readout.label)
    }

    /// The software keyboard over Make an instrument does not move or resize the stage.
    func testKeyboardDoesNotMoveStage() {
        launch(["--force-ai-instruments", "-aiInstrumentConsent.v1", "NO"],
               environment: ["HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE": "[]", "HANDSTRUDEL_REMOTE_CONFIG_FIXTURE": "[]"])
        tap("start-button", timeout: 10)
        XCTAssertTrue(element("close-button").waitForExistence(timeout: 10), "the stage")
        rotate(.landscapeLeft)
        XCTAssertTrue(waitForStage("chrome", "rails"), probe("stage-layout-probe"))
        tap("make-instrument-button")
        let consent = element("ai-consent-accept")
        if consent.waitForExistence(timeout: 3) { consent.tap() }
        let field = element("ai-prompt-field")
        XCTAssertTrue(field.waitForExistence(timeout: 5), "ai-prompt-field")
        let before = stageField("canvas")
        field.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "a software keyboard")
        field.typeText("drums")
        Thread.sleep(forTimeInterval: 0.6)
        XCTAssertEqual(stageField("canvas"), before, "the canvas does not move under the keyboard")
        XCTAssertTrue(field.isHittable, "ai-prompt-field above the keyboard")
        XCTAssertTrue(element("ai-make-button").isHittable, "ai-make-button above the keyboard")
    }

    /// Taps the corner of the window farthest from the given element, which closes the popover it is in.
    func tapOutside(_ element: XCUIElement) {
        let window = app.windows.firstMatch.frame
        let frame = element.frame
        let x: CGFloat = frame.midX > window.midX ? 0.03 : 0.97
        let y: CGFloat = frame.midY > window.midY ? 0.08 : 0.95
        app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// 1.0.3 Save audio in the iPad review: it sits in the action row, enables once the take loads, and opens the
    /// Files exporter (only checked for appearing, as in the iPhone test).
    func testReviewSaveAudioOpensFilesExporter() throws {
        guard let fixtureDirectory else { throw XCTSkip("Needs HANDSTRUDEL_FIXTURE_DIR.") }
        launch(["--uitest-open=review", "--uitest-ai-songs=off"],
               environment: ["HANDSTRUDEL_TEST_CLIP": fixtureDirectory + "/phone-clip.mp4"])
        let editorBar = app.navigationBars["Review take"]
        XCTAssertTrue(editorBar.waitForExistence(timeout: 15), "the review opens")
        let save = app.buttons["draft.saveAudio"]
        XCTAssertTrue(save.waitForExistence(timeout: 5), "Save audio")
        XCTAssertTrue(app.buttons["Save to Photos"].exists, "Save audio sits beside Save to Photos")
        XCTAssertTrue(waitForEnabled(save, true, timeout: 20), "Save audio is enabled once the take is loaded")
        save.tap()

        // The picker runs out of process: any of its buttons, or the review being covered once the export has
        // finished, shows it opened.
        let picker = [app.buttons["Cancel"], app.buttons["Move"], app.buttons["Save"]]
        let failure = app.alerts["Couldn't save audio"]
        let progress = element("draft-export-progress")
        let deadline = Date().addingTimeInterval(30)
        var pickerShown = false
        while Date() < deadline {
            if failure.exists { break }
            if picker.contains(where: \.exists) || (!progress.exists && editorBar.exists && !editorBar.isHittable
                                                     && app.alerts.count == 0) {
                pickerShown = true
                break
            }
            Thread.sleep(forTimeInterval: 0.5)
        }
        XCTAssertFalse(failure.exists, failure.exists ? failure.staticTexts.allElementsBoundByIndex.map(\.label).joined(separator: " ") : "")
        XCTAssertTrue(pickerShown, "Save audio presents the Files exporter")
        XCTAssertEqual(app.state, .runningForeground, "still in the app")
    }

    /// Share video and Delete from the review open and close without leaving the app.
    func testStageSharesAndDialogs() throws {
        guard let fixtureDirectory else { throw XCTSkip("Needs HANDSTRUDEL_FIXTURE_DIR.") }
        launch(["--uitest-open=review"], environment: ["HANDSTRUDEL_TEST_CLIP": fixtureDirectory + "/phone-clip.mp4"])
        XCTAssertTrue(app.navigationBars["Review take"].waitForExistence(timeout: 15), "the review opens")
        let share = app.buttons["Share"].firstMatch
        XCTAssertTrue(share.waitForExistence(timeout: 5), "Share")
        XCTAssertTrue(waitForEnabled(share, true, timeout: 20), "Share is enabled once the take is loaded")
        share.tap()
        let shareVideo = app.buttons["Share video"].firstMatch
        XCTAssertTrue(shareVideo.waitForExistence(timeout: 5), "Share video")
        shareVideo.tap()
        let activity = app.otherElements["ActivityListView"].firstMatch
        let activityBar = app.navigationBars["UIActivityContentView"].firstMatch
        let deadline = Date().addingTimeInterval(20)
        while !activity.exists && !activityBar.exists && Date() < deadline { Thread.sleep(forTimeInterval: 0.3) }
        XCTAssertTrue(activity.exists || activityBar.exists, "the activity view opens")
        // The activity view is a popover pointing at Share (section 4.4): a tap in the window's corner farthest
        // from it closes it. Its Close button, a tap above both sheets and a swipe down remain as fallbacks.
        let activityShown = { activity.exists || activityBar.exists }
        if activityShown() { tapOutside(activity.exists ? activity : activityBar) }
        let close = app.buttons["Close"].firstMatch
        if activityShown(), close.exists { close.tap() }
        if activityShown(), !activity.waitForNonExistence(timeout: 2) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.02)).tap()
        }
        if activityShown(), !activity.waitForNonExistence(timeout: 2) {
            (activity.exists ? activity : activityBar).swipeDown(velocity: .fast)
        }
        let closeDeadline = Date().addingTimeInterval(8)
        while activityShown() && Date() < closeDeadline { Thread.sleep(forTimeInterval: 0.3) }
        XCTAssertFalse(activityShown(), "the activity view closes")
        XCTAssertEqual(app.state, .runningForeground, "still in the app after Share")

        app.buttons["Delete draft"].firstMatch.tap()
        let title = app.staticTexts["Delete this private draft?"].firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 5), "the delete dialog")
        // On iPad the dialog is a popover on the Delete button, with no Cancel: tap away from it.
        let cancel = app.buttons["Cancel"].firstMatch
        if cancel.exists { cancel.tap() } else { tapOutside(title) }
        XCTAssertTrue(title.waitForNonExistence(timeout: 5), "Cancel closes the dialog")
        XCTAssertTrue(app.navigationBars["Review take"].exists, "the draft is kept")
        XCTAssertEqual(app.state, .runningForeground, "still in the app after Delete")
    }
}
