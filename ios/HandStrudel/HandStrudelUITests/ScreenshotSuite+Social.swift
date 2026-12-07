import XCTest

// Owner: social. Screens of the feed, the Account tab, sign in and everything else in Social/.
// Add one test method per screen here, named `test6N_<Screen>` (methods run in name order; `ScreenshotSuite.swift`
// itself is frozen). A method launches the app with `launch(...)`, walks to the screen with `tap` and `expect`,
// and calls `shot("<Screen-Name>")`. CI publishes the picture as `<Screen-Name>__<device>__<orientation>.jpg`.
// How to read the published pictures: docs/ipad-native.md, "Screenshots".
//
// Social's numbers: 43-49 and 51-69. Methods up to 64 leave no account signed in; 65-69 sign in to the
// fixture's profile (test80 does the same, so the state they leave behind is the one it expects).
//
// Feed screens launch with `--uitest-feed-loop`: a clip loops instead of advancing when it ends (the fixture
// clip is 4 s), so the feed does not turn the page between finding a control and tapping it.

extension ScreenshotSuite {
    /// `signInToFixtureProfile()` after a cold launch. Account first shows neither "Sign in" nor the profile
    /// while the session is restored and the profile loads, which took longer than the 3 s that helper allows
    /// for the prompt on a busy CI runner (ipad-14). Wait for one of the two, then sign in as before.
    func signInToFixtureProfileAfterLaunch(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard tap(element("tab-account"), "tab-account", file: file, line: line) else { return false }
        let prompt = app.buttons["Sign in"], profile = app.buttons["Edit profile"]
        let deadline = Date().addingTimeInterval(20)
        while Date() < deadline, !prompt.exists, !profile.exists {
            _ = profile.waitForExistence(timeout: 1)
        }
        return signInToFixtureProfile(file: file, line: line)
    }

    /// The feed's launch arguments for screenshots: clips loop instead of advancing.
    var feedLoop: String { "--uitest-feed-loop" }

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
    /// the comments column in wide windows and the clip on screen have all settled before a test taps.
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

