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
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: false, starting: false, sheetOpen: true),
                       [.openSettings, .openStore, .openInstrumentFile])
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: true, starting: false, sheetOpen: false), [])
        XCTAssertEqual(HomeUIModel.enabledCommands(sessionRunning: false, starting: true, sheetOpen: false), [])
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
