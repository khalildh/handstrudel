import Combine
import XCTest
@testable import HandStrudel

// Owner: home. docs/ipad-native.md, sections 3.1, 4.5 and 6.1.

final class HomeLayoutTests: XCTestCase {
    // MARK: - Music home columns

    func testWideContentHasTwoColumns() {
        // 11-inch landscape: 1194 - 88 = 1106.
        let landscape = HomeColumns.make(contentWidth: 1106, mode: .wide)
        XCTAssertEqual(landscape.leading, 618)
        XCTAssertEqual(landscape.trailing, 400)
        XCTAssertTrue(landscape.isTwoColumns)

        // 13-inch portrait: 1024 - 88 = 936.
        let portrait13 = HomeColumns.make(contentWidth: 936, mode: .wide)
        XCTAssertEqual(portrait13.leading, 448)
        XCTAssertEqual(portrait13.trailing, 400)

        // The narrowest wide window: 1000 - 88 = 912.
        XCTAssertEqual(HomeColumns.make(contentWidth: 912, mode: .wide).leading, 424)

        // 13-inch landscape: the leading column stops at the readable width and the pair is centred.
        let landscape13 = HomeColumns.make(contentWidth: 1366 - 88, mode: .wide)
        XCTAssertEqual(landscape13.leading, 640)
        XCTAssertEqual(landscape13.trailing, 400)
    }

    func testRegularContentHasOneReadableColumn() {
        for width: CGFloat in [911, 834 - 88, 744 - 88, 640 - 88] {
            let columns = HomeColumns.make(contentWidth: width, mode: .regular)
            XCTAssertNil(columns.trailing, "\(width)")
            XCTAssertEqual(columns.leading, min(640, width - 48), "\(width)")
            XCTAssertEqual(columns.heroHeight, 300, "\(width)")
        }
    }

    func testCompactIsThePhoneLayout() {
        for width: CGFloat in [320, 375, 390, 440, 590, 1100] {
            let columns = HomeColumns.make(contentWidth: width, mode: .compact)
            XCTAssertTrue(columns.isCompact, "\(width)")
            XCTAssertFalse(columns.isTwoColumns, "\(width)")
            XCTAssertEqual(columns.heroHeight, 225, "\(width)")
            XCTAssertEqual(columns.artworkScale, 1, "\(width)")
        }
    }

    func testCarouselHeightAndArtworkScale() {
        let wide = HomeColumns.make(contentWidth: 1106, mode: .wide)
        XCTAssertEqual(wide.heroHeight, 340)
        XCTAssertEqual(wide.artworkScale, 1.5)
        let regular = HomeColumns.make(contentWidth: 746, mode: .regular)
        XCTAssertEqual(regular.artworkScale, 300.0 / 225.0, accuracy: 0.0001)
    }

    func testShortWindowsGetAShorterCarousel() {
        // A 700 x 600 Stage Manager window: 40 % of 600.
        XCTAssertEqual(HomeColumns.make(contentWidth: 700 - 88, mode: .regular, contentHeight: 600).heroHeight, 240)
        // Never under the phone's 225.
        XCTAssertEqual(HomeColumns.make(contentWidth: 700 - 88, mode: .regular, contentHeight: 400).heroHeight, 225)
        // 11-inch portrait and landscape keep the full heights.
        XCTAssertEqual(HomeColumns.make(contentWidth: 834 - 88, mode: .regular, contentHeight: 1194).heroHeight, 300)
        XCTAssertEqual(HomeColumns.make(contentWidth: 1194 - 88, mode: .wide, contentHeight: 834).heroHeight, 340)
        // A short wide window.
        XCTAssertEqual(HomeColumns.make(contentWidth: 1100 - 88, mode: .wide, contentHeight: 700).heroHeight, 294)
        // The phone never changes.
        XCTAssertEqual(HomeColumns.make(contentWidth: 375, mode: .compact, contentHeight: 480).heroHeight, 225)
        // The artwork follows the carousel.
        let short = HomeColumns.make(contentWidth: 612, mode: .regular, contentHeight: 600)
        XCTAssertEqual(short.artworkScale, 240.0 / 225.0, accuracy: 0.0001)
    }

