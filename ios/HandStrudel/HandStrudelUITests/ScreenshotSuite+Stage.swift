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

    /// The stage in a test window of the given size (iPad only: an iPhone screen is smaller than most of them).
    func stageInWindow(_ size: String, name: String) throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Window sizes are an iPad screen.")
        launch(["--uitest-window=\(size)"])
        guard startSession() else { return }
        shot(name)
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

    // MARK: - Window sizes (iPad): bars, condensed bar, rails with More, wide rails

    func test35_StageWindow375() throws { try stageInWindow("375x812", name: "Stage-Scale-W375") }

    func test36_StageWindow320() throws { try stageInWindow("320x700", name: "Stage-Scale-W320") }

    func test37_StageWindow700() throws { try stageInWindow("700x900", name: "Stage-Scale-W700") }

    func test38_StageWindow720Short() throws { try stageInWindow("720x540", name: "Stage-Scale-W720") }

    func test39_StageWindow1000() throws { try stageInWindow("1000x744", name: "Stage-Scale-W1000") }
}