    /// Taps the item `label` of the menu that `opener` has just opened. The opener often has the same label
    /// (the rail's Share menu is "Share video"), so the item is the match that is not where the opener is.
    @discardableResult
    func tapMenuItem(_ label: String, openedFrom opener: XCUIElement, timeout: TimeInterval = 5,
                     file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let openerFrame = opener.exists ? opener.frame : .null
        let matches = app.buttons.matching(NSPredicate(format: "label == %@", label))
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            // Not `isHittable`: a toolbar menu's button reports no activation point while its menu is open.
            let candidates = matches.allElementsBoundByIndex.filter { $0.exists }
            print("SOCIAL-MENU \(label): opener \(openerFrame), items \(candidates.map(\.frame))")
            if let item = candidates.first(where: {
                !$0.frame.isEmpty && !$0.frame.contains(CGPoint(x: openerFrame.midX, y: openerFrame.midY))
            }) {
                // A coordinate tap: a toolbar menu's item has no valid activation point while the menu animates.
                let frame = item.frame
                app.coordinate(withNormalizedOffset: .zero)
                    .withOffset(CGVector(dx: frame.midX, dy: frame.midY)).tap()
                return true
            }
            Thread.sleep(forTimeInterval: 0.25)
        } while Date() < deadline
        XCTFail("the menu item \(label) did not appear", file: file, line: line)
        return false
    }

    /// The system share sheet (a popover in regular width, a sheet on iPhone), once its content has loaded.
    func expectShareSheet(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let parts = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier IN %@ OR label IN %@",
            ["ActivityListView", "UIActivityContentView"], ["Copy", "Copy Link", "AirDrop", "Messages"]))
        return expect(parts.firstMatch, "the share sheet", timeout: 10, file: file, line: line)
    }

    /// The sound page of the playing clip: a column beside the clip in regular width, a sheet otherwise.
    func test43_FeedSound() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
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

    /// The creator's profile from the clip's @name: a column beside the clip in regular width, a sheet otherwise.
    func test44_FeedCreator() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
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
        // The column stays while the clip loops (it is not taken away when the clip ends).
        XCTAssertTrue(app.navigationBars["Creator"].exists, "the creator column closed by itself")
    }

    /// The share sheet: a popover on the rail's Share button in regular width, today's sheet on iPhone.
    func test45_FeedShare() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        guard let share = onScreen("feed-share") else { return }
        share.tap()
        // The Share button is a menu when the clip can be challenged: Share video, Challenge a friend.
        if app.buttons["Challenge a friend"].waitForExistence(timeout: 2) {
            guard tapMenuItem("Share video", openedFrom: share) else { return }
        }
        let appeared = expectShareSheet()
        shot("Feed-Share", settle: 2.5)
        guard appeared else { return }
        dismissPopoverOrSheet()
    }

    /// Closes a popover by tapping outside it, or a sheet with its Close button.
    func dismissPopoverOrSheet() {
        let region = app.otherElements["PopoverDismissRegion"]
        if region.exists { region.tap(); return }
        let close = app.buttons.matching(NSPredicate(format: "label IN %@", ["Close", "Cancel"])).firstMatch
        if close.exists { close.tap() }
    }

    /// The rail's More menu, then theater mode (the clip fills the window; the inspector hides).
    func test46_FeedMoreAndTheater() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        guard let more = onScreen("feed-more") else { return }
        more.tap()
        shot("Feed-More", settle: 1)
        // Close the menu where nothing else can be hit: the top centre of the window.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.04)).tap()
        guard tap(element("feed-fullscreen"), "feed-fullscreen") else { return }
        shot("Feed-Theater", settle: 1.5)
    }

    /// The comments column hidden with its toggle. Wide windows open it by default; elsewhere there is nothing
    /// to hide, and the shot shows the feed as it is (in regular width, with the header's toggle to open it).
    func test47_FeedInspectorCollapsed() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        let column = element("feed-inspector")
        let collapses = column.waitForExistence(timeout: 3)
        if collapses {
            guard tap(element("feed-inspector-toggle"), "feed-inspector-toggle") else { return }
            XCTAssertTrue(column.waitForNonExistence(timeout: 3), "the column did not close")
        }
        shot("Feed-Inspector-Collapsed", settle: 1.5)
        // Leave it open for the next launch (the collapsed state is remembered).
        if collapses, element("feed-inspector-toggle").waitForExistence(timeout: 3) { element("feed-inspector-toggle").tap() }
    }

    /// A take's replies: "1 take in reply" on the first clip opens the post with its replies (a form sheet).
    func test48_SourceDetail() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard openFixtureFeed() else { return }
        settleFeed()
        guard let replies = onScreen("feed-reply-count") else { return }
        replies.tap()
        guard expect(element("performance-video"), "the post with its replies", timeout: 10) else { return }
        shot("Source-Detail", settle: 2)
    }

    /// A deep-linked performance (a form sheet in regular width).
    ///
    /// TODO(social): shoot its toolbar share popover too. While the navigation bar's Share menu is open over the
    /// playing clip the app never reports its animations complete, so XCTest waits a minute before every tap and the
    /// test overruns its allowance on some devices.
    func test49_PerformanceDetail() throws {
        try requireFixture()
        launch([feedLoop], environment: ["HANDSTRUDEL_TEST_OPEN_URL": "handstrudel://watch/30000000-0000-0000-0000-000000000001"],
               fixture: true)
        guard expect(element("performance-video"), "the linked performance", timeout: 15) else { return }
        guard expect(app.navigationBars.buttons["Share video"].firstMatch, "the toolbar's share control") else { return }
        shot("Performance-Detail", settle: 2)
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

    /// Appearance from Account settings: a popover beside the row in regular width, today's sheet on iPhone.
    func test52_AccountAppearance() throws {
        try requireFixture()
        launch(fixture: true)
        guard tap(element("tab-account"), "tab-account") else { return }
        XCTAssertTrue(app.openAccountSetting("Appearance", timeout: 10), "opened Appearance")
        guard expect(app.navigationBars["Appearance"], "the appearance picker") else { return }
        shot("Account-Appearance", settle: 1)
    }

    /// A deep link to a post's comments: a form sheet in regular width, today's sheet on iPhone.
    func test53_DeepLinkComments() throws {
        try requireFixture()
        launch(environment: ["HANDSTRUDEL_TEST_OPEN_URL": "handstrudel://comments/30000000-0000-0000-0000-000000000001"],
               fixture: true)
        // The shot is of the sheet's presentation. The thread itself is checked by the comments UI tests; here the
        // signed-out viewer's thread loads empty (TODO(social): find out why the fixture's root comment is missing).
        let sheet = app.staticTexts["Performance by @loopmaker"]
        let appeared = sheet.waitForExistence(timeout: 15)
        shot("Deep-Link-Comments", settle: 1.5)
        XCTAssertTrue(appeared, "the linked comments sheet did not appear")
    }

    /// Username setup with the invite field (`--uitest-invite-setup`, no account needed).
    func test54_InviteCard() throws {
        try requireFixture()
        launch(["--uitest-invite-setup"], fixture: true)
        guard expect(app.navigationBars["Your profile"], "profile setup with the invite field", timeout: 10) else { return }
        shot("Invite-Card", settle: 1)
    }

    /// The invite reward sheet (`--uitest-invite-reward=inviter`).
    func test55_InviteReward() throws {
        try requireFixture()
        launch(["--uitest-invite-reward=inviter"], fixture: true)
        guard expect(element("invite-reward-done"), "the invite reward", timeout: 10) else { return }
        shot("Invite-Reward", settle: 1.5)
    }

    /// My instruments with one instrument, opened as a file (`Tools/fixtures/surface.handstrudel-instrument`,
    /// a copy of the bundled Note Grid), then that instrument's editor. Form sheets in regular width.
    func test56_MyInstruments() throws {
        try requireFixture()
        guard let fixtureDirectory else { throw XCTSkip("Needs HANDSTRUDEL_FIXTURE_DIR.") }
        launch(environment: ["HANDSTRUDEL_TEST_OPEN_FILE": fixtureDirectory + "/surface.handstrudel-instrument"],
               fixture: true)
        guard expect(app.navigationBars["My instruments"], "My instruments", timeout: 12) else { return }
        let row = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier == 'my-instrument' AND label CONTAINS 'Fixture Grid'")).firstMatch
        guard expect(row, "the instrument opened from the file") else { return }
        shot("My-Instruments", settle: 1)
        let menu = app.buttons.matching(NSPredicate(format: "label == 'More for Fixture Grid'")).firstMatch
        guard tap(menu, "the row's menu") else { return }
        guard tap(app.buttons["Edit"].firstMatch, "Edit in the row's menu", timeout: 5) else { return }
        guard expect(app.navigationBars["Edit instrument"], "the instrument editor", timeout: 8) else { return }
        shot("Instrument-Editor", settle: 1)
    }

    /// The instrument of test56 played on the stage: its surface sized for the canvas.
    func test57_StageInstrumentSurface() throws {
        try requireFixture()
        launch(["--uitest-open=instruments"], fixture: true)
        guard expect(app.navigationBars["My instruments"], "My instruments", timeout: 12) else { return }
        let play = app.buttons.matching(NSPredicate(format: "label == 'Play Fixture Grid'")).firstMatch
        guard tap(play, "Play on the instrument's row") else { return }
        guard expect(element("close-button"), "the stage with the instrument", timeout: 12) else { return }
        shot("Stage-Instrument-Surface", settle: 2)
    }

    /// The feed in the narrow windows of Split View and Slide Over (iPad only: the window hook frames the app
    /// inside the real window).
    func test58_FeedWindows() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Window sizes are an iPad matter.")
        try requireFixture()
        try XCTSkipIf(wantsLandscape, "The window-size shots are taken in the portrait pass.")
        for (window, name) in [("375x812", "W375-Feed"), ("320x480", "W320-Feed"), ("700x600", "W700-Feed")] {
            launch(["--uitest-window=\(window)", feedLoop], fixture: true)
            guard openFixtureFeed() else { return }
            settleFeed()
            shot(name, settle: 1.5)
        }
    }

    /// Spec 6.2: the signed-in Account in a 375 pt Split View window (phone layout, bottom tab bar).
    func test64_AccountWindow375() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "Window sizes are an iPad matter.")
        try requireFixture()
        try XCTSkipIf(wantsLandscape, "The window-size shots are taken in the portrait pass.")
        launch(["--uitest-window=375x812"], fixture: true)
        guard signInToFixtureProfileAfterLaunch() else { return }
        shot("W375-Account-Signed-In", settle: 1.5)
    }

    /// Signed in (65 to 68 leave the fixture account signed in): Review take's "Post to HandStrudel" opens the
    /// post composer, a form sheet above the review sheet in regular width.
    func test69_PostComposer() throws {
        try requireFixture()
        guard let fixtureDirectory else { throw XCTSkip("Needs HANDSTRUDEL_FIXTURE_DIR.") }
        launch(["--uitest-draft-after-start"],
               environment: ["HANDSTRUDEL_TEST_CLIP": fixtureDirectory + "/phone-clip.mp4"], fixture: true)
        guard signInToFixtureProfileAfterLaunch() else { return }
        guard tap(element("tab-music"), "tab-music") else { return }
        guard tap(element("start-button"), "start-button") else { return }
        guard expect(app.navigationBars["Review take"], "the review sheet", timeout: 12) else { return }
        let compose = app.buttons["Post to HandStrudel"]
        guard expect(compose, "Post to HandStrudel", timeout: 10) else { return }
        for _ in 0..<3 where !compose.isHittable { app.swipeUp() }
        compose.tap()
        guard expect(app.navigationBars["New post"], "the post composer", timeout: 20) else { return }
        shot("Post-Composer", settle: 1.5)
    }

    /// Signed in: Account's first clip opens the profile clip player (a full-screen cover).
    func test65_ProfileClipPlayer() throws {
        try requireFixture()
        launch(fixture: true)
        guard signInToFixtureProfileAfterLaunch() else { return }
        let tiles = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Watch "))
        guard let tile = onScreen(tiles, "a clip tile on Account", timeout: 10) else { return }
        tile.tap()
        guard expect(element("performance-video"), "the profile clip player", timeout: 10) else { return }
        shot("Profile-Clip-Player", settle: 2)
    }

    /// Signed in: Account settings as the list (regular) or the open gear menu (compact), then Blocked users.
    func test66_AccountSettings() throws {
        try requireFixture()
        launch(fixture: true)
        guard signInToFixtureProfileAfterLaunch() else { return }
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

    /// Signed in: the rail's More menu, Report: the dialog points at the More button in regular width.
    func test67_FeedReportDialog() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard signInToFixtureProfileAfterLaunch(), openFixtureFeed() else { return }
        settleFeed()
        guard let more = onScreen("feed-more") else { return }
        more.tap()
        guard tapMenuItem("Report", openedFrom: more) else { return }
        guard expect(app.staticTexts["Report this post"], "the report dialog") else { return }
        shot("Feed-Report-Dialog", settle: 1)
    }

    /// Signed in: Saved and the activity inbox from the feed header, both form sheets in regular width.
    func test68_SavedAndActivity() throws {
        try requireFixture()
        launch([feedLoop], fixture: true)
        guard signInToFixtureProfileAfterLaunch(), openFixtureFeed() else { return }
        guard tap(app.buttons["saved-performances"], "saved-performances") else { return }
        guard expect(app.navigationBars["Saved performances"], "Saved") else { return }
        shot("Saved", settle: 1.5)
        guard tap(app.navigationBars["Saved performances"].buttons["Done"], "Done in Saved") else { return }
        guard app.navigationBars["Saved performances"].waitForNonExistence(timeout: 5),
              tap(app.buttons["activity-inbox"], "activity-inbox") else { return }
        guard expect(app.navigationBars["Notifications"], "the activity inbox") else { return }
        shot("Activity", settle: 1.5)
    }
}
