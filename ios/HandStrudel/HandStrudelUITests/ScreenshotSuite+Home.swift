import UIKit
import XCTest

// Owner: home. Screens of Music home, the store, pickers, loops, presets and the shell.
// Methods run in name order on one simulator: test16 to test19 run on a clean app before the stage screens,
// test90 to test99 after the account screens (a draft exists and the fixture account is signed in by then).
// How to read the published pictures: docs/ipad-native.md, "Screenshots".

extension ScreenshotSuite {
    /// "Change sound": the sheet on a phone; in regular width it brings the inline settings into view.
    @discardableResult
    func openSoundSettings(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(app.buttons["Change sound"], "Change sound", file: file, line: line) else { return false }
        return expect(element("sounds-instrument"), "the sound settings", file: file, line: line)
    }

    /// Closes the picker whose navigation bar has this title, by its Done button (a popover ignores the
    /// rest of the screen, so tapping elsewhere is not used).
    func closePicker(_ title: String) {
        let done = app.navigationBars[title].buttons["Done"]
        if done.waitForExistence(timeout: 3) { done.tap() }
        _ = element("sounds-instrument").waitForExistence(timeout: 3)
    }

    func test16_Pickers() {
        launch()
        guard openSoundSettings() else { return }
        element("sounds-instrument").tap()
        guard expect(app.navigationBars["Instrument"], "the instrument picker") else { return }
        shot("Instrument-Picker")
        closePicker("Instrument")
        guard tap(element("sounds-progression"), "sounds-progression") else { return }
        guard expect(app.navigationBars["Chord Progression"], "the progression picker") else { return }
        shot("Progression-Picker")
    }

    /// A Pro instrument without Pro opens the unlock screen above the picker.
    func test17_Paywall() {
        launch(["--uitest-store-state=none"])
        guard openSoundSettings() else { return }
        element("sounds-instrument").tap()
        guard expect(app.navigationBars["Instrument"], "the instrument picker") else { return }
        guard tap(app.buttons["Piano"].firstMatch, "the Piano category") else { return }
        guard tap(element("instrument-bright_piano"), "a Pro instrument") else { return }
        guard expect(element("store-headline"), "the unlock screen") else { return }
        shot("Paywall")
    }

    func test18_CustomScaleEditor() {
        launch(["--uitest-pro-scales"])
        guard openSoundSettings() else { return }
        guard tap(element("scale-picker"), "scale-picker") else { return }
        guard tap(element("create-custom-scale"), "create-custom-scale") else { return }
        guard expect(element("custom-scale-name"), "the custom scale editor") else { return }
        shot("Custom-Scale-Editor")
    }

    /// The Store as Music home opens it ("Store..." in the app menu).
    func test19_StoreSheet() {
        launch(["--uitest-open=store", "--uitest-store-state=none"])
        guard expect(element("store-headline"), "the store") else { return }
        shot("Store-Sheet")
    }

    /// The loop shelf with one captured loop, then its delete dialog anchored to the row's actions button.
    func test90_LoopsWithLoop() throws {
        let clip = FileManager.default.temporaryDirectory.appendingPathComponent("shot-loop-\(UUID().uuidString).wav")
        try Self.sineWAV(seconds: 2).write(to: clip)
        launch(environment: ["HANDSTRUDEL_TEST_LOOP_CLIP": clip.path,
                             "HANDSTRUDEL_TEST_LOOP_ID": "6F1C2A10-0000-4000-8000-00000000A001"])
        let loops = element("music-loop-shelf")
        guard expect(loops, "music-loop-shelf") else { return }
        if !loops.isHittable { app.swipeUp() }
        loops.tap()
        let actions = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Actions for'")).firstMatch
        guard expect(actions, "the loop row") else { return }
        shot("Loops-With-Loop")
        actions.tap()
        guard tap(app.buttons["Delete"].firstMatch, "Delete in the loop menu") else { return }
        guard expect(app.staticTexts["Delete this loop?"].firstMatch, "the delete dialog") else { return }
        shot("Loops-Delete-Dialog")
    }

    func test91_MusicHomeXLText() {
        launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
        guard expect(element("start-button"), "Music home") else { return }
        shot("Music-Home-XL-Text")
    }

    func test92_UpdateBanner() {
        // A fresh version each run, since dismissing the banner is remembered per version.
        let version = "99.0.\(Int.random(in: 1...999_999))"
        launch(["--reset-remote-content"], environment: [
            "HANDSTRUDEL_REMOTE_CONFIG_FIXTURE": """
            [{"id":1,"key":"update.recommended_version","value":"\(version)","rollout_percent":100,"priority":0}]
            """,
            "HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE": "[]",
        ])
        guard expect(element("update-banner"), "the update banner", timeout: 10) else { return }
        shot("Update-Banner")
    }

    /// Launch arguments and environment that drop the remote config cached by test92 and test93 and serve an
    /// empty one, so the update banner or blocker of those tests does not cover the screens after them.
    static let noRemoteUpdate: (arguments: [String], environment: [String: String]) = (
        ["--reset-remote-content"],
        ["HANDSTRUDEL_REMOTE_CONFIG_FIXTURE": "[]", "HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE": "[]"]
    )

    func test93_UpdateRequired() {
        launch(["--reset-remote-content"], environment: [
            "HANDSTRUDEL_REMOTE_CONFIG_FIXTURE": """
            [{"id":1,"key":"update.minimum_version","value":"99.0","rollout_percent":100,"priority":0}]
            """,
            "HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE": "[]",
        ])
        guard expect(element("update-required"), "the update blocker", timeout: 10) else { return }
        shot("Update-Required")
        // Leave the app as the next screens expect it: no blocker.
        launch(Self.noRemoteUpdate.arguments, environment: Self.noRemoteUpdate.environment)
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home without the blocker")
    }

