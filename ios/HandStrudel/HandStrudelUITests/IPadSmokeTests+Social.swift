import XCTest

// Owner: social. The iPad smoke tests of this workstream (docs/ipad-native.md, section 4.8):
// testInspectorContract, testInspectorKeyboard, testAccountSettingsReachable, testSocialSharesAndDialogs.
// `IPadSmokeTests.swift` itself is frozen; its helpers (`launch`, `probe`, `rotate`) are there to be used here.

extension IPadSmokeTests {
    /// Regular width shows Account settings as a list, not the gear menu, and its items open.
    func testAccountSettingsReachable() {
        launch()
        tap("tab-account")
        XCTAssertTrue(app.waitForAccountSettings(timeout: 8), "Account settings are shown")
        XCTAssertTrue(app.accountSettingsList.exists, "regular width: the settings list")
        XCTAssertFalse(app.accountSettingsGear.exists, "regular width: no gear menu")
        XCTAssertTrue(app.buttons["Store"].exists, "the list offers the Store")
        XCTAssertTrue(app.openAccountSetting("Notifications"), "Notifications is in the list")
        XCTAssertTrue(app.navigationBars["Notifications"].waitForExistence(timeout: 5), "Notification settings opened")
    }

    /// 1.0.3 Listen in regular width, behind the same switch as on iPhone (`--force-listen` here): the Account
    /// settings list has the Listen row, which opens Listen settings, and the feed header opens Listen.
    func testListenReachable() {
        launch(["--force-listen"], environment: ["HANDSTRUDEL_LISTEN_FIXTURE": "off"])
        tap("tab-account")
        XCTAssertTrue(app.waitForAccountSettings(timeout: 8), "Account settings are shown")
        XCTAssertTrue(app.accountSettingsList.exists, "regular width: the settings list")
        tap("listen-settings-row")
        XCTAssertTrue(app.navigationBars["Listen"].waitForExistence(timeout: 5), "Listen settings opened")
        app.navigationBars["Listen"].buttons["Done"].tap()
        XCTAssertTrue(app.navigationBars["Listen"].waitForNonExistence(timeout: 5), "Listen settings closed")

        tap("tab-feed")
        tap("listen-open", timeout: 10)
        XCTAssertTrue(element("listen-close").waitForExistence(timeout: 10), "Listen opened from the feed header")
        XCTAssertTrue(element("listen-off").waitForExistence(timeout: 10), "the offline fixture shows Listen as off")
        element("listen-close").tap()
        XCTAssertTrue(element("listen-close").waitForNonExistence(timeout: 10), "Listen closed")
        XCTAssertTrue(element("listen-open").waitForExistence(timeout: 10), "back on the feed")
    }

    /// Without the switch, Listen shows nowhere on iPad either.
    func testListenHiddenByDefault() {
        launch()
        tap("tab-account")
        XCTAssertTrue(app.waitForAccountSettings(timeout: 8), "Account settings are shown")
        XCTAssertTrue(app.buttons["Notifications"].exists, "the list is drawn")
        XCTAssertFalse(element("listen-settings-row").exists, "no Listen settings row while Listen is off")
        tap("tab-feed")
        XCTAssertTrue(element("feed-options").waitForExistence(timeout: 10), "the feed header")
        XCTAssertFalse(element("listen-open").exists, "no headphones button while Listen is off")
    }

    /// Wide: the comments column is open beside the clip by default, collapses with its toggle and comes back.
    func testInspectorContract() throws {
        try requireFixture()
        launch(fixture: true)
        rotate(.landscapeLeft)
        tap("tab-feed")
        XCTAssertTrue(app.staticTexts["Evening loop"].firstMatch.waitForExistence(timeout: 12), "the first clip")
        XCTAssertTrue(element("feed-inspector").waitForExistence(timeout: 5), "wide: the inspector is open by default")
        XCTAssertEqual(probeField("inspector", of: "feed-layout-probe"), "inline")
        XCTAssertEqual(probeField("kind", of: "feed-layout-probe"), "comments")
        XCTAssertEqual(probeField("rail", of: "feed-layout-probe"), "outside")

        tap("feed-inspector-toggle")
        XCTAssertTrue(element("feed-inspector").waitForNonExistence(timeout: 5), "the column collapses")
        XCTAssertEqual(probeField("inspector", of: "feed-layout-probe"), "none")

        tap("feed-inspector-toggle")
        XCTAssertTrue(element("feed-inspector").waitForExistence(timeout: 5), "the column opens again")
        XCTAssertEqual(probeField("inspector", of: "feed-layout-probe"), "inline")
    }
}