    func testLibraryTilesPerRow() {
        // The 400 pt trailing column: 2 x 2, or one per row at accessibility sizes.
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 400, accessibilityText: false), 2)
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 400, accessibilityText: true), 1)
        // The 640 pt single column: one row of four, or 2 x 2 at accessibility sizes.
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 640, accessibilityText: false), 4)
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 640, accessibilityText: true), 2)
        // Room for three gives two, so four tiles never leave a lone one.
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 480, accessibilityText: false), 2)
        XCTAssertEqual(HomeColumns.libraryTilesPerRow(columnWidth: 200, accessibilityText: false), 1)
    }

    func testDailyCardThumbnailCount() {
        XCTAssertEqual(HomeColumns.dailyThumbnailCount(cardWidth: 358, mode: .regular), 4)
        XCTAssertEqual(HomeColumns.dailyThumbnailCount(cardWidth: 400, mode: .wide), 5)
        XCTAssertEqual(HomeColumns.dailyThumbnailCount(cardWidth: 640, mode: .regular), 6)
        XCTAssertEqual(HomeColumns.dailyThumbnailCount(cardWidth: 2000, mode: .wide), 6)
        // Every phone keeps four, however wide.
        for width: CGFloat in [288, 358, 408, 640] {
            XCTAssertEqual(HomeColumns.dailyThumbnailCount(cardWidth: width, mode: .compact), 4, "\(width)")
        }
    }

    // MARK: - Home commands

    @MainActor
    func testHomeCommandsFollowTheSession() {
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: false, starting: false, sheetOpen: false),
                       [.openSettings, .openStore, .openInstrumentFile, .startSession])
        // The Store, the importer and Start Session present from the root, which shows one presentation at a
        // time: they wait while a sheet or popover of the root or of Music home is up.
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: false, starting: false, sheetOpen: true),
                       [.openSettings])
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: true, starting: false, sheetOpen: false), [])
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: false, starting: true, sheetOpen: false), [])
    }

    @MainActor
    func testTheShellCoversHome() {
        XCTAssertFalse(HomeUIModel.shellCoversHome(onMusic: true, sessionRunning: false, starting: false, sheetOpen: false))
        XCTAssertTrue(HomeUIModel.shellCoversHome(onMusic: false, sessionRunning: false, starting: false, sheetOpen: false))
        XCTAssertTrue(HomeUIModel.shellCoversHome(onMusic: true, sessionRunning: true, starting: false, sheetOpen: false))
        XCTAssertTrue(HomeUIModel.shellCoversHome(onMusic: true, sessionRunning: false, starting: true, sheetOpen: false))
        XCTAssertTrue(HomeUIModel.shellCoversHome(onMusic: true, sessionRunning: false, starting: false, sheetOpen: true))
    }

    @MainActor
    func testHomeKeysNeedNothingCovering() {
        XCTAssertTrue(HomeUIModel.homeKeysActive(shellCovers: false, starting: false, homePresentationOpen: false))
        XCTAssertFalse(HomeUIModel.homeKeysActive(shellCovers: true, starting: false, homePresentationOpen: false))
        XCTAssertFalse(HomeUIModel.homeKeysActive(shellCovers: false, starting: true, homePresentationOpen: false))
        XCTAssertFalse(HomeUIModel.homeKeysActive(shellCovers: false, starting: false, homePresentationOpen: true))
    }

    // MARK: - Store

    @MainActor
    func testStoreCardArrangement() {
        typealias Arrangement = StoreView.CardArrangement
        XCTAssertEqual(Arrangement.make(contentWidth: 499, isRegular: true),
                       Arrangement(sideBySide: false, stackedPlanTiles: false))
        XCTAssertEqual(Arrangement.make(contentWidth: 500, isRegular: true),
                       Arrangement(sideBySide: true, stackedPlanTiles: true))
        XCTAssertEqual(Arrangement.make(contentWidth: 639, isRegular: true),
                       Arrangement(sideBySide: true, stackedPlanTiles: true))
        XCTAssertEqual(Arrangement.make(contentWidth: 640, isRegular: true),
                       Arrangement(sideBySide: true, stackedPlanTiles: false))
        // Compact keeps today's stacked cards, however wide.
        XCTAssertEqual(Arrangement.make(contentWidth: 800, isRegular: false),
                       Arrangement(sideBySide: false, stackedPlanTiles: false))
    }

    // MARK: - Router
    @MainActor
    func testACommandNobodyEnabledIsDropped() {
        let router = AppCommandRouter()
        var received: [AppCommand] = []
        let subscription = router.events.sink { received.append($0) }
        defer { subscription.cancel() }

        router.send(.showLoops)
        XCTAssertEqual(received, [])

        router.setEnabled([.showLoops], for: .stage)
        router.send(.showLoops)
        router.send(.showPresets)
        XCTAssertEqual(received, [.showLoops])
    }

    @MainActor
    func testOneOwnersSetDoesNotClearAnothers() {
        let router = AppCommandRouter()
        router.setEnabled([.showFeed, .showMusic, .showAccount], for: .shell)
        router.setEnabled([.recordTake, .endSession], for: .stage)
        XCTAssertEqual(router.enabled, [.showFeed, .showMusic, .showAccount, .recordTake, .endSession])

        router.setEnabled([], for: .stage)
        XCTAssertEqual(router.enabled, [.showFeed, .showMusic, .showAccount])

        router.setEnabled([.feedNext], for: .feed)
        router.setEnabled([.showMusic], for: .shell)
        XCTAssertEqual(router.enabled, [.showMusic, .feedNext])
    }

    @MainActor
    func testACommandTwoOwnersEnableStaysUntilBothDropIt() {
        let router = AppCommandRouter()
        router.setEnabled([.escape], for: .stage)
        router.setEnabled([.escape], for: .feed)
        router.setEnabled([], for: .stage)
        XCTAssertTrue(router.enabled.contains(.escape))
        router.setEnabled([], for: .feed)
        XCTAssertFalse(router.enabled.contains(.escape))
    }

    func testEveryCommandHasItsOwnName() {
        XCTAssertEqual(AppCommand.allCases.count, 25)
        XCTAssertEqual(Set(AppCommand.allCases.map(\.rawValue)).count, 25)
    }
}
