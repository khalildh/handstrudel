import XCTest

/// Listen (docs/listen.md) in the running app, offline. DEBUG builds read the tracks from
/// `HANDSTRUDEL_LISTEN_FIXTURE` (the contract's `sample_page`, or "off") and play them with a fake
/// engine; `--force-listen` turns the switch on. Without either, Listen must not show anywhere.
final class ListenUITests: XCTestCase {
    private var app: XCUIApplication!

    private static let contractURL = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()      // HandStrudelUITests
        .deletingLastPathComponent()      // HandStrudel (project)
        .deletingLastPathComponent()      // ios
        .deletingLastPathComponent()      // repo root
        .appendingPathComponent("shared/listen/contract.json")

    override func setUpWithError() throws {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["--uitesting", "--reset-remote-content", "--uitest-camera-denied", "-hasSeenOnboarding", "YES"]
        app.launchEnvironment["HANDSTRUDEL_DISABLE_REVENUECAT"] = "1"
        app.launchEnvironment["SUPABASE_URL"] = "http://127.0.0.1:1"
        app.launchEnvironment["SUPABASE_ANON_KEY"] = "offline-listen"
        app.launchEnvironment["MEDIA_BASE_URL"] = "http://127.0.0.1:1"
        app.launchEnvironment["HANDSTRUDEL_REMOTE_CONFIG_FIXTURE"] = "[]"
        app.launchEnvironment["HANDSTRUDEL_INSTRUMENT_CATALOG_FIXTURE"] = "[]"
    }

    private func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    private func samplePageJSON() throws -> String {
        let contract = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: Self.contractURL)) as? [String: Any])
        let page = try XCTUnwrap(contract["sample_page"])
        return try XCTUnwrap(String(data: JSONSerialization.data(withJSONObject: page), encoding: .utf8))
    }

    private func launchWithListen(fixture: String) {
        app.launchArguments.append("--force-listen")
        app.launchEnvironment["HANDSTRUDEL_LISTEN_FIXTURE"] = fixture
        app.launch()
    }

    private func openFeed() {
        let tab = element("tab-feed")
        XCTAssertTrue(tab.waitForExistence(timeout: 10))
        tab.tap()
    }

    private func openListen() {
        openFeed()
        let open = element("listen-open")
        XCTAssertTrue(open.waitForExistence(timeout: 10), "the headphones button shows with Listen on")
        open.tap()
        XCTAssertTrue(element("listen-close").waitForExistence(timeout: 10))
    }

    private func waitForLabel(_ element: XCUIElement, beginningWith prefix: String, timeout: TimeInterval = 10) -> Bool {
        let predicate = NSPredicate(format: "label BEGINSWITH %@", prefix)
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }

    private func playFirstSampleRow() {
        let row = element("listen-row-00000000-0000-4000-8000-000000000001")
        XCTAssertTrue(row.waitForExistence(timeout: 10), "the sample page lists")
        row.tap()
        let mini = element("listen-mini")
        XCTAssertTrue(mini.waitForExistence(timeout: 10))
        XCTAssertTrue(waitForLabel(mini, beginningWith: "night wheel"), mini.label)
    }

    // MARK: Switch off

    func testListenHiddenByDefault() throws {
        app.launch()
        openFeed()
        let options = element("feed-options")
        XCTAssertTrue(options.waitForExistence(timeout: 10))
        XCTAssertFalse(element("listen-open").exists, "no headphones button while listen.enabled is off")
        options.tap()
        XCTAssertTrue(app.buttons["Refresh feed"].waitForExistence(timeout: 5))
        XCTAssertFalse(element("listen-options-item").exists, "no Listen item in the feed options")

        // Start again rather than dismiss the menu: a menu closing over the tab bar (and the
        // feed's own offline "Refresh feed" button) made the Account tap unreliable.
        app.terminate()
        app.launch()
        let account = element("tab-account")
        XCTAssertTrue(account.waitForExistence(timeout: 10))
        account.tap()
        let gear = app.buttons["Account settings"]
        XCTAssertTrue(gear.waitForExistence(timeout: 10))
        gear.tap()
        XCTAssertTrue(app.buttons["Notifications"].waitForExistence(timeout: 5))
        XCTAssertFalse(element("listen-settings-row").exists, "no Listen settings while both switches are off")
    }

    func testCreatorControlsWithoutListen() throws {
        app.launchEnvironment["HANDSTRUDEL_REMOTE_CONFIG_FIXTURE"] =
            #"[{"id":1,"key":"listen.creator_controls","value":true,"rollout_percent":100,"priority":0}]"#
        app.launch()
        openFeed()
        XCTAssertTrue(element("feed-options").waitForExistence(timeout: 10))
        XCTAssertFalse(element("listen-open").exists, "creator controls alone don't open Listen")

        element("tab-account").tap()
        let gear = app.buttons["Account settings"]
        XCTAssertTrue(gear.waitForExistence(timeout: 10))
        gear.tap()
        XCTAssertTrue(element("listen-settings-row").waitForExistence(timeout: 10),
                      "the account setting shows ahead of Listen itself")
    }

    // MARK: Switch on

    func testListenPlaysAndAdvances() throws {
        launchWithListen(fixture: try samplePageJSON())
        openListen()
        XCTAssertTrue(element("listen-mode-top").exists)
        playFirstSampleRow()

        element("listen-mini-next").tap()
        let mini = element("listen-mini")
        XCTAssertTrue(waitForLabel(mini, beginningWith: "Performance"), "an empty caption falls back to Performance: \(mini.label)")

        mini.tap()
        XCTAssertTrue(element("listen-player").waitForExistence(timeout: 10), "the full player opens")
        XCTAssertTrue(element("listen-player-play").exists)
        element("listen-player-close").tap()
        XCTAssertTrue(element("listen-player").waitForNonExistence(timeout: 10))

        element("listen-close").tap()
        XCTAssertTrue(element("listen-close").waitForNonExistence(timeout: 10))
        XCTAssertFalse(element("listen-mini").exists, "closing Listen stops playback")
        XCTAssertTrue(element("listen-open").waitForExistence(timeout: 10), "back on the feed")
    }

    func testListenOffShowsUnavailable() throws {
        launchWithListen(fixture: "off")
        openListen()
        XCTAssertTrue(element("listen-off").waitForExistence(timeout: 10), "LISTEN_OFF shows Listen isn't available")
        XCTAssertTrue(app.staticTexts["Listen isn't available right now."].exists)
    }

    func testDeepLinkClosesListen() throws {
        launchWithListen(fixture: try samplePageJSON())
        openListen()
        playFirstSampleRow()
        guard #available(iOS 16.4, *) else { throw XCTSkip("Opening a link needs iOS 16.4.") }
        app.open(URL(string: "handstrudel://reply/30000000-0000-0000-0000-000000000001")!)
        XCTAssertTrue(element("listen-close").waitForNonExistence(timeout: 10), "a link closes Listen first")
        XCTAssertFalse(element("listen-mini").exists)
        XCTAssertFalse(element("listen-player").exists)
        // Offline, the linked post can't load, so the link's own alert shows: the link was routed
        // after Listen closed.
        let linkFailed = app.alerts.staticTexts
            .matching(NSPredicate(format: "label BEGINSWITH %@", "Couldn't open this link")).firstMatch
        XCTAssertTrue(linkFailed.waitForExistence(timeout: 15), "the link is handled after Listen closes")
    }
}
