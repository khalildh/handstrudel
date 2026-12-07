import CoreGraphics
import XCTest
@testable import HandStrudel

// Owner: social (written by the foundation). The table of docs/ipad-native.md, section 3.3.
// Also `FeedInspectorState.afterPageChange`: what the open inspector becomes when the feed pages.

final class FeedLayoutTests: XCTestCase {
    private func rect(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
        CGRect(x: x, y: y, width: w, height: h)
    }

    /// One row of the table: the content size, then the stage and the rail with the inspector closed and open.
    /// `open` is nil where an inspector is not a column at that size; opening it then changes nothing.
    private func expect(_ width: CGFloat, _ height: CGFloat, _ mode: LayoutMode,
                        closed: CGRect, railOutside: Bool, open: CGRect?, railOutsideWhenOpen: Bool = false,
                        file: StaticString = #filePath, line: UInt = #line) {
        let content = CGSize(width: width, height: height)
        let without = FeedLayout.make(content: content, mode: mode, inspectorOpen: false)
        XCTAssertEqual(without.stage, closed, "stage, closed", file: file, line: line)
        XCTAssertEqual(without.railOutside, railOutside, "rail, closed", file: file, line: line)
        XCTAssertEqual(without.inspectorInline, open != nil, "inline", file: file, line: line)
        XCTAssertEqual(without.inspector, .zero, "inspector, closed", file: file, line: line)

        let with = FeedLayout.make(content: content, mode: mode, inspectorOpen: true)
        XCTAssertEqual(with.inspectorInline, open != nil, "inline", file: file, line: line)
        if let open {
            XCTAssertEqual(with.stage, open, "stage, open", file: file, line: line)
            XCTAssertEqual(with.railOutside, railOutsideWhenOpen, "rail, open", file: file, line: line)
            XCTAssertEqual(with.inspector, rect(width - 380, 0, 380, height), "inspector, open", file: file, line: line)
        } else {
            XCTAssertEqual(with, without, "an inspector that is not inline takes no room", file: file, line: line)
        }
    }

    func testLandscape() {
        expect(1106, 834, .wide, closed: rect(361, 0, 384, 834), railOutside: true,
               open: rect(171, 0, 384, 834), railOutsideWhenOpen: true)
        expect(1045, 744, .wide, closed: rect(351, 0, 343, 744), railOutside: true,
               open: rect(161, 0, 343, 744), railOutsideWhenOpen: true)
        expect(1278, 1024, .wide, closed: rect(403, 0, 472, 1024), railOutside: true,
               open: rect(213, 0, 472, 1024), railOutsideWhenOpen: true)
    }

    func testPortrait() {
        expect(732, 1180, .regular, closed: rect(94, 0, 544, 1180), railOutside: true, open: rect(0, 209, 352, 762))
        expect(746, 1194, .regular, closed: rect(98, 0, 551, 1194), railOutside: true, open: rect(0, 201, 366, 793))
        expect(656, 1133, .regular, closed: rect(67, 0, 522, 1133), railOutside: false, open: nil)
        expect(936, 1366, .wide, closed: rect(153, 0, 630, 1366), railOutside: true, open: rect(0, 81, 556, 1204))
    }

    func testResizableWindows() {
        expect(700, 900, .regular, closed: rect(143, 0, 415, 900), railOutside: true, open: rect(0, 104, 320, 693))
        expect(612, 600, .regular, closed: rect(168, 0, 276, 600), railOutside: true, open: nil)
        expect(552, 480, .regular, closed: rect(166, 0, 221, 480), railOutside: true, open: nil)
    }

    func testCompactIsThePhoneLayout() {
        for open in [false, true] {
            let result = FeedLayout.make(content: CGSize(width: 390, height: 844), mode: .compact, inspectorOpen: open)
            XCTAssertEqual(result.stage, rect(0, 0, 390, 844))
            XCTAssertFalse(result.railOutside)
            XCTAssertFalse(result.inspectorInline)
            XCTAssertEqual(result.inspector, .zero)
        }
    }

    func testInspectorIsAColumnFrom700Points() {
        XCTAssertFalse(FeedLayout.make(content: CGSize(width: 699, height: 900), mode: .regular, inspectorOpen: true).inspectorInline)
        XCTAssertTrue(FeedLayout.make(content: CGSize(width: 700, height: 900), mode: .regular, inspectorOpen: true).inspectorInline)
    }

