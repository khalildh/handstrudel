import UIKit
import XCTest

/// Smoke tests of the iPad layouts. They run on an iPad simulator only; on an iPhone every test is skipped.
/// CI runs them in the "Screenshots" job (`.github/workflows/ios.yml`, step "iPad smoke tests").
/// docs/ipad-native.md, section 4.8.
///
/// Rules for this file:
/// - Owner: integrator. Frozen after the iPad foundation. Workstreams add their tests in
///   `IPadSmokeTests+Stage.swift`, `+Social.swift` and `+Home.swift`, never here.
/// - Every test starts in portrait and `tearDown` turns the device back to portrait.
final class IPadSmokeTests: XCTestCase {
    var app: XCUIApplication!

    var environment: [String: String] { ProcessInfo.processInfo.environment }
    /// Address of `scripts/notification-ui-fixture.mjs`, when CI started it.
    var fixtureURL: String? { environment["HANDSTRUDEL_FIXTURE_URL"] }
    /// Folder with the committed fixtures (`ios/HandStrudel/Tools/fixtures`), as a host path.
    var fixtureDirectory: String? { environment["HANDSTRUDEL_FIXTURE_DIR"] }

    static let tabs = ["tab-feed", "tab-music", "tab-account"]

    override func setUpWithError() throws {
        try XCTSkipUnless(UIDevice.current.userInterfaceIdiom == .pad, "The iPad smoke tests need an iPad simulator.")
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        app = XCUIApplication()
    }

    override func tearDown() {
        XCUIDevice.shared.orientation = .portrait
        super.tearDown()
    }

    // MARK: - Helpers (shared with the workstream extensions)

    func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    /// Launches the app in UI-test mode with no purchases and no real network, forgetting what earlier
    /// launches left behind (`reset: false` keeps it, for a test that relaunches on purpose).
    /// With `fixture: true` the app talks to the local fixture server instead of an unreachable address.
    func launch(_ arguments: [String] = [], environment extra: [String: String] = [:],
                fixture: Bool = false, reset: Bool = true, seenOnboarding: Bool = true) {
        var all = ["--uitesting", "--uitest-no-auto-review"] + arguments
        if reset { all.append("--uitest-reset-state") }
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

    func requireFixture() throws {
        if fixtureURL == nil { throw XCTSkip("Needs scripts/notification-ui-fixture.mjs (HANDSTRUDEL_FIXTURE_URL).") }
    }

    /// Waits for an element and taps it. Fails the test when it does not appear.
    func tap(_ identifier: String, timeout: TimeInterval = 8, file: StaticString = #filePath, line: UInt = #line) {
        let target = element(identifier)
        XCTAssertTrue(target.waitForExistence(timeout: timeout), "\(identifier) did not appear", file: file, line: line)
        target.tap()
    }

    /// The value of an invisible probe element (`layout-mode-probe`, `stage-layout-probe`,
    /// `feed-layout-probe`), or "" when the element does not appear.
    func probe(_ identifier: String = "layout-mode-probe", timeout: TimeInterval = 5) -> String {
        let target = element(identifier)
        guard target.waitForExistence(timeout: timeout) else { return "" }
        return target.value as? String ?? ""
    }

    /// One field of a probe whose value is `key=value;key=value;...`.
    func probeField(_ key: String, of identifier: String) -> String? {
        for field in probe(identifier).split(separator: ";") {
            let parts = field.split(separator: "=", maxSplits: 1)
            if parts.count == 2, parts[0] == key { return String(parts[1]) }
        }
        return nil
    }

    /// The first part of `layout-mode-probe`: "compact", "regular" or "wide".
    var layoutMode: String {
        String(probe().split(separator: ";").first ?? "")
    }

    /// The second part of `layout-mode-probe`: the size the layout was computed for, in points.
    var layoutSize: CGSize? {
        let parts = probe().split(separator: ";")
        guard parts.count == 2 else { return nil }
        let numbers = parts[1].split(separator: "x").compactMap { Double($0) }
        guard numbers.count == 2 else { return nil }
        return CGSize(width: numbers[0], height: numbers[1])
    }

    /// Waits until `layout-mode-probe` reports that mode. Returns whether it did.
    func waitForLayoutMode(_ mode: String, timeout: TimeInterval = 6) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if layoutMode == mode { return true }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < deadline
        return false
    }

    /// Turns the device and waits until the app's window has that shape. Only for a launch without
    /// `--uitest-window`: a test window keeps its size when the device turns.
    func rotate(_ orientation: UIDeviceOrientation, file: StaticString = #filePath, line: UInt = #line) {
        XCUIDevice.shared.orientation = orientation
        let wantsLandscape = orientation.isLandscape
        let deadline = Date().addingTimeInterval(8)
        repeat {
            if let size = layoutSize, (size.width > size.height) == wantsLandscape {
                // Let the rotation animation finish before the test taps anything.
                Thread.sleep(forTimeInterval: 0.6)
                return
            }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < deadline
        XCTFail("The window did not turn to \(wantsLandscape ? "landscape" : "portrait"): \(probe())", file: file, line: line)
    }

    /// The three destinations are offered by the navigation rail, and the bottom bar is not drawn.
    func assertNavRail(_ context: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element("nav-rail").waitForExistence(timeout: 5), "nav-rail, \(context)", file: file, line: line)
        XCTAssertFalse(element("nav-bar").exists, "nav-bar, \(context)", file: file, line: line)
        for tab in Self.tabs {
            XCTAssertTrue(element(tab).exists, "\(tab), \(context)", file: file, line: line)
        }
        // A rail stacks its buttons; the bar puts them in a row.
        XCTAssertEqual(element("tab-feed").frame.midX, element("tab-account").frame.midX, accuracy: 1,
                       "the rail's buttons are in one column, \(context)", file: file, line: line)
    }

