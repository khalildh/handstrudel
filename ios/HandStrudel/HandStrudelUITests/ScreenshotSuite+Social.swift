import XCTest

// Owner: social. Screens of the feed, the Account tab, sign in and everything else in Social/.
// Add one test method per screen here, named `test6N_<Screen>` (methods run in name order; `ScreenshotSuite.swift`
// itself is frozen). A method launches the app with `launch(...)`, walks to the screen with `tap` and `expect`,
// and calls `shot("<Screen-Name>")`. CI publishes the picture as `<Screen-Name>__<device>__<orientation>.jpg`.
// How to read the published pictures: docs/ipad-native.md, "Screenshots".
//
// Social's numbers: 43-49 and 51-69. Methods up to 64 leave no account signed in; 65-69 sign in to the
// fixture's profile (test80 does the same, so the state they leave behind is the one it expects).

extension ScreenshotSuite {
    /// Feed tab with the fixture's first clip on screen.
    @discardableResult
    func openFixtureFeed(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(element("tab-feed"), "tab-feed", file: file, line: line) else { return false }
        return expect(app.staticTexts["Evening loop"].firstMatch, "the first clip", timeout: 12, file: file, line: line)
    }

    /// The first match that can be tapped where it is: the control of the clip on screen, not of a cell the
    /// feed keeps off screen (tapping that one would scroll the feed to it first).
    func onScreen(_ query: XCUIElementQuery, _ what: String, timeout: TimeInterval = 8,
                  file: StaticString = #filePath, line: UInt = #line) -> XCUIElement? {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            // The feed keeps its neighbouring cells laid out above and below the window; their controls report
            // themselves hittable, so the test goes by where the control is.
            let window = app.windows.firstMatch.frame
            if let match = query.allElementsBoundByIndex.first(where: {
                $0.exists && window.contains(CGPoint(x: $0.frame.midX, y: $0.frame.midY))
            }) { return match }
            Thread.sleep(forTimeInterval: 0.3)
        } while Date() < deadline
        XCTFail("\(what) was not on screen", file: file, line: line)
        return nil
    }

    /// Prints the feed probe and the navigation bars on screen, for reading a failed run's log.
    func logFeedState(_ moment: String) {
        let probe = element("feed-layout-probe")
        let value = probe.exists ? (probe.value as? String ?? "?") : "no probe"
        let bars = app.navigationBars.allElementsBoundByIndex.map(\.identifier)
        print("SOCIAL-FEED-STATE \(moment): \(value) bars=\(bars)")
    }

    /// Waits (without failing) until the feed probe reads the same for a second: the window's first layout,
    /// and in wide windows the comments column, have settled before a test taps the clip's controls.
    func settleFeed(timeout: TimeInterval = 6) {
        let probe = element("feed-layout-probe")
        guard probe.waitForExistence(timeout: 2) else { return }
        let deadline = Date().addingTimeInterval(timeout)
        var last = probe.value as? String
        var since = Date()
        while Date() < deadline {
            Thread.sleep(forTimeInterval: 0.25)
            let now = probe.value as? String
            if now != last { last = now; since = Date() } else if Date().timeIntervalSince(since) >= 1 { return }
        }
    }

    func onScreen(_ identifier: String, file: StaticString = #filePath, line: UInt = #line) -> XCUIElement? {
        onScreen(app.descendants(matching: .any).matching(identifier: identifier), identifier, file: file, line: line)
    }

    /// The sound page of the playing clip: a column beside the clip in wide windows, a sheet otherwise.
    func test43_FeedSound() throws {
        try requireFixture()
        launch(fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        guard let sound = onScreen("feed-sound-options") else { return }
        logFeedState("before the tap")
        sound.tap()
        let opened = app.navigationBars["Sound"].waitForExistence(timeout: 8)
        logFeedState("after opening the sound page")
        shot("Feed-Sound", settle: 1.5)
        XCTAssertTrue(opened, "the sound page did not appear")
    }

    /// The creator's profile from the clip's @name: a column beside the clip in wide windows, a sheet otherwise.
    func test44_FeedCreator() throws {
        try requireFixture()
        launch(fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        let names = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "@"))
        guard let name = onScreen(names, "the creator's name") else { return }
        logFeedState("before the tap")
        name.tap()
        let opened = app.navigationBars["Creator"].waitForExistence(timeout: 10)
        logFeedState("after opening the creator")
        shot("Feed-Creator", settle: 1.5)
        XCTAssertTrue(opened, "the creator profile did not appear")
    }

    /// The share sheet: a popover on the rail's Share button in regular width, today's sheet on iPhone.
    func test45_FeedShare() throws {
        try requireFixture()
        launch(fixture: true)
        guard openFixtureFeed() else { return }
        guard let share = onScreen("feed-share") else { return }
        share.tap()
        if app.buttons["Challenge a friend"].waitForExistence(timeout: 1.5) {
            // The Share button is a menu when the clip can be challenged; its item comes after the rail's button.
            let items = app.buttons.matching(NSPredicate(format: "label == %@", "Share video"))
            if items.count > 0 { items.element(boundBy: items.count - 1).tap() }
        }
        shot("Feed-Share", settle: 2.5)
    }

    /// The rail's More menu, then theater mode (the clip fills the window; the inspector hides).
    func test46_FeedMoreAndTheater() throws {
        try requireFixture()
        launch(fixture: true)
        guard openFixtureFeed() else { return }
        guard let more = onScreen("feed-more") else { return }
        more.tap()
        shot("Feed-More", settle: 1)
        // Close the menu where nothing else can be hit: the top centre of the window.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.04)).tap()
        guard tap(element("feed-fullscreen"), "feed-fullscreen") else { return }
        shot("Feed-Theater", settle: 1.5)
    }

    /// Wide windows: the comments column hidden with its toggle, then the clip's comments again from the rail.
    func test47_FeedInspectorCollapsed() throws {
        try requireFixture()
        launch(fixture: true)
        guard openFixtureFeed() else { return }
        let toggle = element("feed-inspector-toggle")
        guard toggle.waitForExistence(timeout: 3), element("feed-inspector").exists else {
            // No column at this size (iPhone, portrait iPad): nothing to collapse.
            return
        }
        toggle.tap()
        _ = element("feed-inspector").waitForNonExistence(timeout: 3)
        shot("Feed-Inspector-Collapsed", settle: 1.5)
        // Leave it open for the next launch (the collapsed state is remembered).
        if element("feed-inspector-toggle").waitForExistence(timeout: 3) { element("feed-inspector-toggle").tap() }
    }

    /// Notification settings, reached from Account settings (the gear menu, or the list in regular width).
    func test51_NotificationSettings() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-account"), "tab-account") else { return }
        XCTAssertTrue(app.openAccountSetting("Notifications", timeout: 10), "opened Notifications")
        guard expect(app.navigationBars["Notifications"], "Notification settings") else { return }
        shot("Notification-Settings", settle: 1)
    }

    /// Appearance from Account settings: a popover on the row in regular width, today's sheet on iPhone.
    func test52_AccountAppearance() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-account"), "tab-account") else { return }
        XCTAssertTrue(app.openAccountSetting("Appearance", timeout: 10), "opened Appearance")
        guard expect(app.navigationBars["Appearance"], "the appearance picker") else { return }
        shot("Account-Appearance", settle: 1)
    }

    /// Signed in: Account settings as the list (regular) or the open gear menu (compact), then Blocked users.
    func test66_AccountSettings() throws {
        try requireFixture()
        launch(fixture: true)
        guard signInToFixtureProfile() else { return }
        if app.accountSettingsList.waitForExistence(timeout: 3) {
            let last = app.buttons["Delete account…"].firstMatch
            for _ in 0..<6 where !last.isHittable { app.accountSettingsList.swipeUp() }
        } else {
            guard tap(app.accountSettingsGear, "the Account settings menu") else { return }
            _ = app.buttons["Sign out"].waitForExistence(timeout: 5)
        }
        shot("Account-Settings", settle: 1)
        if app.accountSettingsList.exists {
            XCTAssertTrue(app.openAccountSetting("Blocked users", timeout: 10), "opened Blocked users")
        } else {
            guard tap(app.buttons["Blocked users"], "Blocked users in the open menu") else { return }
        }
        _ = app.navigationBars.firstMatch.waitForExistence(timeout: 5)
        shot("Blocked-Users", settle: 1)
    }
}
