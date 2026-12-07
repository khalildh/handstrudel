import XCTest

/// docs/ai-songs.md 11.2. `--uitest-ai-songs=<scenario>` (DEBUG only) swaps the AI song service
/// for an in-process fake; `off` keeps the real one, pointed here at a closed local port so it
/// can never reach a backend. In `off` and `create` the app writes its own short AAC take and
/// opens it in the draft editor (the simulator can't record one with ReplayKit).
final class AISongUITests: XCTestCase {
    var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchEnvironment["HANDSTRUDEL_DISABLE_REVENUECAT"] = "1"
        // No backend in any of these: the real service fails closed, the fake answers in-process.
        app.launchEnvironment["SUPABASE_URL"] = "http://127.0.0.1:1"
        app.launchEnvironment["SUPABASE_ANON_KEY"] = "offline-ai-songs"
        app.launchEnvironment["MEDIA_BASE_URL"] = "http://127.0.0.1:1"
    }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func launch(_ scenario: String, extra: [String] = []) {
        app.launchArguments = ["--uitesting", "-hasSeenOnboarding", "YES", "--uitest-ai-songs=\(scenario)"] + extra
        app.launch()
    }

    /// The draft editor's AI song button, scrolled into view and enabled.
    private func draftButton() -> XCUIElement {
        let button = element("draft-ai-song")
        XCTAssertTrue(button.waitForExistence(timeout: 20), "the editor shows the AI song button")
        scrollTo(button)
        XCTAssertTrue(waitUntilEnabled(button), "enabled once the take has loaded")
        return button
    }

    private func chooseLofiAndCreate() {
        let lofi = element("ai-song-style-lofi")
        XCTAssertTrue(lofi.waitForExistence(timeout: 10))
        lofi.tap()
        if !waitUntilSelected(lofi, timeout: 5) { lofi.tap() }
        XCTAssertTrue(waitUntilSelected(lofi, timeout: 5), "the tapped style is selected")
        let create = element("ai-song-create")
        scrollTo(create)
        XCTAssertTrue(waitUntilEnabled(create, timeout: 10))
        create.tap()
    }

    private func waitUntilEnabled(_ element: XCUIElement, timeout: TimeInterval = 15) -> Bool {
        let predicate = NSPredicate(format: "exists == true AND enabled == true")
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    private func waitUntilSelected(_ element: XCUIElement, timeout: TimeInterval) -> Bool {
        let predicate = NSPredicate(format: "exists == true AND selected == true")
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    private func scrollTo(_ element: XCUIElement) {
        var tries = 0
        while !element.isHittable && tries < 6 {
            app.swipeUp()
            tries += 1
        }
    }

    /// The fake's call log, shown by a DEBUG-only text under the draft button.
    private func fakeCalls() -> [String] {
        let log = element("ai-song-fake-calls")
        guard log.waitForExistence(timeout: 5) else { return [] }
        let text = log.label.isEmpty ? (log.value as? String ?? "") : log.label
        return text == "-" ? [] : text.split(separator: ",").map(String.init)
    }

    func testAISongsHiddenByDefault() throws {
        launch("off")
        // The draft editor opens on the app's own sample take.
        XCTAssertTrue(element("draft-trim-range").waitForExistence(timeout: 20), "the sample take should open")
        // Give the (failing) status call time to come back.
        _ = element("draft-ai-song").waitForExistence(timeout: 4)
        XCTAssertFalse(element("draft-ai-song").exists)
        XCTAssertFalse(element("ai-song-fake-calls").exists)
        // Back on the Music tab: no AI songs shortcut.
        let review = app.navigationBars["Review take"]
        XCTAssertTrue(review.waitForExistence(timeout: 5))
        review.buttons["Done"].tap()
        let drafts = element("private-drafts-button")
        XCTAssertTrue(drafts.waitForExistence(timeout: 10))
        XCTAssertFalse(element("music-ai-songs").exists)
    }

    func testAISongsLibraryShowsReadySong() throws {
        launch("library")
        let shortcut = element("music-ai-songs")
        XCTAssertTrue(shortcut.waitForExistence(timeout: 15))
        scrollTo(shortcut)
        shortcut.tap()
        let row = element("ai-song-library-row-0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()
        let label = element("ai-song-label")
        XCTAssertTrue(label.waitForExistence(timeout: 10))
        XCTAssertEqual(label.label, "AI-generated · Made with Suno")
        XCTAssertTrue(element("ai-song-version-1-play").waitForExistence(timeout: 5))
        XCTAssertTrue(element("ai-song-version-1-label").exists)
    }

    /// 15.11: a Suno version plays in Suno's embed player inside the app. The fake's player loads
    /// a local stand-in page at the embed's address (never suno.com), so this needs no network.
    func testAISongEmbedPlaysInsideTheApp() throws {
        launch("embed")
        let shortcut = element("music-ai-songs")
        XCTAssertTrue(shortcut.waitForExistence(timeout: 15))
        scrollTo(shortcut)
        shortcut.tap()
        let row = element("ai-song-library-row-0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        row.tap()

        XCTAssertTrue(element("ai-song-label").waitForExistence(timeout: 10))
        XCTAssertTrue(element("ai-song-version-1-embed").waitForExistence(timeout: 10), "the player's container")
        XCTAssertEqual(element("ai-song-version-1-title").label, "HandStrudel AI song")
        XCTAssertEqual(element("ai-song-version-1-style").label, "lo-fi, warm keys")
        XCTAssertTrue(element("ai-song-version-1-plays-from-suno").exists)
        XCTAssertTrue(element("ai-song-version-1-share").exists, "Share sends the song's page")
        XCTAssertFalse(element("ai-song-version-1-save").exists, "no file to save")
        XCTAssertFalse(element("ai-song-version-1-play").exists, "Suno's player has its own play button")

        // The stand-in page loads at https://suno.com/embed/<id>: the navigation policy let it in.
        // Both versions show a player, so each query takes the first (version 1).
        let page = app.webViews.staticTexts["Suno player (UI test stand-in)"].firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 20), "the embed page loads in the app")
        XCTAssertFalse(element("ai-song-version-1-embed-failed").exists)

        // Its SUNO link leads away from the embed: the tap does nothing and the page stays.
        let logo = app.webViews.links["SUNO"].firstMatch
        XCTAssertTrue(logo.waitForExistence(timeout: 5))
        logo.tap()
        sleep(2)
        XCTAssertTrue(page.exists, "the player stays on the embed")
        XCTAssertFalse(element("ai-song-version-1-embed-failed").exists)
    }

    func testAISongCreateAsksBeforeSending() throws {
        launch("create")
        let button = element("draft-ai-song")
        XCTAssertTrue(button.waitForExistence(timeout: 20), "the editor shows the AI song button")
        scrollTo(button)
        XCTAssertTrue(waitUntilEnabled(button), "enabled once the take has loaded")
        XCTAssertEqual(Set(fakeCalls()).subtracting(["status"]), [], "nothing but status before tapping")

        button.tap()
        let agree = element("ai-song-consent-agree")
        XCTAssertTrue(agree.waitForExistence(timeout: 10))
        let decline = element("ai-song-consent-decline")
        XCTAssertTrue(decline.exists)
        decline.tap()
        XCTAssertTrue(agree.waitForNonExistence(timeout: 10), "Not now closes the sheet")
        scrollTo(button)
        XCTAssertEqual(Set(fakeCalls()).subtracting(["status"]), [], "nothing but status after declining")

        button.tap()
        XCTAssertTrue(agree.waitForExistence(timeout: 10))
        agree.tap()
        let lofi = element("ai-song-style-lofi")
        XCTAssertTrue(lofi.waitForExistence(timeout: 10))
        lofi.tap()
        // The first tap can land while the create page is still settling after consent.
        if !waitUntilSelected(lofi, timeout: 5) { lofi.tap() }
        XCTAssertTrue(waitUntilSelected(lofi, timeout: 5), "the tapped style is selected")
        let create = element("ai-song-create")
        scrollTo(create)
        XCTAssertTrue(waitUntilEnabled(create, timeout: 10))
        create.tap()
        XCTAssertTrue(element("ai-song-waiting").waitForExistence(timeout: 30), "the job screen shows the waiting state")
    }

    /// 15.12: HandStrudel+ is required but the free AI song is left. The entry says so, there is
    /// no HandStrudel+ page, and the create page says the first one is free.
    func testAISongFreeCreationSkipsThePlusPage() throws {
        launch("free", extra: ["--uitest-store-state=none"])
        let button = draftButton()
        XCTAssertTrue(button.label.contains("1 free AI song"), "the entry says it's free: \(button.label)")
        button.tap()

        let note = element("ai-song-free-note")
        XCTAssertTrue(note.waitForExistence(timeout: 10), "straight to the create page")
        XCTAssertEqual(note.label, "Your first AI song is free. After that, AI songs come with HandStrudel+.")
        XCTAssertFalse(element("ai-song-plus-open").exists, "no HandStrudel+ page")
        XCTAssertFalse(element("ai-song-allowance").exists, "the free note replaces the month's count")

        chooseLofiAndCreate()
        XCTAssertTrue(element("ai-song-waiting").waitForExistence(timeout: 30), "the job screen shows the waiting state")
    }

    /// 15.12: the free AI song was used and the device has no HandStrudel+: PLUS on the entry and
    /// the HandStrudel+ page before anything is sent.
    func testAISongFreeUsedShowsThePlusPage() throws {
        launch("free-used", extra: ["--uitest-store-state=none"])
        let button = draftButton()
        XCTAssertTrue(button.label.contains("HandStrudel+"), "the entry carries PLUS: \(button.label)")
        XCTAssertFalse(button.label.contains("free AI song"))
        button.tap()

        let open = element("ai-song-plus-open")
        XCTAssertTrue(open.waitForExistence(timeout: 10), "the HandStrudel+ page")
        let used = element("ai-song-plus-free-used")
        XCTAssertTrue(used.exists)
        // The number is the allowance's limit (the fake's is 3), else 5.
        XCTAssertTrue(used.label.hasPrefix("You've used your free AI song. HandStrudel+ includes "), used.label)
        XCTAssertTrue(used.label.hasSuffix(" AI songs a month."), used.label)
        XCTAssertTrue(element("ai-song-plus-note").exists, "the server's plus_note under it")
        XCTAssertFalse(element("ai-song-create").exists)
        XCTAssertFalse(fakeCalls().contains("create"), "nothing is sent")
    }

    /// 15.12: the status said a free AI song was left, but `create` answers `PLUS_REQUIRED` (it
    /// was used on another device): the HandStrudel+ page, not an error.
    func testAISongStaleFreeCreationLeadsToThePlusPage() throws {
        launch("free-stale", extra: ["--uitest-store-state=none"])
        draftButton().tap()
        XCTAssertTrue(element("ai-song-free-note").waitForExistence(timeout: 10))
        chooseLofiAndCreate()

        let used = element("ai-song-plus-free-used")
        XCTAssertTrue(used.waitForExistence(timeout: 20), "the HandStrudel+ page after PLUS_REQUIRED")
        XCTAssertTrue(used.label.hasPrefix("You've used your free AI song."), used.label)
        XCTAssertTrue(element("ai-song-plus-open").exists)
        XCTAssertFalse(element("ai-song-error").exists, "no inline error")
    }
}

private extension XCUIElement {
    func waitForNonExistence(timeout: TimeInterval) -> Bool {
        let predicate = NSPredicate(format: "exists == false")
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: self)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }
}