    func testClipsCloseToTheViewportFillIt() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 0.4621, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 1.5, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4621, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.5625, viewportAspect: 0.4615, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.5622, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.45, viewportAspect: 0.4615, requestedFit: false), .fill)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4604, requestedFit: false), .fill)
    }

    func testOtherClipsAreFittedOverBlur() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.6985, viewportAspect: 0.4615, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.333, viewportAspect: 0.4615, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.7074, requestedFit: false), .fitOverBlur)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.778, viewportAspect: 0.4621, requestedFit: false), .fitOverBlur)
    }

    func testARequestedFitIsAlwaysPlainFit() {
        XCTAssertEqual(FeedLayout.gravity(clipAspect: nil, viewportAspect: 0.4621, requestedFit: true), .fit)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 0.4615, viewportAspect: 0.4621, requestedFit: true), .fit)
        XCTAssertEqual(FeedLayout.gravity(clipAspect: 1.778, viewportAspect: 0.4621, requestedFit: true), .fit)
    }

    // MARK: The inspector when the feed pages

    private let first = UUID()
    private let second = UUID()

    private func state(_ kind: FeedInspectorKind, on clip: UUID) -> FeedInspectorState {
        FeedInspectorState(kind: kind, clipID: clip, presentedInline: true)
    }

    func testTheSameClipKeepsTheInspector() {
        for kind in [FeedInspectorKind.comments, .creator, .sound, .instrument] {
            let open = state(kind, on: first)
            XCTAssertEqual(open.afterPageChange(to: first, composerHasText: false, wideDefault: false), open)
            XCTAssertEqual(open.afterPageChange(to: first, composerHasText: true, wideDefault: true), open)
        }
    }

    func testCommentsFollowTheNewClip() {
        for wide in [false, true] {
            XCTAssertEqual(state(.comments, on: first).afterPageChange(to: second, composerHasText: false, wideDefault: wide),
                           state(.comments, on: second))
        }
    }

    func testUnsentTextKeepsCommentsOnThePreviousClip() {
        for wide in [false, true] {
            XCTAssertEqual(state(.comments, on: first).afterPageChange(to: second, composerHasText: true, wideDefault: wide),
                           state(.comments, on: first))
        }
    }

    func testOtherScreensCloseOrGiveWayToComments() {
        for kind in [FeedInspectorKind.creator, .sound, .instrument] {
            let open = state(kind, on: first)
            XCTAssertNil(open.afterPageChange(to: second, composerHasText: false, wideDefault: false))
            XCTAssertNil(open.afterPageChange(to: second, composerHasText: true, wideDefault: false))
            XCTAssertEqual(open.afterPageChange(to: second, composerHasText: false, wideDefault: true),
                           state(.comments, on: second))
        }
    }

    func testPresentationStyleIsKept() {
        let sheet = FeedInspectorState(kind: .sound, clipID: first, presentedInline: false)
        XCTAssertEqual(sheet.afterPageChange(to: second, composerHasText: false, wideDefault: true)?.presentedInline, false)
    }

    func testAClipEndingAdvancesOnlyPastComments() {
        // No inspector, or one shown as a sheet (which pauses the feed anyway): the feed advances as on iPhone.
        XCTAssertTrue(FeedInspectorState.allowsAutoAdvance(nil, commentsEngaged: false))
        XCTAssertTrue(FeedInspectorState.allowsAutoAdvance(nil, commentsEngaged: true))
        let sheet = FeedInspectorState(kind: .sound, clipID: first, presentedInline: false)
        XCTAssertTrue(FeedInspectorState.allowsAutoAdvance(sheet, commentsEngaged: false))
        // Comments follow the clips unless the user is reading or writing them.
        XCTAssertTrue(FeedInspectorState.allowsAutoAdvance(state(.comments, on: first), commentsEngaged: false))
        XCTAssertFalse(FeedInspectorState.allowsAutoAdvance(state(.comments, on: first), commentsEngaged: true))
        // A creator, sound or instrument column is never taken away by a clip ending.
        for kind in [FeedInspectorKind.creator, .sound, .instrument] {
            XCTAssertFalse(FeedInspectorState.allowsAutoAdvance(state(kind, on: first), commentsEngaged: false))
            XCTAssertFalse(FeedInspectorState.allowsAutoAdvance(state(kind, on: first), commentsEngaged: true))
        }
    }

    func testClipGridColumns() {
        XCTAssertEqual(ClipGrid.columns(adaptive: false, accessibilitySize: false).count, 3)
        XCTAssertEqual(ClipGrid.columns(adaptive: false, accessibilitySize: true).count, 2)
        XCTAssertEqual(ClipGrid.columns(adaptive: true, accessibilitySize: false).count, 1, "one adaptive item")
    }

    func testDailyTakeThumbnailsFillTheRow() {
        XCTAssertEqual(DailySoundCard.thumbnailCount(rowWidth: 200), 4, "never fewer than today's four")
        XCTAssertEqual(DailySoundCard.thumbnailCount(rowWidth: 368), 5, "the 400 pt home column")
        XCTAssertEqual(DailySoundCard.thumbnailCount(rowWidth: 600), 6, "never more than six")
    }
}

