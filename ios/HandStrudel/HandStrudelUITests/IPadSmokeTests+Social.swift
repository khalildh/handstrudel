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
