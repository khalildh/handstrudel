import UIKit
import XCTest

/// Full-screen screenshots of the key screens, for people and agents to look at.
///
/// CI ("Screenshots" job in `.github/workflows/ios.yml`) runs this suite once per device and
/// orientation and publishes the images to the branch `ci-screens/<source branch, / as ->`.
/// How to add a screen and how to read the images: `docs/ipad-native.md`, "Screenshots".
///
/// Rules for this file:
/// - One `test…` method per launch. A method may take several shots along one path.
/// - Methods run in name order and share one simulator, so anything that leaves state behind
///   (a draft, a signed-in account) has a higher number than the screens that need a clean app.
/// - Workstreams add their own screens in `ScreenshotSuite+Stage.swift`, `+Social.swift` and
///   `+Home.swift`, never here.
final class ScreenshotSuite: XCTestCase {
    var app: XCUIApplication!

    var environment: [String: String] { ProcessInfo.processInfo.environment }
    /// Address of `scripts/notification-ui-fixture.mjs`, when CI started it.
    var fixtureURL: String? { environment["HANDSTRUDEL_FIXTURE_URL"] }
    /// Folder with the committed fixtures (`ios/HandStrudel/Tools/fixtures`), as a host path.
    var fixtureDirectory: String? { environment["HANDSTRUDEL_FIXTURE_DIR"] }
    var wantsLandscape: Bool { environment["HANDSTRUDEL_SHOT_ORIENTATION"] == "landscape" }

    override func setUp() {
        continueAfterFailure = true
        XCUIDevice.shared.orientation = wantsLandscape ? .landscapeLeft : .portrait
        app = XCUIApplication()
    }

    override class func tearDown() {
        XCUIDevice.shared.orientation = .portrait
        super.tearDown()
    }

    // MARK: - Helpers (shared with the workstream extensions)

    func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    /// Launches the app the way every shot needs it: UI-test mode, no purchases, no real network.
    /// With `fixture: true` the app talks to the local fixture server instead of an unreachable address.
    func launch(_ arguments: [String] = [], environment extra: [String: String] = [:],
                fixture: Bool = false, seenOnboarding: Bool = true) {
        var all = ["--uitesting"] + arguments
        if seenOnboarding { all += ["-hasSeenOnboarding", "YES"] }
        app.launchArguments = all
        app.launchEnvironment["HANDSTRUDEL_DISABLE_REVENUECAT"] = "1"
        if fixture, let fixtureURL {
            app.launchEnvironment["SUPABASE_URL"] = fixtureURL
            app.launchEnvironment["SUPABASE_ANON_KEY"] = "notification-fixture-key"
            app.launchEnvironment["MEDIA_BASE_URL"] = fixtureURL
        } else {
            app.launchEnvironment["SUPABASE_URL"] = "http://127.0.0.1:1"
            app.launchEnvironment["SUPABASE_ANON_KEY"] = "offline-ui-smoke"
            app.launchEnvironment["MEDIA_BASE_URL"] = "http://127.0.0.1:1"
        }
        for (key, value) in extra { app.launchEnvironment[key] = value }
        app.launch()
    }

    /// Waits for an element and records a failure when it does not appear. Returns whether it did.
    @discardableResult
    func expect(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 8,
                file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let found = element.waitForExistence(timeout: timeout)
        XCTAssertTrue(found, "\(what) did not appear", file: file, line: line)
        return found
    }

    /// Waits, taps, and records a failure when the element is missing. Returns whether it tapped.
    @discardableResult
    func tap(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 8,
             file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard expect(element, what, timeout: timeout, file: file, line: line) else { return false }
        element.tap()
        return true
    }