/// Account settings: one array drawn as the gear menu (compact) and as the list (regular), section 3.1.
final class AccountSettingsTests: XCTestCase {
    private func ids(signedIn: Bool, moderator: Bool, regular: Bool) -> [String] {
        AccountSettings.items(signedIn: signedIn, moderator: moderator, regular: regular, handlers: .init()).map(\.id)
    }

    func testCompactIsTodaysMenu() {
        XCTAssertEqual(ids(signedIn: true, moderator: true, regular: false), [
            "account-appearance", "account-analytics", "account-notifications", "account-blocked",
            "account-sign-out", "account-delete", "profile-moderation",
            "account-guidelines", "account-terms", "account-review", "account-help",
        ])
        XCTAssertEqual(ids(signedIn: false, moderator: false, regular: false), [
            "account-appearance", "account-analytics", "account-notifications",
            "account-guidelines", "account-terms", "account-review", "account-help",
        ])
    }

    func testTheListAddsStoreAndEndsWithSignOutAndDelete() {
        XCTAssertEqual(ids(signedIn: true, moderator: true, regular: true), [
            "account-appearance", "account-analytics", "account-notifications", "account-store", "account-blocked",
            "profile-moderation", "account-guidelines", "account-terms", "account-review", "account-help",
            "account-sign-out", "account-delete",
        ])
    }

    func testAGuestListHasNoAccountItems() {
        XCTAssertEqual(ids(signedIn: false, moderator: true, regular: true), [
            "account-appearance", "account-analytics", "account-notifications", "account-store",
            "account-guidelines", "account-terms", "account-review", "account-help",
        ])
    }

    func testBothRenderingsHaveTheSameItemsApartFromStore() {
        for signedIn in [false, true] {
            for moderator in [false, true] {
                let menu = Set(ids(signedIn: signedIn, moderator: moderator, regular: false))
                let list = Set(ids(signedIn: signedIn, moderator: moderator, regular: true))
                XCTAssertEqual(list.subtracting(menu), ["account-store"])
                XCTAssertTrue(menu.isSubset(of: list))
            }
        }
    }

    func testListenRowFollowsNotificationsInBothRenderings() {
        func ids(regular: Bool) -> [String] {
            AccountSettings.items(signedIn: true, moderator: false, regular: regular, listen: true, handlers: .init())
                .map(\.id)
        }
        XCTAssertEqual(ids(regular: false), [
            "account-appearance", "account-analytics", "account-notifications", "listen-settings-row",
            "account-blocked", "account-sign-out", "account-delete",
            "account-guidelines", "account-terms", "account-review", "account-help",
        ])
        XCTAssertEqual(ids(regular: true), [
            "account-appearance", "account-analytics", "account-notifications", "listen-settings-row",
            "account-store", "account-blocked", "account-guidelines", "account-terms", "account-review",
            "account-help", "account-sign-out", "account-delete",
        ])
    }

    func testListenRowRunsItsHandler() {
        var opened = false
        let items = AccountSettings.items(signedIn: false, moderator: false, regular: true, listen: true,
                                          handlers: .init(listen: { opened = true }))
        guard case .perform(let perform)? = items.first(where: { $0.id == AccountSettings.listenID })?.action else {
            return XCTFail("no Listen row")
        }
        perform()
        XCTAssertTrue(opened)
    }

    func testOnlyDeleteIsDestructive() {
        let items = AccountSettings.items(signedIn: true, moderator: true, regular: true, handlers: .init())
        XCTAssertEqual(items.filter(\.destructive).map(\.id), ["account-delete"])
    }
}