    /// Make an instrument on the stage (the panel is home's; its slot on the canvas is the stage's).
    func test94_MakeInstrument() {
        launch(["--force-ai-instruments", "--reset-studio-input", "--uitest-camera-denied"] + Self.noRemoteUpdate.arguments,
               environment: Self.noRemoteUpdate.environment)
        guard startSession() else { return }
        guard tap(element("make-instrument-button"), "make-instrument-button") else { return }
        guard expect(element("make-instrument-panel"), "the make-an-instrument panel") else { return }
        shot("Make-Instrument", settle: 1.5)
    }

    func test95_UsageAnalytics() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-account"), "tab-account") else { return }
        XCTAssertTrue(app.openAccountSetting("Usage Analytics"), "Usage Analytics in Account settings")
        guard expect(app.navigationBars["Usage Analytics"], "Usage Analytics") else { return }
        shot("Usage-Analytics")
    }

    /// Music home in the narrow windows of Split View and Slide Over (iPad only: the window hook frames the
    /// app inside the real window).
    func test96_NarrowWindows() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Window sizes are an iPad matter.")
        launch(["--uitest-window=375x812"] + Self.noRemoteUpdate.arguments, environment: Self.noRemoteUpdate.environment)
        guard expect(element("start-button"), "Music home in a 375 pt window") else { return }
        shot("W375-Music-Home")
        launch(["--uitest-window=320x480"] + Self.noRemoteUpdate.arguments, environment: Self.noRemoteUpdate.environment)
        guard expect(element("start-button"), "Music home in a 320 x 480 window") else { return }
        shot("W320-Music-Home")
        launch(["--uitest-window=700x600"] + Self.noRemoteUpdate.arguments, environment: Self.noRemoteUpdate.environment)
        guard expect(element("start-button"), "Music home in a 700 x 600 window") else { return }
        shot("W700-Music-Home")
    }

    /// "Today's sound" on Music home: in the trailing column in wide, above the carousel elsewhere.
    /// Needs `node scripts/daily-sound-ui-fixture.mjs` and HANDSTRUDEL_DAILY_FIXTURE_URL (passed to the runner
    /// as TEST_RUNNER_HANDSTRUDEL_DAILY_FIXTURE_URL); Tools/screenshot_pass.sh starts that server on the next port.
    func test97_DailySoundCard() throws {
        guard let endpoint = ProcessInfo.processInfo.environment["HANDSTRUDEL_DAILY_FIXTURE_URL"] else {
            throw XCTSkip("Needs scripts/daily-sound-ui-fixture.mjs (HANDSTRUDEL_DAILY_FIXTURE_URL).")
        }
        var environment = Self.noRemoteUpdate.environment
        for name in ["SUPABASE_URL", "MEDIA_BASE_URL", "CLIP_MEDIA_BASE_URL"] { environment[name] = endpoint }
        environment["SUPABASE_ANON_KEY"] = "daily-fixture-key"
        launch(Self.noRemoteUpdate.arguments, environment: environment)
        guard expect(element("daily-sound-card"), "the daily sound card", timeout: 10) else { return }
        shot("Daily-Sound-Card")
    }

    /// AI songs (release/1.0.3) on the in-process fake: the library from Music home's shortcut or tile, then
    /// a ready song. Added by the integrator so the feature has iPad pictures too.
    func test98_AISongs() {
        launch(["--uitest-ai-songs=library"] + Self.noRemoteUpdate.arguments, environment: Self.noRemoteUpdate.environment)
        let shortcut = element("music-ai-songs")
        guard expect(shortcut, "the AI songs shortcut", timeout: 15) else { return }
        var tries = 0
        while !shortcut.isHittable && tries < 6 {
            app.swipeUp()
            tries += 1
        }
        shortcut.tap()
        let row = element("ai-song-library-row-0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")
        guard expect(row, "the ready AI song in the library", timeout: 10) else { return }
        shot("AI-Songs-Library")
        row.tap()
        guard expect(element("ai-song-label"), "the AI song screen", timeout: 10) else { return }
        shot("AI-Song")
    }

    /// One mono 16-bit 44.1 kHz WAV of a quiet A4, for the loop shelf fixture.
    static func sineWAV(seconds: Double) -> Data {
        let rate = 44_100
        let frames = Int(Double(rate) * seconds)
        var samples = Data(capacity: frames * 2)
        for frame in 0..<frames {
            let value = Int16(sin(2 * Double.pi * 440 * Double(frame) / Double(rate)) * 6000)
            withUnsafeBytes(of: value.littleEndian) { samples.append(contentsOf: $0) }
        }
        var data = Data()
        func append<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        data.append(contentsOf: Array("RIFF".utf8))
        append(UInt32(36 + samples.count))
        data.append(contentsOf: Array("WAVEfmt ".utf8))
        append(UInt32(16))
        append(UInt16(1))           // PCM
        append(UInt16(1))           // mono
        append(UInt32(rate))
        append(UInt32(rate * 2))    // bytes per second
        append(UInt16(2))           // block align
        append(UInt16(16))          // bits per sample
        data.append(contentsOf: Array("data".utf8))
        append(UInt32(samples.count))
        data.append(samples)
        return data
    }
}