    /// The three destinations are offered by the bottom bar, as on an iPhone, and there is no rail.
    func assertNavBar(_ context: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element("nav-bar").waitForExistence(timeout: 5), "nav-bar, \(context)", file: file, line: line)
        XCTAssertFalse(element("nav-rail").exists, "nav-rail, \(context)", file: file, line: line)
        for tab in Self.tabs {
            XCTAssertTrue(element(tab).exists, "\(tab), \(context)", file: file, line: line)
        }
        XCTAssertEqual(element("tab-feed").frame.midY, element("tab-account").frame.midY, accuracy: 1,
                       "the bar's buttons are in one row, \(context)", file: file, line: line)
    }

    // MARK: - The shell

    /// Music, Feed and Account each turned portrait, landscape, portrait: regular, wide, regular,
    /// with the navigation rail every time.
    func testRotateOnEveryTab() {
        launch()
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home")
        let turns: [(UIDeviceOrientation, String)] = [(.portrait, "regular"), (.landscapeLeft, "wide"), (.portrait, "regular")]
        for tab in ["tab-music", "tab-feed", "tab-account"] {
            tap(tab)
            // The tap has taken before the device turns, so a failure below means the turn lost the destination.
            XCTAssertTrue(becomesSelected(tab), "\(tab) became the selected destination")
            for (orientation, mode) in turns {
                rotate(orientation)
                XCTAssertTrue(waitForLayoutMode(mode), "\(tab) in \(mode): \(probe())")
                assertNavRail("\(tab), \(mode)")
                // The rail's accessibility values can trail the rotation's relayout by a frame or two.
                XCTAssertTrue(becomesSelected(tab, timeout: 2), "\(tab) is still the selected destination in \(mode)")
            }
        }
    }

    /// Whether the element reports itself selected within `timeout`.
    private func becomesSelected(_ identifier: String, timeout: TimeInterval = 5) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        repeat {
            if element(identifier).isSelected { return true }
            Thread.sleep(forTimeInterval: 0.2)
        } while Date() < deadline
        return false
    }

    /// A window as narrow as an iPhone gets the iPhone layout: the bottom bar and no rail.
    func testCompactWindowMatchesPhoneLayout() {
        launch(["--uitest-window=375x812"])
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home")
        XCTAssertEqual(probe(), "compact;375x812")
        assertNavBar("375 x 812")
        XCTAssertLessThanOrEqual(element("start-button").frame.width, 375, "Music home is laid out for the test window")
        tap("tab-account")
        assertNavBar("375 x 812, Account")
        XCTAssertTrue(element("tab-account").isSelected)
    }

    /// Crossing the 640 pt boundary and turning the device rebuild nothing: the selected destination and a
    /// running session survive. The same promise for the feed's clip and search text and for the stage's
    /// layout probe is tested by social and stage in their own files, with the probes they add.
    func testModeChangesKeepState() {
        // (a) A window resized across the boundary and back, on Account.
        launch(["--uitest-window-cycle=834x1194,600x1194,834x1194"])
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home")
        XCTAssertEqual(probe(), "regular;834x1194")
        tap("tab-account")
        assertNavRail("834 wide")
        tap("uitest-resize")
        XCTAssertTrue(waitForLayoutMode("compact"), probe())
        assertNavBar("600 wide")
        XCTAssertTrue(element("tab-account").isSelected, "Account is still selected at 600")
        tap("uitest-resize")
        XCTAssertTrue(waitForLayoutMode("regular"), probe())
        assertNavRail("834 wide again")
        XCTAssertTrue(element("tab-account").isSelected, "Account is still selected back at 834")

        // (b) The same resize with a session running: the session is not restarted.
        tap("tab-music")
        tap("start-button")
        XCTAssertTrue(element("close-button").waitForExistence(timeout: 10), "the stage")
        for width in ["834", "600", "834"] {
            tap("uitest-resize")
            XCTAssertTrue(element("close-button").waitForExistence(timeout: 5), "the session is still running at \(width)")
            XCTAssertFalse(element("start-button").exists, "Music home is not back at \(width)")
            XCTAssertFalse(element("nav-rail").exists, "no rail over the stage at \(width)")
        }
        app.terminate()

        // (c) The full window turned with a session running.
        launch()
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home")
        rotate(.landscapeLeft)
        tap("start-button")
        XCTAssertTrue(element("close-button").waitForExistence(timeout: 10), "the stage in landscape")
        for orientation in [UIDeviceOrientation.portrait, .landscapeLeft] {
            rotate(orientation)
            XCTAssertTrue(element("close-button").waitForExistence(timeout: 5), "the session survives the turn")
            XCTAssertFalse(element("start-button").exists, "Music home is not back after the turn")
        }
        tap("close-button")
        XCTAssertTrue(element("start-button").waitForExistence(timeout: 10), "Music home after the session")
        assertNavRail("after the session, landscape")
    }
}
