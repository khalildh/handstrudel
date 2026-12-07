import UIKit
import XCTest

// Owner: stage. Screens of the stage, the settings panel, recording, review and drafts.
// Add one test method per screen here, named `test3N_<Screen>` (methods run in name order; `ScreenshotSuite.swift`
// itself is frozen). A method launches the app with `launch(...)`, walks to the screen with `tap` and `expect`,
// and calls `shot("<Screen-Name>")`. CI publishes the picture as `<Screen-Name>__<device>__<orientation>.jpg`.
// How to read the published pictures: docs/ipad-native.md, "Screenshots".

extension ScreenshotSuite {
    // MARK: - Helpers of the stage screens

    /// Taps the stage's Presets button; under 375 pt it is inside the condensed bar's More menu.
    @discardableResult
    func openStagePresets(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let presets = element("studio-presets-button")
        if !presets.waitForExistence(timeout: 3) {
            let more = element("stage-top-more")
            if more.waitForExistence(timeout: 2) { more.tap() }
        }
        return tap(element("studio-presets-button"), "studio-presets-button", file: file, line: line)
    }

    /// Starts a session and opens the Play section with the other modes shown, leaving settings open.
    @discardableResult
    func revealMode(_ identifier: String, file: StaticString = #filePath, line: UInt = #line) -> XCUIElement? {
        guard startSession(file: file, line: line), openStageSettings("play", file: file, line: line) else { return nil }
        let disclosure = app.buttons["music-other-modes"].firstMatch
        revealInStageSettings(disclosure)
        if !element("mode-melodic").exists, disclosure.exists { disclosure.tap() }
        let mode = element(identifier)
        guard expect(mode, identifier, timeout: 4, file: file, line: line) else { return nil }
        revealInStageSettings(mode)
        return mode
    }

