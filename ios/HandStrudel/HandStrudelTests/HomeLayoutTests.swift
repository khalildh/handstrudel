import Combine
import XCTest
@testable import HandStrudel

// Owner: home (written by the foundation). docs/ipad-native.md, sections 4.5 and 6.1.
// Still to be added by home, with the code they test: the Music home column widths and the daily card's
// thumbnail count.

final class HomeLayoutTests: XCTestCase {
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