    /// Takes one full-screen screenshot. `name` becomes the published file name, so use
    /// letters, digits and single hyphens only (for example "Stage-Grid").
    func shot(_ name: String, settle: TimeInterval = 0.8) {
        Thread.sleep(forTimeInterval: settle)
        let image = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: image)
        attachment.name = "SHOT-\(name)"
        attachment.lifetime = .keepAlways
        add(attachment)
        // Also written straight to the host, so publishing does not depend on the result bundle format.
        if let directory = environment["HANDSTRUDEL_SCREENSHOT_DIR"] {
            let folder = URL(fileURLWithPath: directory, isDirectory: true)
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try? image.pngRepresentation.write(to: folder.appendingPathComponent("\(name).png"))
        }
    }

    /// Music home, then a running session (no camera and no audio in UI-test mode).
    @discardableResult
    func startSession(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(element("start-button"), "start-button", file: file, line: line) else { return false }
        return expect(element("close-button"), "the stage", file: file, line: line)
    }

    /// Opens Music settings on the stage and selects one of its sections: sound, play, mix, capture.
    @discardableResult
    func openStageSettings(_ section: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(element("settings-button"), "settings-button", file: file, line: line) else { return false }
        return selectStageSettings(section, file: file, line: line)
    }

    @discardableResult
    func selectStageSettings(_ section: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let tab = app.buttons["music-settings-\(section)"]
        guard expect(tab, "music-settings-\(section)", file: file, line: line) else { return false }
        if !tab.isSelected { tab.tap() }
        return true
    }

    func closeStageSettings() {
        let done = app.buttons["music-settings-done"]
        if done.waitForExistence(timeout: 5) { done.tap() }
        _ = element("settings-button").waitForExistence(timeout: 5)
    }

    /// Scrolls Music settings until `item` can be tapped.
    func revealInStageSettings(_ item: XCUIElement) {
        let scroll = app.scrollViews["music-settings-scroll"].firstMatch
        guard scroll.waitForExistence(timeout: 5) else { return }
        for _ in 0..<6 where !item.isHittable { scroll.swipeUp() }
    }

    /// Starts a session and switches it to a mode from the Play section ("mode-grid", "mode-drums", ...).
    @discardableResult
    func startSession(mode identifier: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard startSession(file: file, line: line), openStageSettings("play", file: file, line: line) else { return false }
        let disclosure = app.buttons["music-other-modes"].firstMatch
        revealInStageSettings(disclosure)
        if !element("mode-melodic").exists, disclosure.exists { disclosure.tap() }
        let mode = element(identifier)
        guard expect(mode, identifier, timeout: 4, file: file, line: line) else { return false }
        revealInStageSettings(mode)
        mode.tap()
        closeStageSettings()
        return true
    }

    /// Account tab, signed in as the fixture's profile. Needs `launch(fixture: true)`.
    @discardableResult
    func signInToFixtureProfile(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(element("tab-account"), "tab-account", file: file, line: line) else { return false }
        let prompt = app.buttons["Sign in"]
        if prompt.waitForExistence(timeout: 3) {
            prompt.tap()
            let email = app.textFields["you@example.com"]
            guard expect(email, "the email field", file: file, line: line) else { return false }
            email.tap()
            email.typeText("profile@example.test")
            app.buttons["Email me a code"].tap()
            let code = app.textFields["6-digit code"]
            guard expect(code, "the code field", file: file, line: line) else { return false }
            code.tap()
            code.typeText("123456")
            app.buttons["verify-sign-in-code"].tap()
        }
        return expect(app.buttons["Edit profile"], "the signed-in account", timeout: 15, file: file, line: line)
    }

    func requireFixture() throws {
        if fixtureURL == nil { throw XCTSkip("Needs scripts/notification-ui-fixture.mjs (HANDSTRUDEL_FIXTURE_URL).") }
    }

    // MARK: - Music home

    func test10_MusicHome() {
        launch()
        guard expect(element("start-button"), "Music home") else { return }
        shot("Music-Home")
    }

    func test11_ChangeSound() {
        launch()
        guard tap(app.buttons["Change sound"], "Change sound") else { return }
        guard expect(app.staticTexts["Instrument"], "the sound sheet") else { return }
        shot("Change-Sound")
        guard tap(element("scale-picker"), "scale-picker") else { return }
        guard expect(element("create-custom-scale"), "the scale picker") else { return }
        shot("Scale-Picker")
    }

    func test12_Appearance() {
        launch()
        guard tap(element("music-appearance"), "music-appearance") else { return }
        guard expect(app.buttons["theme-volt"], "the appearance picker") else { return }
        shot("Appearance")
    }

    func test13_DraftsEmpty() {
        launch()
        let drafts = element("private-drafts-button")
        guard expect(drafts, "private-drafts-button") else { return }
        if !drafts.isHittable { app.swipeUp() }
        drafts.tap()
        guard expect(app.navigationBars["Private drafts"], "Private drafts") else { return }
        shot("Drafts-Empty")
    }

    func test14_Presets() {
        launch()
        let presets = element("music-presets-button")
        guard expect(presets, "music-presets-button") else { return }
        if !presets.isHittable { app.swipeUp() }
        presets.tap()
        guard expect(app.navigationBars["Presets"], "Presets") else { return }
        shot("Presets")
    }

    func test15_Loops() {
        launch()
        let loops = element("music-loop-shelf")
        guard expect(loops, "music-loop-shelf") else { return }
        if !loops.isHittable { app.swipeUp() }
        loops.tap()
        shot("Loops", settle: 1.5)
    }

    // MARK: - Stage

    func test20_StageScale() {
        launch()
        guard startSession() else { return }
        shot("Stage-Scale")
        guard openStageSettings("sound") else { return }
        shot("Stage-Settings-Sound")
        guard selectStageSettings("play") else { return }
        shot("Stage-Settings-Play")
    }

    func test21_StageGrid() {
        launch()
        guard startSession(mode: "mode-grid") else { return }
        shot("Stage-Grid")
    }

    func test22_StageDrums() {
        launch()
        guard startSession(mode: "mode-drums") else { return }
        shot("Stage-Drums")
    }

    /// Scripted hands from the DEBUG `DemoDirector` hold a chord and a note on the Scale wheel.
    func test23_StageHands() throws {
        let script: [String: Any] = [
            "name": "screenshot", "duration": 600, "startDelay": 0.5, "key": "C", "scale": "Major", "progression": "free",
            "left": [["t": 0, "x": 0.27, "y": 0.44, "pinch": 1]],
            "right": [["t": 0, "x": 0.73, "y": 0.44, "pinch": 1]],
        ]
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("shot-hands-\(UUID().uuidString).json")
        try JSONSerialization.data(withJSONObject: script).write(to: url)
        launch(["--reset-studio-input"], environment: ["HANDSTRUDEL_DEMO_SCRIPT": url.path])
        guard expect(element("close-button"), "the demo session", timeout: 20) else { return }
        shot("Stage-Hands", settle: 3)
    }

    func test24_StageOnboarding() {
        launch(["--reset-onboarding", "--reset-studio-input"], seenOnboarding: false)
        guard tap(element("start-button"), "start-button") else { return }
        guard expect(element("onboarding-got-it"), "the first-note coach") else { return }
        shot("Stage-Onboarding")
        element("onboarding-got-it").tap()
    }

    func test25_StageCameraDenied() {
        launch(["--reset-studio-input", "--uitest-camera-denied"])
        guard startSession() else { return }
        shot("Stage-Camera-Denied", settle: 1.5)
    }

    func test26_Store() {
        launch(["--uitest-store-state=none", "--uitest-camera-denied"])
        guard startSession(), tap(element("settings-button"), "settings-button") else { return }
        guard tap(app.buttons["Store"], "Store") else { return }
        guard expect(element("store-headline"), "the store") else { return }
        shot("Store")
    }

    // MARK: - Feed and account (need the fixture server)

    func test40_Feed() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-feed"), "tab-feed") else { return }
        guard expect(app.staticTexts["Evening loop"].firstMatch, "the first clip", timeout: 12) else { return }
        shot("Feed", settle: 1.5)
        guard tap(element("video-comments-button"), "video-comments-button") else { return }
        guard expect(app.staticTexts["Comments"], "comments") else { return }
        shot("Feed-Comments", settle: 1.5)
    }

    func test41_FeedSearch() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-feed"), "tab-feed") else { return }
        guard tap(app.buttons["search-posts"], "search-posts") else { return }
        guard expect(app.navigationBars["Search posts"], "search") else { return }
        shot("Feed-Search")
    }

    func test42_FeedOffline() {
        launch()
        guard tap(element("tab-feed"), "tab-feed") else { return }
        guard expect(app.buttons["feed-options"], "the feed header") else { return }
        // The offline state, not the spinner before it: wait for the error's "Try again" (iPad took longer
        // than the fixed settle time and was shot while still loading).
        expect(app.buttons["Try again"], "the feed's offline error", timeout: 30)
        shot("Feed-Offline", settle: 1)
    }

    func test50_AccountGuest() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-account"), "tab-account") else { return }
        guard expect(app.buttons["Sign in"], "the guest account") else { return }
        shot("Account-Guest")
        app.buttons["Sign in"].tap()
        guard expect(app.textFields["you@example.com"], "the sign-in sheet") else { return }
        shot("Sign-In")
    }

    // MARK: - Screens that leave state behind (keep these last)

    func test70_ReviewTake() throws {
        guard let fixtureDirectory else { throw XCTSkip("Needs HANDSTRUDEL_FIXTURE_DIR.") }
        launch(environment: ["HANDSTRUDEL_TEST_CLIP": fixtureDirectory + "/phone-clip.mp4"])
        guard expect(app.navigationBars["Review take"], "the review sheet", timeout: 12) else { return }
        _ = element("draft-filmstrip").waitForExistence(timeout: 8)
        shot("Review-Take", settle: 1.5)
    }

    func test80_AccountSignedIn() throws {
        try requireFixture()
        launch(fixture: true)
        guard signInToFixtureProfile() else { return }
        shot("Account-Signed-In", settle: 1.5)
        app.buttons["Edit profile"].tap()
        guard expect(app.navigationBars["Edit profile"], "Edit profile") else { return }
        shot("Edit-Profile")
    }
}