    /// The stage in a test window of the given size, taken in the one orientation the window fits in
    /// (docs/ipad-native.md, 6.2). iPad only: an iPhone screen is smaller than the windows.
    func stageInWindow(_ size: String, name: String, landscape: Bool, mode: String? = nil) throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Window sizes are an iPad screen.")
        try XCTSkipUnless(wantsLandscape == landscape, "\(name) is taken in \(landscape ? "landscape" : "portrait") only.")
        launch(["--uitest-window=\(size)"])
        let wanted = size.split(separator: "x").compactMap { Double($0) }
        let screen = app.windows.firstMatch.frame.size
        try XCTSkipUnless(wanted.count == 2 && wanted[0] <= screen.width + 1 && wanted[1] <= screen.height + 1,
                          "A \(size) window does not fit on a \(screen) screen.")
        if let mode {
            guard startSession(mode: mode) else { return }
        } else {
            guard startSession() else { return }
        }
        shot(name)
    }

    /// Taps record and waits until the take is running (the count-in is over). Needs `--uitest-fake-recorder`.
    @discardableResult
    func startFakeTake(file: StaticString = #filePath, line: UInt = #line) -> XCUIElement? {
        guard tap(element("record-button"), "record-button", file: file, line: line) else { return nil }
        let stop = app.buttons.matching(NSPredicate(format: "identifier == 'record-button' AND label == 'Stop recording'"))
            .firstMatch
        guard expect(stop, "the take after the count-in", timeout: 20, file: file, line: line) else { return nil }
        return stop
    }

    // MARK: - Wheels and lanes

    func test27_StageSplit() {
        launch()
        guard startSession(mode: "mode-splitChordMelody") else { return }
        shot("Stage-Split")
    }

    func test28_StageRadial() {
        launch()
        guard startSession(mode: "mode-radialChordMelody") else { return }
        shot("Stage-Radial")
    }

    func test29_StageChordMelody() {
        launch()
        guard startSession(mode: "mode-chordMelody") else { return }
        shot("Stage-Chord-Melody")
    }

    // MARK: - Settings: the inline panel in regular width, the sheet on iPhone

    func test30_StageSettingsMixCapture() {
        launch()
        guard startSession(), openStageSettings("mix") else { return }
        shot("Stage-Settings-Mix")
        guard selectStageSettings("capture") else { return }
        shot("Stage-Settings-Capture")
    }

    func test31_StageSettingsScalePicker() {
        launch()
        guard startSession(), openStageSettings("sound") else { return }
        guard tap(element("scale-picker"), "scale-picker") else { return }
        guard expect(element("create-custom-scale"), "the scale picker") else { return }
        shot("Stage-Settings-Scale-Picker")
    }

    // MARK: - Presets and Loops opened from the stage

    func test32_StagePresets() {
        launch()
        guard startSession(), openStagePresets() else { return }
        guard expect(app.navigationBars["Presets"], "Presets") else { return }
        shot("Stage-Presets")
    }

    func test33_StageLoops() {
        launch()
        guard startSession(), tap(element("stage-loop-shelf"), "stage-loop-shelf") else { return }
        shot("Stage-Loops", settle: 1.5)
    }

    // MARK: - Learn

    func test34_StageLearn() {
        launch()
        guard let mode = revealMode("mode-learn") else { return }
        mode.tap()
        let song = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'song-'")).firstMatch
        guard expect(song, "the Learn song picker") else { return }
        shot("Learn-Picker")
        song.tap()
        // Starting a lesson closes the picker and the settings (sheet or inline panel).
        guard expect(element("close-button"), "the stage") else { return }
        _ = element("music-settings-done").waitForNonExistence(timeout: 5)
        shot("Stage-Learn", settle: 1.5)
    }

    // MARK: - Window sizes (iPad, 6.2): compact, condensed bar, bars, bars beside the canvas, rails with More

    func test35_StageWindow375() throws { try stageInWindow("375x812", name: "Stage-Scale-W375", landscape: false) }

    func test35a_StageWindow320() throws { try stageInWindow("320x480", name: "Stage-Scale-W320", landscape: false) }

    func test35b_StageWindow700() throws { try stageInWindow("700x600", name: "Stage-Scale-W700", landscape: false) }

    func test35c_StageWindow720() throws { try stageInWindow("700x720", name: "Stage-Scale-W720", landscape: false) }

    func test35d_StageWindow1000() throws { try stageInWindow("1000x480", name: "Stage-Scale-W1000", landscape: true) }

    /// Spec 6.2: the Grid lanes in a 375 pt Split View window (phone layout).
    func test35e_StageGridWindow375() throws {
        try stageInWindow("375x812", name: "W375-Stage-Grid", landscape: false, mode: "mode-grid")
    }

    // TODO(social): S19 Stage-Instrument-Surface starts from S11 (My instruments opened with the instrument
    // fixture through HANDSTRUDEL_TEST_OPEN_FILE). Stage adds the shot here once that fixture is in Tools/fixtures.

    // MARK: - Recording and drafts (these leave drafts behind, so they come after the stage screens)

    /// A take running, with the take region and the watermark (`--uitest-fake-recorder`: ReplayKit does not record
    /// in the simulator). The take becomes a draft: then Private drafts, and the rename sheet of the draft.
    /// One launch for the three, to keep the job inside its time limit.
    func test36_RecordingAndDrafts() {
        launch(["--uitest-fake-recorder"])
        guard startSession(), let stop = startFakeTake() else { return }
        shot("Recording")
        stop.tap()
        let review = app.navigationBars["Review take"]
        guard expect(review, "the review", timeout: 30) else { return }
        review.buttons["Done"].tap()
        guard tap(element("close-button"), "close-button") else { return }
        let drafts = element("private-drafts-button")
        guard expect(drafts, "private-drafts-button") else { return }
        if !drafts.isHittable { app.swipeUp() }
        drafts.tap()
        guard expect(app.navigationBars["Private drafts"], "Private drafts") else { return }
        let row = element("private-draft-row")
        guard expect(row, "a draft in the list") else { return }
        shot("Drafts")
        row.tap()
        guard tap(element("rename-private-draft"), "rename-private-draft") else { return }
        guard expect(element("private-draft-name"), "the name field") else { return }
        shot("Draft-Rename")
    }

    /// iPad only: the review opens at once while the take is still becoming a portrait video.
    func test37_FinishingTake() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Only an iPad take is reframed.")
        launch(["--uitest-fake-recorder", "--uitest-reframe=hold"])
        guard startSession(), let stop = startFakeTake() else { return }
        Thread.sleep(forTimeInterval: 2)
        stop.tap()
        guard expect(element("finishing-take"), "Finishing take", timeout: 20) else { return }
        shot("Finishing-Take")
        // Not waited for: the next launch finishes the take in the background.
        let release = element("uitest-release-reframe")
        if release.exists { release.tap() }
    }
}
