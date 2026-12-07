import SwiftUI
import XCTest
@testable import HandStrudel

/// Listen (docs/listen.md 7.3), checked against the shared contract `shared/listen/contract.json`.
@MainActor
final class ListenTests: XCTestCase {
    static let repoRoot = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent()      // HandStrudelTests
        .deletingLastPathComponent()      // HandStrudel (project)
        .deletingLastPathComponent()      // ios
        .deletingLastPathComponent()      // repo root

    private var defaultsSuite: String!
    private var defaults: UserDefaults!

    override func setUp() async throws {
        defaultsSuite = "ListenTests-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: defaultsSuite)
    }

    override func tearDown() async throws {
        defaults.removePersistentDomain(forName: defaultsSuite)
    }

    private func contract() throws -> [String: Any] {
        let url = Self.repoRoot.appendingPathComponent("shared/listen/contract.json")
        return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    private func samplePage() throws -> [ListenTrack] {
        let page = try XCTUnwrap(contract()["sample_page"])
        return try JSONDecoder().decode([ListenTrack].self, from: JSONSerialization.data(withJSONObject: page))
    }

    private func encoded(_ params: ListenTracksParams) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(params)) as? [String: Any])
    }

    static func tracks(_ count: Int, offset: Int = 0) -> [ListenTrack] {
        (0..<count).map { position in
            let n = offset + position + 1
            return ListenTrack(id: UUID(uuidString: String(format: "00000000-0000-4000-8000-%012ld", n))!,
                               userId: UUID(uuidString: String(format: "00000000-0000-4000-9000-%012ld", n))!,
                               username: "creator\(n)", displayName: nil, avatarKey: nil,
                               videoKey: "videos/creator\(n)/\(n).mp4", thumbKey: nil, caption: "Track \(n)",
                               instrument: nil, instrumentSpecName: nil, durationS: 30, likeCount: 0,
                               likedByMe: false, createdAt: "2026-12-01T10:00:\(String(format: "%02ld", 59 - n % 60))+00:00")
        }
    }

    // The engine defaults to nil: a default argument is evaluated outside the main actor.
    private func makePresence(_ service: ListenFixtureService, engine: FixturePlaybackEngine? = nil,
                              pageSize: Int = 20) -> ListenPresence {
        let engine = engine ?? FixturePlaybackEngine()
        let presence = ListenPresence(service: service, makeEngine: { engine }, defaults: defaults, pageSize: pageSize)
        presence.player.beforePlay = {}
        presence.isEnabled = { true }
        return presence
    }

    // MARK: Switches

    func testSwitchesDefaultOffAndCreatorControlsAreImpliedByListen() throws {
        XCTAssertEqual(RemoteConfigKeys.listen, "listen.enabled")
        XCTAssertEqual(RemoteConfigKeys.listenCreatorControls, "listen.creator_controls")
        XCTAssertEqual(RemoteConfigKeys.defaults[RemoteConfigKeys.listen], .bool(false))
        XCTAssertEqual(RemoteConfigKeys.defaults[RemoteConfigKeys.listenCreatorControls], .bool(false))
        let switches = try XCTUnwrap(contract()["switches"] as? [String: [String: Any]])
        XCTAssertEqual(switches["enabled"]?["key"] as? String, RemoteConfigKeys.listen)
        XCTAssertEqual(switches["creator_controls"]?["key"] as? String, RemoteConfigKeys.listenCreatorControls)
        XCTAssertEqual(switches["enabled"]?["default"] as? Bool, false)
        XCTAssertEqual(switches["creator_controls"]?["default"] as? Bool, false)

        let config = RemoteConfig(appVersion: "1.0.3", installID: "2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10", cacheURL: nil,
                                  fetcher: RemoteFetcher(fetch: { _ in throw URLError(.notConnectedToInternet) }))
        XCTAssertFalse(config.listenEnabled)
        XCTAssertFalse(config.listenCreatorControls)

        config.apply(rows: [RemoteConfigRow(id: 1, key: RemoteConfigKeys.listenCreatorControls, value: .bool(true),
                                            rolloutPercent: 100, priority: 0)])
        XCTAssertFalse(config.listenEnabled)
        XCTAssertTrue(config.listenCreatorControls)

        config.apply(rows: [RemoteConfigRow(id: 2, key: RemoteConfigKeys.listen, value: .bool(true),
                                            rolloutPercent: 100, priority: 0)])
        XCTAssertTrue(config.listenEnabled)
        XCTAssertTrue(config.listenCreatorControls, "creator controls are implied by listen.enabled")

        // A wrongly typed value is skipped, leaving the default.
        config.apply(rows: [RemoteConfigRow(id: 3, key: RemoteConfigKeys.listen, value: .string("true"),
                                            rolloutPercent: 100, priority: 0)])
        XCTAssertFalse(config.listenEnabled)
    }

    func testOpenIsRefusedWhileTheSwitchIsOff() {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        presence.isEnabled = { false }
        presence.open(.browse, host: "feed", viewer: nil)
        XCTAssertFalse(presence.isPresented)
        XCTAssertNil(presence.hostID)
    }

    // MARK: Contract

    func testSamplePageDecodesIncludingANullDuration() throws {
        let page = try samplePage()
        XCTAssertEqual(page.count, 3)
        XCTAssertEqual(page[0].id, UUID(uuidString: "00000000-0000-4000-8000-000000000001"))
        XCTAssertEqual(page[0].durationS, 42.5)
        XCTAssertEqual(page[0].durationText, "0:43")
        XCTAssertEqual(page[1].durationS, 15)
        XCTAssertTrue(page[1].likedByMe)
        XCTAssertEqual(page[1].likeCount, 3)
        XCTAssertNil(page[2].durationS)
        XCTAssertNil(page[2].durationText)
        XCTAssertNil(page[2].thumbURL)
        XCTAssertEqual(page[2].createdAt, "2026-11-29T08:00:00+00:00")
        XCTAssertEqual(page[0].mediaURL, SocialConfig.mediaURL(page[0].videoKey))
    }

    func testRowLabelsAndTitlesMatchTheContract() throws {
        let page = try samplePage()
        let labels = try XCTUnwrap(contract()["sample_row_labels"] as? [String])
        XCTAssertEqual(page.map { $0.rowLabel() }, labels)
        XCTAssertEqual(page.map(\.title), ["night wheel", "Performance", "Night Glass"])
        XCTAssertEqual(page[0].rowLabel(playing: true), "night wheel, by @lina, 0:43, Playing")
        XCTAssertEqual(page[2].rowLabel(noSound: true), "Night Glass, by @lina, No sound")
    }

    func testTitleFallsBackFromCaptionToInstrumentFileToInstrument() {
        var track = Self.tracks(1)[0]
        track.caption = "  "
        track.instrumentSpecName = "Glass Steps"
        track.instrument = "Pad"
        XCTAssertEqual(track.title, "Glass Steps")
        track.instrumentSpecName = ""
        XCTAssertEqual(track.title, "Pad")
        XCTAssertEqual(track.instrumentName, "Pad")
        track.instrument = nil
        XCTAssertEqual(track.title, ListenText.fallbackTitle)
        XCTAssertNil(track.instrumentName)
    }

    func testDurationsRoundHalfUp() {
        XCTAssertEqual(ListenFormat.time(42.5), "0:43")
        XCTAssertEqual(ListenFormat.time(15), "0:15")
        XCTAssertEqual(ListenFormat.time(59.5), "1:00")
        XCTAssertEqual(ListenFormat.time(125), "2:05")
        XCTAssertEqual(ListenFormat.time(0), "0:00")
        XCTAssertEqual(ListenFormat.time(-.infinity), "0:00")
    }

    func testStringsMatchTheContract() throws {
        let strings = try XCTUnwrap(contract()["strings"] as? [String: String])
        XCTAssertEqual(ListenText.all, strings)
        XCTAssertEqual(ListenMode.segments.map(\.title), [strings["mode_top"], strings["mode_latest"], strings["mode_following"]])
    }

    func testCursorsMatchTheContract() throws {
        let page = try samplePage()
        let expected = try XCTUnwrap(contract()["sample_next_cursor"] as? [String: [String: Any]])
        let top = try encoded(ListenTracksParams(mode: .top, creator: nil, after: ListenCursor(after: page[2], mode: .top),
                                                 limit: 20, appVersion: "1.0.3"))
        XCTAssertEqual(top["p_after_likes"] as? Int, expected["top"]?["p_after_likes"] as? Int)
        XCTAssertEqual(top["p_after_created_at"] as? String, expected["top"]?["p_after_created_at"] as? String)
        XCTAssertEqual((top["p_after_id"] as? String).flatMap(UUID.init(uuidString:)),
                       (expected["top"]?["p_after_id"] as? String).flatMap(UUID.init(uuidString:)))
        XCTAssertEqual(top["p_platform"] as? String, "ios")
        XCTAssertEqual(top["p_app_version"] as? String, "1.0.3")
        XCTAssertEqual(top["p_mode"] as? String, "top")
        XCTAssertNil(top["p_creator"])

        for mode in [ListenMode.latest, .following] {
            let params = try encoded(ListenTracksParams(mode: mode, creator: nil, after: ListenCursor(after: page[2], mode: mode),
                                                        limit: 20, appVersion: "1.0.3"))
            XCTAssertNil(params["p_after_likes"], "only Top pages by likes")
            XCTAssertEqual(params["p_after_created_at"] as? String, expected["latest"]?["p_after_created_at"] as? String)
            XCTAssertEqual((params["p_after_id"] as? String).flatMap(UUID.init(uuidString:)), page[2].id)
        }

        let creator = try encoded(ListenTracksParams(mode: .creator, creator: page[0].userId, after: nil, limit: 20))
        XCTAssertEqual((creator["p_creator"] as? String).flatMap(UUID.init(uuidString:)), page[0].userId)
        XCTAssertNil(creator["p_after_id"])
        XCTAssertNil(creator["p_after_created_at"])
        let first = try encoded(ListenTracksParams(mode: .latest, creator: page[0].userId, after: nil, limit: 20))
        XCTAssertNil(first["p_creator"], "a creator id is only sent in creator mode")

        XCTAssertEqual(ListenTracksParams(mode: .top, creator: nil, after: nil, limit: 50).p_limit, 30)
        XCTAssertEqual(ListenTracksParams(mode: .top, creator: nil, after: nil, limit: 0).p_limit, 1)
        let rpc = try XCTUnwrap(contract()["rpc"] as? [String: Any])
        XCTAssertEqual(rpc["name"] as? String, "listen_tracks")
        XCTAssertEqual(Set(rpc["modes"] as? [String] ?? []), Set(ListenMode.allCases.map(\.rawValue)))
    }

    func testMergingPagesDropsDuplicateIDs() throws {
        let page = try samplePage()
        let merged = ListenList.merge(Array(page.prefix(2)), [page[1], page[2], page[0]])
        XCTAssertEqual(merged.map(\.id), page.map(\.id))
    }

    func testServerErrorsMap() throws {
        let rpc = try XCTUnwrap(contract()["rpc"] as? [String: Any])
        let errors = try XCTUnwrap(rpc["errors"] as? [String: String])
        XCTAssertEqual(errors["off"], "LISTEN_OFF")
        XCTAssertEqual(errors["bad_request"], "LISTEN_BAD_REQUEST")
        XCTAssertEqual(ListenError.fromServer(message: "LISTEN_OFF"), .off)
        XCTAssertEqual(ListenError.fromServer(message: "LISTEN_BAD_REQUEST"), .badRequest)
        XCTAssertEqual(ListenError.fromServer(message: "permission denied"), .network)
        XCTAssertEqual(ListenError.fromServer(message: nil), .network)
        XCTAssertEqual(ListenError.from(URLError(.notConnectedToInternet)), .network)
        XCTAssertEqual(ListenError.from(ListenError.saveFailed), .saveFailed)
    }

    func testVisibilityCasesArePinnedInPgTAP() throws {
        let cases = try XCTUnwrap(contract()["visibility_cases"] as? [[String: Any]])
        let sql = try String(contentsOf: Self.repoRoot.appendingPathComponent("supabase/tests/database/listen.test.sql"),
                             encoding: .utf8)
        XCTAssertEqual(cases.count, 15)
        for item in cases {
            let id = try XCTUnwrap(item["id"] as? String)
            XCTAssertTrue(sql.contains("-- case:\(id)"), "listen.test.sql has no -- case:\(id)")
        }
    }

    func testFixtureEnvironment() throws {
        let off = try XCTUnwrap(ListenFixtureService.fromEnvironment([ListenFixtureService.environmentKey: "off"]))
        XCTAssertTrue(off.off)
        let page = try XCTUnwrap(contract()["sample_page"])
        let json = try XCTUnwrap(String(data: JSONSerialization.data(withJSONObject: page), encoding: .utf8))
        let fixture = try XCTUnwrap(ListenFixtureService.fromEnvironment([ListenFixtureService.environmentKey: json]))
        XCTAssertEqual(fixture.pages.count, 3)
        XCTAssertNil(ListenFixtureService.fromEnvironment([:]))
    }

    // MARK: Player (contract player_cases on FixturePlaybackEngine)

    func testPlayerCasesFromTheContract() async throws {
        let cases = try XCTUnwrap(contract()["player_cases"] as? [[String: Any]])
        XCTAssertEqual(cases.count, 17)
        for item in cases { try await runPlayerCase(item) }
    }

    private func runPlayerCase(_ item: [String: Any]) async throws {
        let name = try XCTUnwrap(item["id"] as? String)
        let count = try XCTUnwrap(item["queue"] as? Int, name)
        let start = try XCTUnwrap(item["index"] as? Int, name)
        let hasMore = item["has_more"] as? Bool ?? false
        let tracks = Self.tracks(count)
        let engine = FixturePlaybackEngine()
        let service = ListenFixtureService(tracks: tracks)
        // A page exactly as long as the queue says "there may be more".
        let presence = makePresence(service, engine: engine, pageSize: hasMore ? count : 20)
        presence.setViewer(UUID(uuidString: "00000000-0000-4000-8000-0000000000ff"))
        let list = presence.list(.segment(.top))
        await list.refresh()
        XCTAssertEqual(list.tracks.count, count, name)
        XCTAssertEqual(list.hasMore, hasMore, name)
        let player = presence.player
        presence.play(tracks[start], in: list)
        XCTAssertEqual(player.index, start, name)
        XCTAssertTrue(player.playing, name)
        if let position = item["position_s"] as? Double { engine.emit(.time(tracks[start].id, position)) }
        if let playing = item["playing"] as? Bool, !playing { player.pause() }

        switch try XCTUnwrap(item["action"] as? String, name) {
        case "previous":
            player.previous()
        case "ended":
            engine.finish()
        case "no_audio":
            engine.reportNoAudio()
        case "fail_x3":
            for _ in 0..<3 { engine.fail() }
        case "background_then_foreground":
            player.scenePhaseChanged(.background)
            player.scenePhaseChanged(.active)
        case "inactive_then_active":
            player.scenePhaseChanged(.inactive)
            player.scenePhaseChanged(.active)
        case "interruption_should_resume":
            player.interruptionBegan()
            player.interruptionEnded(shouldResume: true, sceneActive: true)
        case "http_404":
            let gone = tracks[start].id
            engine.fail(gone: true)
            XCTAssertFalse(list.tracks.contains { $0.id == gone }, "\(name): a gone row leaves the list too")
        case "switch_mode":
            presence.mode = .latest
            await presence.list(.segment(.latest)).refresh()
        case "refresh_source_list":
            await list.refresh()
        case "tap_row_0_of_other_list_of_2":
            let other = ListenList(key: .segment(.latest), service: ListenFixtureService(tracks: Self.tracks(2, offset: 100)),
                                   pageSize: 20, viewer: { nil })
            await other.refresh()
            presence.play(other.tracks[0], in: other)
        case "block_creator_of_index_0":
            try await presence.block(tracks[0])
        case let action:
            XCTFail("\(name): unknown action \(action)")
        }

        if let index = item["expect_index"] as? Int { XCTAssertEqual(player.index, index, name) }
        if let position = item["expect_position_s"] as? Double { XCTAssertEqual(player.position, position, accuracy: 0.001, name) }
        if let playing = item["expect_playing"] as? Bool { XCTAssertEqual(player.playing, playing, name) }
        if let queue = item["expect_queue"] as? Int { XCTAssertEqual(player.queue.count, queue, name) }
        if item["expect_load_more"] as? Bool == true { XCTAssertEqual(player.loadMoreRequests, 1, name) }
        if let failed = item["expect_failed"] as? [Int] {
            XCTAssertEqual(player.failedIDs, Set(failed.map { tracks[$0].id }), name)
        }
        if let error = item["expect_error"] as? String {
            XCTAssertEqual(error, "play_failed", name)
            XCTAssertEqual(player.error, .playFailed, name)
        }
        if item["expect_queue_excludes_creator"] as? Bool == true {
            XCTAssertFalse(player.queue.contains { $0.userId == tracks[0].userId }, name)
            XCTAssertFalse(list.tracks.contains { $0.userId == tracks[0].userId }, "\(name): and from the list")
        }
        presence.player.stop()
    }

    func testPlayStartsAgainFromTheFirstTrackAfterTheLastPage() async {
        let engine = FixturePlaybackEngine()
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)), engine: engine)
        let list = presence.list(.segment(.latest))
        await list.refresh()
        presence.play(list.tracks[1], in: list)
        engine.finish()
        XCTAssertFalse(presence.player.playing)
        XCTAssertTrue(presence.player.isAtEnd)
        presence.player.play()
        XCTAssertEqual(presence.player.index, 0)
        XCTAssertTrue(presence.player.playing)
        XCTAssertEqual(engine.current?.id, list.tracks[0].id)
    }

    func testTheNextTrackIsBufferedAndTheQueueGrowsFromTheListsNextRows() async {
        let engine = FixturePlaybackEngine()
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(3)), engine: engine)
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        XCTAssertEqual(engine.buffered?.id, list.tracks[1].id)
        engine.finish()
        XCTAssertEqual(presence.player.index, 1)
        XCTAssertEqual(engine.current?.id, list.tracks[1].id)
        XCTAssertEqual(engine.buffered?.id, list.tracks[2].id)
    }

    func testThreeFailuresShowTheErrorAndPlayRetries() async {
        let engine = FixturePlaybackEngine()
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(5)), engine: engine)
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        engine.fail()
        engine.emit(.started(list.tracks[1].id))   // a track that plays resets the count
        engine.fail()
        engine.fail()
        XCTAssertNil(presence.player.error)
        XCTAssertEqual(presence.player.index, 3)
        engine.fail()
        XCTAssertEqual(presence.player.error, .playFailed)
        XCTAssertFalse(presence.player.playing)
        presence.player.play()
        XCTAssertNil(presence.player.error)
        XCTAssertTrue(presence.player.playing)
    }

    // MARK: Presence

    func testCloseThenDoesNothingWhileListenIsClosed() {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        var ran = 0
        XCTAssertFalse(presence.closeThen { ran += 1 })
        presence.coverDidDismiss()
        XCTAssertEqual(ran, 0)
    }

    func testCloseThenClosesAndRunsOnceAfterTheCoverIsGone() async {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        presence.open(.browse, host: "feed", viewer: nil)
        XCTAssertTrue(presence.isPresented)
        XCTAssertEqual(presence.hostID, "feed")
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        var ran = 0
        XCTAssertTrue(presence.closeThen { ran += 1 })
        XCTAssertFalse(presence.isPresented)
        XCTAssertNil(presence.player.current, "closing stops playback")
        XCTAssertEqual(ran, 0, "the action waits for the cover to go")
        presence.coverDidDismiss()
        XCTAssertEqual(ran, 1)
        presence.coverDidDismiss()
        XCTAssertEqual(ran, 1)
        XCTAssertNil(presence.hostID)
    }

    func testASecondOpenPushesTheCreatorInsteadOfPresentingAgain() {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        presence.open(.browse, host: "feed", viewer: nil)
        let creator = Self.tracks(1)[0].userId
        presence.open(.creator(creator, username: "creator1"), host: "profile", viewer: nil)
        XCTAssertTrue(presence.isPresented)
        XCTAssertEqual(presence.hostID, "feed", "one Listen: the first host keeps it")
        XCTAssertEqual(presence.path, [ListenCreatorRoute(id: creator, username: "creator1")])
        presence.open(.creator(creator, username: "creator1"), host: "profile", viewer: nil)
        XCTAssertEqual(presence.path.count, 1)
    }

    func testOpeningACreatorStartsInCreatorMode() {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        let creator = Self.tracks(1)[0].userId
        presence.open(.creator(creator, username: nil), host: "profile", viewer: creator)
        XCTAssertEqual(presence.hostID, "profile")
        XCTAssertEqual(presence.path.map(\.id), [creator])
        XCTAssertEqual(presence.list(.creator(creator)).emptyState, .creatorOwn)
    }

    func testListenOffWhileOpenShowsUnavailableAndStops() async {
        let service = ListenFixtureService(tracks: Self.tracks(2))
        let presence = makePresence(service)
        presence.open(.browse, host: "feed", viewer: nil)
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        service.off = true
        let latest = presence.list(.segment(.latest))
        await latest.refresh()
        XCTAssertEqual(latest.phase, .off)
        XCTAssertTrue(presence.isOff)
        XCTAssertNil(presence.player.current)
    }

    func testListenOffInCreatorModeShowsUnavailableAtTheRoot() async {
        let service = ListenFixtureService(tracks: Self.tracks(2))
        let presence = makePresence(service)
        let creator = Self.tracks(1)[0].userId
        presence.open(.creator(creator, username: "creator1"), host: "profile", viewer: nil)
        XCTAssertEqual(presence.path.count, 1)
        service.off = true
        let list = presence.list(.creator(creator))
        await list.refresh()
        XCTAssertEqual(list.phase, .off)
        XCTAssertTrue(presence.isOff)
        XCTAssertTrue(presence.path.isEmpty, "the pushed creator screen goes, so the off state shows")
    }

    func testOpenWhileTheCoverIsStillGoingIsRefused() {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        presence.open(.browse, host: "feed", viewer: nil)
        var ran = 0
        XCTAssertTrue(presence.closeThen { ran += 1 })
        presence.open(.browse, host: "feed", viewer: nil)
        XCTAssertFalse(presence.isPresented, "no second presentation while the cover animates out")
        presence.coverDidDismiss()
        XCTAssertEqual(ran, 1)
        presence.open(.browse, host: "feed", viewer: nil)
        XCTAssertTrue(presence.isPresented)
        presence.close()
        presence.coverDidDismiss()
        XCTAssertEqual(ran, 1, "an action queued by an earlier close runs once")
    }

    func testClosingListenReleasesThePlayer() async {
        var made = 0
        let presence = ListenPresence(service: ListenFixtureService(tracks: Self.tracks(2)),
                                      makeEngine: { made += 1; return FixturePlaybackEngine() },
                                      defaults: defaults, pageSize: 20)
        presence.player.beforePlay = {}
        presence.isEnabled = { true }
        XCTAssertEqual(made, 0, "nothing is made until something plays")
        presence.open(.browse, host: "feed", viewer: nil)
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        XCTAssertEqual(made, 1)
        presence.close()
        presence.coverDidDismiss()
        presence.open(.browse, host: "feed", viewer: nil)
        let again = presence.list(.segment(.top))
        await again.refresh()
        presence.play(again.tracks[0], in: again)
        XCTAssertEqual(made, 2, "closing let go of the engine; the next play makes a new one")
    }

    func testReportsAndBlocksAreHandedToTheFeedWhenListenCloses() async throws {
        let tracks = Self.tracks(3)
        let presence = makePresence(ListenFixtureService(tracks: tracks))
        presence.open(.browse, host: "feed", viewer: UUID())
        let list = presence.list(.segment(.top))
        await list.refresh()
        try await presence.report(list.tracks[0], reason: .spam)
        try await presence.block(tracks[1])
        let changes = presence.takeCloseChanges()
        XCTAssertEqual(changes.reported, [tracks[0].id])
        XCTAssertEqual(changes.blockedCreators, [tracks[1].userId])
        XCTAssertTrue(presence.takeCloseChanges().isEmpty)

        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        func video(_ track: ListenTrack) throws -> Video {
            let row = """
            {"id":"\(track.id)","user_id":"\(track.userId)","video_key":"v.mp4","thumb_key":"t.jpg",
             "caption":"","like_count":0,"created_at":"2026-11-14T05:00:00Z"}
            """
            return try decoder.decode(Video.self, from: Data(row.utf8))
        }
        let model = FeedModel()
        model.videos = try tracks.map(video)
        model.current = 2
        ListenHooks.apply(changes, to: model)
        XCTAssertEqual(model.videos.map(\.id), [tracks[2].id], "the reported post and the blocked creator's posts go")
        XCTAssertEqual(model.current, 0, "the feed stays on the post it showed")
    }

    func testTopPagesFromTheServersLikeCountAfterAnUnlike() async throws {
        let liked = Self.tracks(2).map { track -> ListenTrack in
            var copy = track
            copy.likeCount = 1
            copy.likedByMe = true
            return copy
        }
        let service = ListenFixtureService(tracks: liked)
        let presence = makePresence(service, pageSize: 2)
        presence.open(.browse, host: "feed", viewer: UUID())
        let list = presence.list(.segment(.top))
        await list.refresh()
        XCTAssertTrue(list.hasMore)
        try await presence.toggleLike(list.tracks[1])
        XCTAssertEqual(list.tracks[1].likeCount, 0)
        await list.loadMore()
        XCTAssertEqual(service.cursors, [ListenCursor(likes: 1, createdAt: liked[1].createdAt, id: liked[1].id)])
    }

    func testEntryPointsAndCreatorControlsAreHiddenByDefault() throws {
        let config = RemoteConfig(appVersion: "1.0.3", installID: "2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10", cacheURL: nil,
                                  fetcher: RemoteFetcher(fetch: { _ in throw URLError(.notConnectedToInternet) }))
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        func video(hidden: Bool) throws -> Video {
            let row = """
            {"id":"\(UUID())","user_id":"\(UUID())","video_key":"v.mp4","thumb_key":"t.jpg",
             "caption":"","like_count":0,"hidden":\(hidden),"created_at":"2026-11-14T05:00:00Z"}
            """
            return try decoder.decode(Video.self, from: Data(row.utf8))
        }
        let posted = try video(hidden: false)
        let hidden = try video(hidden: true)
        // The header button, options item and "Play tracks" (own and public profiles) share this gate.
        XCTAssertFalse(ListenHooks.showsEntryPoints(config))
        XCTAssertFalse(ListenHooks.showsSettingsRow(config))
        XCTAssertFalse(ListenHooks.showsPostItem(for: posted, config: config))

        config.apply(rows: [RemoteConfigRow(id: 1, key: RemoteConfigKeys.listenCreatorControls, value: .bool(true),
                                            rolloutPercent: 100, priority: 0)])
        XCTAssertFalse(ListenHooks.showsEntryPoints(config))
        XCTAssertTrue(ListenHooks.showsSettingsRow(config))
        XCTAssertTrue(ListenHooks.showsPostItem(for: posted, config: config))
        XCTAssertFalse(ListenHooks.showsPostItem(for: hidden, config: config), "a hidden post can never be a track")
    }

    func testTheHeaderIconGivesWayAtAccessibilitySizesInCompactWidth() {
        XCTAssertTrue(ListenHooks.showsHeaderIcon(typeSize: .large, sizeClass: .compact))
        XCTAssertTrue(ListenHooks.showsHeaderIcon(typeSize: .accessibility3, sizeClass: .regular))
        XCTAssertFalse(ListenHooks.showsHeaderIcon(typeSize: .accessibility1, sizeClass: .compact))
    }

    func testLikesAreHandedToTheHostWhenListenCloses() async throws {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(2)))
        let viewer = UUID()
        presence.open(.browse, host: "feed", viewer: viewer)
        let list = presence.list(.segment(.top))
        await list.refresh()
        presence.play(list.tracks[0], in: list)
        try await presence.toggleLike(list.tracks[0])
        XCTAssertEqual(list.tracks[0].likeCount, 1)
        XCTAssertTrue(list.tracks[0].likedByMe)
        XCTAssertEqual(presence.player.current?.likedByMe, true)
        XCTAssertEqual(presence.takeLikeChanges(), [list.tracks[0].id: ListenLikeChange(liked: true, count: 1)])
        XCTAssertTrue(presence.takeLikeChanges().isEmpty)
    }

    func testALikeNeedsAnAccount() async {
        let presence = makePresence(ListenFixtureService(tracks: Self.tracks(1)))
        do {
            try await presence.toggleLike(Self.tracks(1)[0])
            XCTFail("signed out")
        } catch {
            XCTAssertEqual(error as? ListenError, .signedOut)
        }
    }

    func testTheLastSegmentIsRemembered() {
        let presence = makePresence(ListenFixtureService(tracks: []))
        XCTAssertEqual(presence.mode, .top, "the first open shows Top")
        presence.mode = .following
        let again = ListenPresence(service: ListenFixtureService(tracks: []), makeEngine: { FixturePlaybackEngine() },
                                   defaults: defaults)
        XCTAssertEqual(again.mode, .following)
    }

    // MARK: Lists and empty states

    func testFollowingNeedsAnAccountAndProbesFollows() async {
        let service = ListenFixtureService(tracks: [])
        let presence = makePresence(service)
        let signedOut = presence.list(.segment(.following))
        await signedOut.refresh()
        XCTAssertEqual(signedOut.phase, .signedOut)
        XCTAssertEqual(signedOut.emptyState, .signedOut)
        XCTAssertFalse(service.calls.contains { $0.hasPrefix("tracks:following") }, "signed out never asks")

        presence.setViewer(UUID())
        let none = presence.list(.segment(.following))
        await none.refresh()
        XCTAssertEqual(none.phase, .loaded)
        XCTAssertEqual(none.emptyState, .followingNone)

        service.follows = true
        await none.refresh()
        XCTAssertEqual(none.emptyState, .followingNoTracks)
    }

    func testEmptyStates() {
        let me = UUID()
        let other = UUID()
        XCTAssertEqual(ListenEmptyState.resolve(key: .segment(.top), viewer: nil, noFollows: false), .top)
        XCTAssertEqual(ListenEmptyState.resolve(key: .segment(.latest), viewer: me, noFollows: false), .latest)
        XCTAssertEqual(ListenEmptyState.resolve(key: .segment(.following), viewer: nil, noFollows: false), .signedOut)
        XCTAssertEqual(ListenEmptyState.resolve(key: .segment(.following), viewer: me, noFollows: true), .followingNone)
        XCTAssertEqual(ListenEmptyState.resolve(key: .segment(.following), viewer: me, noFollows: false), .followingNoTracks)
        XCTAssertEqual(ListenEmptyState.resolve(key: .creator(me), viewer: me, noFollows: false), .creatorOwn)
        XCTAssertEqual(ListenEmptyState.resolve(key: .creator(other), viewer: me, noFollows: false), .creator)
        XCTAssertEqual(ListenEmptyState.top.title, ListenText.emptyTopTitle)
        XCTAssertEqual(ListenEmptyState.top.button?.action, .seeLatest)
        XCTAssertEqual(ListenEmptyState.latest.detail, ListenText.emptyBody)
        XCTAssertEqual(ListenEmptyState.followingNone.title, ListenText.followingNoneBody)
        XCTAssertNil(ListenEmptyState.followingNone.button, "no follows: the message only")
        XCTAssertEqual(ListenEmptyState.followingNoTracks.button?.action, .browseTop)
        XCTAssertEqual(ListenEmptyState.signedOut.button?.action, .signIn)
        XCTAssertEqual(ListenEmptyState.creatorOwn.button?.title, ListenText.openSettings)
        XCTAssertNil(ListenEmptyState.creator.button)
    }

    func testListsPageWithKeysetCursorsAndStopAtTheEnd() async {
        let service = ListenFixtureService(tracks: Self.tracks(4))
        let presence = makePresence(service, pageSize: 4)
        let list = presence.list(.segment(.latest))
        await list.refresh()
        XCTAssertTrue(list.hasMore)
        await list.loadMore()
        XCTAssertFalse(list.hasMore)
        XCTAssertEqual(list.tracks.count, 4)
        XCTAssertEqual(service.calls, ["tracks:latest", "tracks:latest:after"])
    }

    // MARK: Creator controls

    func testPostSheetStates() {
        // Play-alongs are never tracks, whatever the account setting.
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: true), includePosts: true),
                       .playAlong)
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: true), includePosts: false),
                       .playAlong)
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: true)), .playAlong)
        // Explicit account opt-out.
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: false), includePosts: false),
                       .accountOff)
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: false), includePosts: true),
                       .toggle(included: true))
        // Per-post exclusion.
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: true, isPlayAlong: false), includePosts: true),
                       .toggle(included: false))
        // No saved setting: included by default.
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: false, isPlayAlong: false)),
                       .toggle(included: true))
        XCTAssertEqual(ListenPostSheetState.resolve(post: ListenPostState(excluded: true, isPlayAlong: false)),
                       .toggle(included: false))
    }

    func testCreatorsAreIncludedByDefault() async throws {
        let consent = try XCTUnwrap(contract()["consent"] as? [String: Any])
        XCTAssertEqual(consent["account_default"] as? Bool, true, "Listen is opt-out: no row means included")
        XCTAssertEqual(consent["post_default"] as? Bool, false)

        // A creator who never saved the setting (no listen_preferences row) is in Listen.
        let service = ListenFixtureService(tracks: [])
        let include = try await service.includePosts(user: UUID())
        XCTAssertTrue(include)
        let post = try await service.postState(video: UUID())
        XCTAssertEqual(ListenPostSheetState.resolve(post: post, includePosts: include), .toggle(included: true))

        // Explicit opt-out for all posts.
        try await service.setIncludePosts(false)
        let optedOut = try await service.includePosts(user: UUID())
        XCTAssertFalse(optedOut)
        XCTAssertEqual(ListenPostSheetState.resolve(post: post, includePosts: optedOut), .accountOff)
    }

    func testOptOutCopy() {
        XCTAssertEqual(ListenText.settingsToggle, "Include my posts in Listen")
        XCTAssertEqual(ListenText.settingsFooter,
                       "Your public posts' audio is in Listen unless you turn this off. Play-alongs are never included. To leave one post out, use Listen in that post's menu. Posts recorded in a jam include the other players' sound.")
        XCTAssertEqual(ListenText.emptyBody, "Posts show up here as people share them.")
        XCTAssertEqual(ListenText.postAccountOff, "Your posts aren't in Listen. Turn it on in Settings → Listen.")
        XCTAssertEqual(ListenText.includedNoticeTitle, "Your posts are in Listen")
        XCTAssertEqual(ListenText.includedNoticeBody,
                       "Listen plays the audio from public posts. You can turn this off for all your posts in Settings → Listen, or for one post from its menu.")
        XCTAssertEqual(ListenText.includedNoticeSettings, "Settings")
        XCTAssertEqual(ListenText.includedNoticeOK, "OK")
        for text in Array(ListenText.all.values) + [ListenText.settingsSignedOut] {
            XCTAssertFalse(text.contains("when their creators include"), text)
        }
    }

    // MARK: One-time notice

    func testIncludedNoticeMatchesTheContractCases() throws {
        let consent = try XCTUnwrap(contract()["consent"] as? [String: Any])
        XCTAssertEqual(consent["account_no_row"] as? Bool, true)
        let cases = try XCTUnwrap(contract()["notice_cases"] as? [[String: Any]])
        XCTAssertFalse(cases.isEmpty)
        for c in cases {
            let id = c["id"] as? String ?? "?"
            let got = try ListenIncludedNotice.decide(enabled: XCTUnwrap(c["enabled"] as? Bool),
                                                      signedIn: XCTUnwrap(c["signed_in"] as? Bool),
                                                      hasPosts: XCTUnwrap(c["has_posts"] as? Bool),
                                                      shownForUser: XCTUnwrap(c["shown_for_user"] as? Bool),
                                                      capturing: XCTUnwrap(c["capturing"] as? Bool))
            let expected = try XCTUnwrap(c["expect_show"] as? Bool)
            XCTAssertEqual(got, expected, id)
        }
        let notice = try XCTUnwrap(contract()["notice"] as? [String: Any])
        let strings = try XCTUnwrap(contract()["strings"] as? [String: String])
        for key in try XCTUnwrap(notice["strings"] as? [String]) {
            XCTAssertEqual(ListenText.all[key], strings[key], key)
        }
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: true, user: UUID(), hasPosts: true, capturing: true,
                                                       defaults: defaults), "never over capture")
    }

    func testIncludedNoticeRule() {
        let me = UUID()
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: false, user: me, hasPosts: true, defaults: defaults),
                       "only while listen.enabled is on")
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: true, user: nil, hasPosts: true, defaults: defaults),
                       "only for a signed-in user")
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: true, user: me, hasPosts: false, defaults: defaults),
                       "only for a creator with a post")
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: true, user: me, hasPosts: nil, defaults: defaults),
                       "a failed probe does not show it")
        XCTAssertTrue(ListenIncludedNotice.shouldShow(enabled: true, user: me, hasPosts: true, defaults: defaults))
        ListenIncludedNotice.markShown(to: me, defaults: defaults)
        XCTAssertTrue(ListenIncludedNotice.wasShown(to: me, defaults: defaults))
        XCTAssertFalse(ListenIncludedNotice.shouldShow(enabled: true, user: me, hasPosts: true, defaults: defaults),
                       "once per user")
        XCTAssertTrue(ListenIncludedNotice.shouldShow(enabled: true, user: UUID(), hasPosts: true, defaults: defaults),
                      "remembered per user id")
    }

    func testIncludedNoticeIsShownOncePerUser() async {
        let service = ListenFixtureService(tracks: [])
        let me = UUID()
        let other = UUID()

        let off = await ListenIncludedNotice.check(enabled: false, user: me, service: service, defaults: defaults)
        XCTAssertFalse(off)
        let signedOut = await ListenIncludedNotice.check(enabled: true, user: nil, service: service, defaults: defaults)
        XCTAssertFalse(signedOut)
        XCTAssertTrue(service.calls.isEmpty, "no probe while Listen is off or signed out")

        service.hasPostsValue = false
        let noPosts = await ListenIncludedNotice.check(enabled: true, user: me, service: service, defaults: defaults)
        XCTAssertFalse(noPosts)
        XCTAssertFalse(ListenIncludedNotice.wasShown(to: me, defaults: defaults), "a creator who posts later still sees it")

        service.hasPostsValue = nil
        let failed = await ListenIncludedNotice.check(enabled: true, user: me, service: service, defaults: defaults)
        XCTAssertFalse(failed)
        XCTAssertFalse(ListenIncludedNotice.wasShown(to: me, defaults: defaults))

        service.hasPostsValue = true
        let first = await ListenIncludedNotice.check(enabled: true, user: me, service: service, defaults: defaults)
        XCTAssertTrue(first)
        XCTAssertTrue(ListenIncludedNotice.wasShown(to: me, defaults: defaults))
        let probes = service.calls.filter { $0 == "hasAnyPosts" }.count
        let second = await ListenIncludedNotice.check(enabled: true, user: me, service: service, defaults: defaults)
        XCTAssertFalse(second, "shown once")
        XCTAssertEqual(service.calls.filter { $0 == "hasAnyPosts" }.count, probes, "no probe once it was shown")

        let otherFirst = await ListenIncludedNotice.check(enabled: true, user: other, service: service, defaults: defaults)
        XCTAssertTrue(otherFirst, "another account on this device sees it too")
    }

    func testCreatorControlsWriteOnlyTheirOwnFields() async throws {
        let service = ListenFixtureService(tracks: [])
        let video = UUID()
        try await service.setIncludePosts(true)
        try await service.setPostIncluded(false, video: video)
        XCTAssertEqual(service.calls, ["setIncludePosts:true", "setPostIncluded:false"])
        let state = try await service.postState(video: video)
        XCTAssertEqual(state, ListenPostState(excluded: true, isPlayAlong: false))
        let include = try await service.includePosts(user: UUID())
        XCTAssertTrue(include)
        try await service.setIncludePosts(false)
        XCTAssertEqual(service.calls.last, "setIncludePosts:false")

        service.failWrites = true
        do {
            try await service.setPostIncluded(true, video: video)
            XCTFail("the write fails")
        } catch {
            XCTAssertEqual(ListenError.from(error), .saveFailed)
        }
    }
}
