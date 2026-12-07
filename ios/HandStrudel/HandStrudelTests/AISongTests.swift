import AVFoundation
import Combine
import XCTest
@testable import HandStrudel

/// docs/ai-songs.md 11.2, items 1 to 11 (item 12 is in PushNotificationTests). No network: the
/// service is a protocol, and these use the DEBUG fake or closures.
final class AISongTests: XCTestCase {

    // MARK: - Fixtures (Appendix A, read from the repository)

    private static let fixtures: [String: Any] = {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let url = root.appending(path: "supabase/functions/_shared/ai-songs/contract-v1.json")
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return [:] }
        return object
    }()

    private func fixture(_ key: String, file: StaticString = #filePath, line: UInt = #line) throws -> [String: Any] {
        let value = try XCTUnwrap(Self.fixtures[key] as? [String: Any], "missing fixture \(key)", file: file, line: line)
        return value
    }

    private func data(_ object: Any) throws -> Data {
        try JSONSerialization.data(withJSONObject: object)
    }

    private func status(_ key: String) throws -> AISongStatus {
        try XCTUnwrap(AISongStatus.decode(data(fixture(key))), "no answer for \(key)")
    }

    private func job(_ key: String) throws -> AISongJob {
        try AISongDates.decoder().decode(AISongJobResponse.self, from: data(fixture(key))).job
    }

    private func encoded<T: Encodable>(_ value: T) throws -> NSDictionary {
        let object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(value))
        return try XCTUnwrap(object as? NSDictionary)
    }

    private static func date(_ text: String) -> Date { AISongDates.parse(text)! }

    // MARK: 1. Decoding

    func testFixturesFileIsPresent() throws {
        XCTAssertFalse(Self.fixtures.isEmpty, "contract-v1.json must be readable from the repository")
        XCTAssertEqual(Self.fixtures["contract"] as? Int, AISongContract.version)
    }

    func testEveryStatusFixtureDecodes() throws {
        let signedOutOff = try status("status_signed_out_unavailable")
        XCTAssertFalse(signedOutOff.available)
        XCTAssertFalse(signedOutOff.signedIn)
        XCTAssertFalse(signedOutOff.library)

        let signedOutOn = try status("status_signed_out_available")
        XCTAssertTrue(signedOutOn.available)
        XCTAssertFalse(signedOutOn.signedIn)
        XCTAssertEqual(signedOutOn.source?.format, .wav)

        let first = try status("status_signed_in_first_use")
        XCTAssertTrue(first.available)
        XCTAssertTrue(first.signedIn)
        XCTAssertFalse(first.library)
        XCTAssertFalse(first.requiresPlus)
        XCTAssertEqual(first.consent?.version, 1)
        XCTAssertEqual(first.consent?.accepted, false)
        XCTAssertNil(first.consent?.acceptedAt)
        XCTAssertEqual(first.consent?.body.count, 2)
        XCTAssertEqual(first.consent?.links.count, 2)
        XCTAssertEqual(first.allowance, AISongAllowance(limit: 3, used: 0, remaining: 3,
                                                         resetsAt: Self.date("2027-01-01T00:00:00.000Z")))
        XCTAssertFalse(first.dailyCapacityFull)
        XCTAssertNil(first.activeJob)
        XCTAssertTrue(first.save)
        XCTAssertTrue(first.share)
        XCTAssertFalse(first.vocals)
        XCTAssertEqual(first.source, AISongSourceLimits(format: .wav, contentType: "audio/wav", minSeconds: 6,
                                                        maxSeconds: 60, maxBytes: 12_582_912))
        XCTAssertEqual(first.style?.presets.map(\.id), ["lofi", "pop"])
        XCTAssertEqual(first.style?.textMin, 3)
        XCTAssertEqual(first.style?.textMax, 120)
        XCTAssertEqual(first.copy[.label], "AI-generated · Made with Suno")
        XCTAssertEqual(first.pollInterval, 5)

        let signedIn = try status("status_signed_in")
        XCTAssertTrue(signedIn.available)

        let making = try status("status_signed_in_making")
        XCTAssertEqual(making.activeJob?.id, UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"))
        XCTAssertEqual(making.activeJob?.sourceID, UUID(uuidString: "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"))
        XCTAssertEqual(making.consent?.acceptedAt, Self.date("2026-12-10T18:03:11.000Z"))
        XCTAssertEqual(making.allowance?.remaining, 1)

        let offWithLibrary = try status("status_signed_in_off_with_library")
        XCTAssertFalse(offWithLibrary.available)
        XCTAssertTrue(offWithLibrary.library)
    }

    func testStatusDecodingRules() throws {
        var object = try fixture("status_signed_in")
        object["something_new"] = ["nested": true]
        XCTAssertNotNil(AISongStatus.decode(try data(object)), "unknown extra fields are ignored")

        for key in ["contract", "available", "signed_in", "library"] {
            var missing = try fixture("status_signed_in")
            missing.removeValue(forKey: key)
            XCTAssertNil(AISongStatus.decode(try data(missing)), "missing \(key) is no answer")
        }
        XCTAssertNil(AISongStatus.decode(Data("not json".utf8)))
        XCTAssertNil(AISongStatus.decode(Data("[]".utf8)))

        // A newer contract, an unknown format, missing pieces: available reads as false.
        var newer = try fixture("status_signed_in")
        newer["contract"] = 2
        XCTAssertEqual(AISongStatus.decode(try data(newer))?.available, false)

        var unknownFormat = try fixture("status_signed_in")
        var source = try XCTUnwrap(unknownFormat["source"] as? [String: Any])
        source["format"] = "flac"
        unknownFormat["source"] = source
        let unknown = try XCTUnwrap(AISongStatus.decode(try data(unknownFormat)))
        XCTAssertFalse(unknown.available)

        for key in ["consent", "allowance", "style", "daily_capacity", "source"] {
            var partial = try fixture("status_signed_in")
            partial.removeValue(forKey: key)
            XCTAssertEqual(AISongStatus.decode(try data(partial))?.available, false, "available without \(key)")
        }

        var full = try fixture("status_signed_in")
        full["daily_capacity"] = "full"
        XCTAssertEqual(AISongStatus.decode(try data(full))?.dailyCapacityFull, true)

        // Optional flags default closed; requires_plus defaults to true.
        var bare = try fixture("status_signed_in")
        for key in ["requires_plus", "vocals", "save", "share", "copy", "poll_seconds"] { bare.removeValue(forKey: key) }
        let defaults = try XCTUnwrap(AISongStatus.decode(try data(bare)))
        XCTAssertTrue(defaults.requiresPlus)
        XCTAssertFalse(defaults.vocals)
        XCTAssertFalse(defaults.save)
        XCTAssertFalse(defaults.share)
        XCTAssertEqual(defaults.copy[.label], AISongCopy.Key.label.fallback)

        // Polling is clamped to 3 to 30 seconds.
        var fast = try fixture("status_signed_in")
        fast["poll_seconds"] = 1
        XCTAssertEqual(AISongStatus.decode(try data(fast))?.pollInterval, 3)
        fast["poll_seconds"] = 300
        XCTAssertEqual(AISongStatus.decode(try data(fast))?.pollInterval, 30)
    }

    func testEveryJobFixtureDecodes() throws {
        let created = try AISongDates.decoder().decode(AISongCreateResponse.self, from: data(fixture("create_response")))
        XCTAssertEqual(created.job.status, .awaitingUpload)
        XCTAssertEqual(created.upload?.method, "PUT")
        XCTAssertEqual(created.upload?.headers["If-None-Match"], "*")
        XCTAssertEqual(created.upload?.headers["Content-Length"], "7497644")
        XCTAssertEqual(created.upload?.expiresAt, Self.date("2026-12-10T18:14:00.000Z"))

        let replay = try AISongDates.decoder().decode(AISongCreateResponse.self,
                                                      from: data(fixture("create_response_replay_after_upload")))
        XCTAssertEqual(replay.job.id, created.job.id)

        let submitted = try job("submit_response")
        XCTAssertTrue(submitted.status.isActive)

        let generating = try job("get_response_generating")
        XCTAssertEqual(generating.status, .generating)
        XCTAssertTrue(generating.versions.isEmpty)

        let ready = try job("get_response_ready")
        XCTAssertEqual(ready.status, .ready)
        XCTAssertEqual(ready.provider, "suno")
        XCTAssertEqual(ready.style.display, "Lo-fi")
        XCTAssertEqual(ready.versions.map(\.n), [1, 2])
        XCTAssertEqual(ready.versions[0].seconds, 131.2)
        XCTAssertNil(ready.versions[1].seconds)
        XCTAssertNotNil(ready.versions[0].url)
        XCTAssertEqual(ready.finishedAt, Self.date("2026-12-10T18:06:41.000Z"))

        let reported = try job("get_response_ready_one_reported")
        XCTAssertTrue(reported.versions[1].reported)
        XCTAssertNil(reported.versions[1].url)

        let failed = try job("get_response_failed")
        XCTAssertEqual(failed.status, .failed)
        XCTAssertEqual(failed.failure, "rejected")
        XCTAssertEqual(failed.style.display, "dreamy synth pop")

        let page = try AISongDates.decoder().decode(AISongPage.self, from: data(fixture("list_response")))
        XCTAssertEqual(page.jobs.count, 1)
        XCTAssertNotNil(page.next)
        XCTAssertNil(page.jobs[0].versions[0].url)
        let empty = try AISongDates.decoder().decode(AISongPage.self, from: data(fixture("list_response_empty")))
        XCTAssertTrue(empty.jobs.isEmpty)

        let consent = try AISongDates.decoder().decode(AISongConsentResult.self,
                                                       from: data(fixture("accept_terms_response")))
        XCTAssertTrue(consent.accepted)
    }

    func testUnknownJobStatusReadsAsFailed() throws {
        var response = try fixture("get_response_generating")
        var object = try XCTUnwrap(response["job"] as? [String: Any])
        object["status"] = "teleporting"
        object["new_field"] = 1
        response["job"] = object
        let decoded = try AISongDates.decoder().decode(AISongJobResponse.self, from: data(response)).job
        XCTAssertEqual(decoded.status, .failed)
        XCTAssertFalse(decoded.status.isActive)

        var missing = try fixture("get_response_generating")
        var broken = try XCTUnwrap(missing["job"] as? [String: Any])
        broken.removeValue(forKey: "id")
        missing["job"] = broken
        XCTAssertThrowsError(try AISongDates.decoder().decode(AISongJobResponse.self, from: data(missing)))
    }

    func testRequestBodiesMatchTheFixtures() throws {
        let createFixture = try fixture("create_request")
        let create = AISongCreateRequest(requestID: UUID(uuidString: "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e5f")!,
                                         build: 44, region: "US", style: .preset("lofi"), instrumental: true,
                                         sourceID: UUID(uuidString: "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"),
                                         format: .wav, bytes: 7_497_644, seconds: 42.5)
        XCTAssertEqual(try encoded(create), createFixture as NSDictionary)

        var own = AISongCreateRequest(requestID: UUID(uuidString: "7f1e2d3c-4b5a-4c6d-8e9f-0a1b2c3d4e60")!,
                                      build: 12, region: nil, style: .text("dreamy synth pop"), instrumental: true,
                                      sourceID: nil, format: .wav, bytes: 7_497_644, seconds: 42.5)
        own.platform = "android"
        XCTAssertEqual(try encoded(own), try fixture("create_request_own_style") as NSDictionary)

        let id = UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")!
        XCTAssertEqual(try encoded(AISongAction.submit(id)), try fixture("submit_request") as NSDictionary)
        XCTAssertEqual(try encoded(AISongAction.get(id)), try fixture("get_request") as NSDictionary)
        XCTAssertEqual(try encoded(AISongAction.delete(id)), try fixture("delete_request") as NSDictionary)
        XCTAssertEqual(try encoded(AISongAction.list(limit: 20, before: nil)), try fixture("list_request") as NSDictionary)
        XCTAssertEqual(try encoded(AISongAction.report(id, version: 1, reason: "offensive", note: nil)),
                       try fixture("report_request") as NSDictionary)
    }

    // MARK: 2. The holder

    /// The remembered-library store in memory: no `UserDefaults` suite (and no cfprefsd round
    /// trips) per test.
    private final class MemoryFlags: AISongFlagStore {
        private var values: [String: Bool] = [:]
        func bool(forKey defaultName: String) -> Bool { values[defaultName] ?? false }
        func set(_ value: Bool, forKey defaultName: String) { values[defaultName] = value }
    }

    private func makeDefaults() -> AISongFlagStore { MemoryFlags() }

    @MainActor
    private func makeCenter(_ fake: AISongFakeService, defaults: AISongFlagStore? = nil,
                            sleep: @escaping (Double) async -> Void = { _ in }) -> AISongCenter {
        AISongCenter(service: fake, defaults: defaults ?? makeDefaults(),
                     statusRequest: { AISongStatusRequest(build: 1, region: nil) }, sleep: sleep)
    }

    /// Lets the main actor run the tasks a call started, until `done` holds (or gives up).
    @MainActor
    private func settle(_ done: () -> Bool) async {
        for _ in 0..<500 where !done() {
            await Task.yield()
        }
    }

    @MainActor
    func testRememberedLibraryIsStoredInUserDefaultsUnderTheAccountKey() {
        let name = "ai-song-tests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defer { defaults.removePersistentDomain(forName: name) }
        let id = UUID()
        defaults.set(true, forKey: AISongVisibility.rememberKey(id))
        let center = makeCenter(AISongFakeService(), defaults: defaults)
        center.pinAccount(AISongAccount(id: id, ready: true))
        XCTAssertTrue(center.rememberedLibrary)
    }

    @MainActor
    func testALinkOnAColdLaunchWaitsForTheAccount() async throws {
        // The session is restored after the link arrives (docs/ai-songs.md 2.3 item 4).
        let fake = AISongFakeService(consentAccepted: true, library: true)
        fake.statusOverride = try status("status_signed_out_available")
        // The 8 s wait never ends during this test.
        let center = makeCenter(fake, sleep: { _ in try? await Task.sleep(nanoseconds: 60_000_000_000) })
        XCTAssertFalse(center.accountKnown)
        // A launch refresh asked as nobody, before the auth layer reported the stored session.
        await center.refresh()
        XCTAssertEqual(center.status?.library, false)

        center.openFromLink()
        XCTAssertFalse(center.libraryPresented, "a signed-out answer doesn't settle the link")
        XCTAssertNil(center.linkAlert)

        fake.statusOverride = nil
        center.accountChanged(UUID(), ready: true, known: true)
        XCTAssertNil(center.status)
        XCTAssertFalse(center.libraryPresented)

        await center.refresh()
        XCTAssertTrue(center.libraryPresented, "the account's answer opens the library")
        XCTAssertNil(center.linkAlert)
    }

    @MainActor
    func testALinkWithoutAnAnswerShowsTheAlertAfterTheWait() async {
        let fake = AISongFakeService(consentAccepted: true, library: true)
        fake.failStatus = true
        let center = makeCenter(fake)
        center.accountChanged(UUID(), ready: true, known: true)
        center.openFromLink()
        await settle { center.linkAlert != nil }
        XCTAssertEqual(center.linkAlert, AISongText.linkNoAnswer)
        XCTAssertFalse(center.libraryPresented)
    }

    @MainActor
    func testALinkOpensNothingWhenTheAccountHasNoLibrary() async {
        let fake = AISongFakeService(consentAccepted: true, library: false)
        let center = makeCenter(fake, sleep: { _ in try? await Task.sleep(nanoseconds: 60_000_000_000) })
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        await center.refresh()
        center.openFromLink()
        XCTAssertFalse(center.libraryPresented)
        XCTAssertNil(center.linkAlert)
    }

    @MainActor
    func testEditorOpenedAsksAtMostOncePerMinuteEvenWhenItFails() async {
        let fake = AISongFakeService()
        fake.failStatus = true
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        center.editorOpened()
        // One call and the three retries of 2.2.
        await settle { fake.calls.count >= 4 }
        XCTAssertEqual(fake.calls, ["status", "status", "status", "status"])
        center.editorOpened()
        center.editorOpened()
        for _ in 0..<50 { await Task.yield() }
        XCTAssertEqual(fake.calls.count, 4, "no new attempt within 60 s of the last one")
    }

    @MainActor
    func testInstrumentHoldsAreCounted() {
        let center = makeCenter(AISongFakeService())
        var pauses = 0
        var resumes = 0
        center.pauseInstrument = { pauses += 1 }
        center.resumeInstrument = { resumes += 1 }
        // The library, then a job screen pushed from it (or the flow sheet's job screen).
        center.holdInstrument()
        center.holdInstrument()
        XCTAssertEqual(pauses, 1)
        center.releaseInstrument()
        XCTAssertEqual(resumes, 0, "still showing an AI song screen")
        center.releaseInstrument()
        XCTAssertEqual(resumes, 1)
        center.releaseInstrument()
        XCTAssertEqual(resumes, 1, "an extra release does nothing")
        center.holdInstrument()
        XCTAssertEqual(pauses, 2)
    }

    @MainActor
    func testHolderKeepsThePreviousAnswerWhenARefreshFails() async {
        let fake = AISongFakeService(consentAccepted: true)
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        XCTAssertNil(center.status, "null before the first answer")
        XCTAssertFalse(center.showsCreate)

        let first = await center.refresh()
        XCTAssertNotNil(first)
        XCTAssertEqual(center.status?.available, true)
        XCTAssertTrue(center.showsCreate)

        fake.failStatus = true
        let second = await center.refresh()
        XCTAssertNil(second)
        XCTAssertEqual(center.status, first, "a failed refresh keeps the previous answer")
        XCTAssertTrue(center.showsCreate)
    }

    @MainActor
    func testHolderResetsOnAccountChangeAndRemembersTheLibraryPerAccount() async {
        let defaults = makeDefaults()
        let fake = AISongFakeService(consentAccepted: true, library: true)
        let center = makeCenter(fake, defaults: defaults)
        let first = AISongAccount(id: UUID(), ready: true)
        let second = AISongAccount(id: UUID(), ready: true)

        center.pinAccount(first)
        await center.refresh()
        XCTAssertTrue(center.showsLibrary)
        XCTAssertTrue(center.rememberedLibrary)

        center.pinAccount(second)
        XCTAssertNil(center.status, "reset on account change")
        XCTAssertFalse(center.rememberedLibrary)
        XCTAssertFalse(center.showsLibrary)

        center.pinAccount(first)
        XCTAssertNil(center.status)
        XCTAssertTrue(center.rememberedLibrary)
        XCTAssertTrue(center.showsLibrary, "the remembered flag shows the library while status is null")

        // An answer replaces the remembered flag: the library went away for this account.
        fake.library = false
        await center.refresh()
        XCTAssertFalse(center.rememberedLibrary)
        XCTAssertFalse(center.showsLibrary)
    }

    @MainActor
    func testHolderRefusesASignedOutAnswerForASignedInAccount() async throws {
        let fake = AISongFakeService()
        fake.statusOverride = try status("status_signed_out_available")
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        let answer = await center.refresh()
        XCTAssertNil(answer)
        XCTAssertNil(center.status)
    }

    func testVisibilityRules() throws {
        XCTAssertFalse(AISongVisibility.showsCreate(nil))
        XCTAssertFalse(AISongVisibility.showsCreate(try status("status_signed_out_unavailable")))
        XCTAssertTrue(AISongVisibility.showsCreate(try status("status_signed_out_available")))
        XCTAssertTrue(AISongVisibility.showsCreate(try status("status_signed_in")))
        XCTAssertFalse(AISongVisibility.showsCreate(try status("status_signed_in_off_with_library")))

        XCTAssertFalse(AISongVisibility.showsLibrary(nil, remembered: false))
        XCTAssertTrue(AISongVisibility.showsLibrary(nil, remembered: true))
        XCTAssertTrue(AISongVisibility.showsLibrary(try status("status_signed_in_off_with_library"), remembered: false))
        XCTAssertFalse(AISongVisibility.showsLibrary(try status("status_signed_in_first_use"), remembered: true),
                       "an answer wins over the remembered flag")
        XCTAssertNotEqual(AISongVisibility.rememberKey(UUID()), AISongVisibility.rememberKey(UUID()))
    }

    @MainActor
    func testTheCreateRuleTheButtonLatchesFollowsTheLastAnswer() async {
        // AISongDraftButton keeps `createRule` as its initial @State, which SwiftUI keeps for the
        // life of the editor (a later init doesn't replace it); that part is SwiftUI's. Here: the
        // rule the button reads, before and after the first answer.
        let fake = AISongFakeService(consentAccepted: true)
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        XCTAssertFalse(AISongDraftButton.createRule(center), "nothing before the first answer")
        XCTAssertEqual(fake.calls, [], "reading the rule asks nothing")
        await center.refresh()
        XCTAssertTrue(AISongDraftButton.createRule(center))
        XCTAssertEqual(fake.calls, ["status"])
    }

    // MARK: 3. Eligibility

    private func draft(mode: String? = "melodic", microphone: Bool? = false, jam: Bool? = false,
                       backing: BackingCredit? = nil) -> RecordingDraft {
        RecordingDraft(id: UUID(), createdAt: Date(), instrument: "Piano", mode: mode, backingCredit: backing,
                       includesMicrophone: microphone, recordedInJam: jam)
    }

    func testEligibilityRowsInOrder() {
        let limits = AISongSourceLimits(format: .wav, contentType: "audio/wav", minSeconds: 6, maxSeconds: 60,
                                        maxBytes: 12_582_912)
        func check(_ draft: RecordingDraft, audio: Bool = true, seconds: Double = 30) -> AISongEligibility.Result {
            AISongEligibility.check(draft: draft, hasAudio: audio, outputSeconds: seconds, limits: limits)
        }
        let credit = BackingCredit(videoId: UUID(), username: "creator")
        // Row 1 wins over everything.
        XCTAssertEqual(check(draft(mode: "learn", microphone: nil, jam: true, backing: credit), audio: false),
                       .blocked(AISongText.noSound))
        // Row 2: takes from before 1.0.2.
        XCTAssertEqual(check(draft(mode: "learn", microphone: nil)), .blocked(AISongText.unknownMicrophone))
        // Row 3: Learn mode.
        XCTAssertEqual(check(draft(mode: "learn", microphone: true, backing: credit)), .blocked(AISongText.learnMode))
        // Row 4: play-along.
        XCTAssertEqual(check(draft(microphone: true, jam: true, backing: credit)), .blocked(AISongText.playAlong))
        // Row 5: microphone.
        XCTAssertEqual(check(draft(microphone: true, jam: true)), .blocked(AISongText.microphoneOn))
        // Row 6: jam.
        XCTAssertEqual(check(draft(jam: true), seconds: 2), .blocked(AISongText.jam))
        // Row 7: too short.
        XCTAssertEqual(check(draft(), seconds: 5.9), .blocked(AISongText.tooShort(min: 6)))
        // Row 8: too long (one second of grace).
        XCTAssertEqual(check(draft(), seconds: 61.5), .blocked(AISongText.tooLong(max: 60)))
        XCTAssertEqual(check(draft(), seconds: 60.9), .allowed)
        XCTAssertEqual(check(draft(), seconds: 6), .allowed)
        XCTAssertEqual(check(draft(jam: nil)), .allowed, "no jam recorded reads as no jam")
        XCTAssertEqual(AISongEligibility.outputSeconds(trimStart: 2, trimEnd: 22, outputScale: 0.5), 10)
    }

    // MARK: 4. Draft fields

    func testDraftDecodesOldJSONAndRoundTripsTheNewFields() throws {
        let old = #"{"id":"5D2C7A52-58A0-4F8D-B5F3-2B0D1F6C9E10","createdAt":700000000,"instrument":"Piano","mode":"melodic"}"#
        let decoded = try JSONDecoder().decode(RecordingDraft.self, from: Data(old.utf8))
        XCTAssertNil(decoded.includesMicrophone)
        XCTAssertNil(decoded.recordedInJam)

        var take = draft()
        take.includesMicrophone = true
        take.recordedInJam = true
        let again = try JSONDecoder().decode(RecordingDraft.self, from: JSONEncoder().encode(take))
        XCTAssertEqual(again.includesMicrophone, true)
        XCTAssertEqual(again.recordedInJam, true)
    }

    @MainActor
    func testCaptureContextIsKeptWithTheTake() throws {
        let directory = FileManager.default.temporaryDirectory.appending(path: "ai-song-drafts-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: directory) }
        let drafts = RecordingDrafts(directory: directory)
        var take = try drafts.begin(instrument: "Piano", mode: "melodic")
        take.includesMicrophone = false
        take.recordedInJam = false
        try drafts.recordCaptureContext(take)
        XCTAssertTrue(drafts.drafts.isEmpty, "a take being recorded isn't listed")
        // A jam starts during the take.
        take.recordedInJam = true
        try drafts.recordCaptureContext(take)
        try Data(repeating: 1, count: 64).write(to: drafts.videoURL(for: take.id))
        try drafts.complete(take)

        let reloaded = RecordingDrafts(directory: directory).drafts.first { $0.id == take.id }
        XCTAssertEqual(reloaded?.includesMicrophone, false)
        XCTAssertEqual(reloaded?.recordedInJam, true)
    }

    // MARK: 5. The flow coordinator

    private func input(_ draft: RecordingDraft, status: AISongStatus?, fresh: Bool = true, signedIn: Bool = true,
                       audio: Bool = true, seconds: Double = 30, plus: Bool = false) -> AISongFlow.Input {
        AISongFlow.Input(draft: draft, hasAudio: audio, outputSeconds: seconds, signedInWithProfile: signedIn,
                         status: status, statusIsFresh: fresh, deviceHasPlus: plus)
    }

    func testFlowStepsInOrder() throws {
        let take = draft()
        let firstUse = try status("status_signed_in_first_use")
        var full = firstUse
        full.dailyCapacityFull = true

        // Eligibility before sign-in.
        XCTAssertEqual(AISongFlow.next(input(take, status: nil, signedIn: false, audio: false)),
                       .alert(AISongText.noSound))
        // Capacity before sign-in, consent and HandStrudel+.
        XCTAssertEqual(AISongFlow.next(input(take, status: full, fresh: false, signedIn: false)),
                       .alert(AISongText.dailyFull(resetsAt: full.dailyResetsAt)))
        // Then the account.
        XCTAssertEqual(AISongFlow.next(input(take, status: firstUse, fresh: false, signedIn: false)), .signIn)
        // Then a fresh status.
        XCTAssertEqual(AISongFlow.next(input(take, status: firstUse, fresh: false)), .refreshStatus)
        XCTAssertEqual(AISongFlow.next(input(take, status: nil)), .noAnswer)
        XCTAssertEqual(AISongFlow.next(input(take, status: try status("status_signed_in_off_with_library"))), .stop)
        // Consent before HandStrudel+.
        var plusAndConsent = firstUse
        plusAndConsent.requiresPlus = true
        XCTAssertEqual(AISongFlow.next(input(take, status: plusAndConsent)), .consent)
        XCTAssertEqual(AISongFlow.next(input(take, status: firstUse)), .consent)

        let signedIn = try status("status_signed_in")
        var needsPlus = signedIn
        needsPlus.requiresPlus = true
        XCTAssertEqual(AISongFlow.next(input(take, status: needsPlus)), .plus)
        XCTAssertEqual(AISongFlow.next(input(take, status: needsPlus, plus: true)), .create)
        let expected: AISongFlow.Step = signedIn.consent?.accepted == true ? AISongFlow.Step.create : AISongFlow.Step.consent
        XCTAssertEqual(AISongFlow.next(input(take, status: signedIn)), expected)

        // Allowance used up: its line, before consent.
        var used = firstUse
        used.allowance = AISongAllowance(limit: 3, used: 3, remaining: 0, resetsAt: Self.date("2027-01-01T00:00:00.000Z"))
        XCTAssertEqual(AISongFlow.next(input(take, status: used)), .alert(AISongText.allowanceLine(used.allowance!)))
    }

    func testFlowActiveJobBranches() throws {
        let making = try status("status_signed_in_making")
        let active = try XCTUnwrap(making.activeJob)
        let same = RecordingDraft(id: try XCTUnwrap(active.sourceID), createdAt: Date(), instrument: nil, mode: "melodic",
                                  includesMicrophone: false, recordedInJam: false)
        XCTAssertEqual(AISongFlow.next(input(same, status: making)), .openJob(active.id))
        XCTAssertEqual(AISongFlow.next(input(draft(), status: making)), .activeElsewhere(active.id))
    }

    // MARK: 5b. One free AI song, then HandStrudel+ (15.12)

    func testFreeCreationKeysDecodeLeniently() throws {
        let trial = try status("status_signed_in_free_trial")
        XCTAssertTrue(trial.available)
        XCTAssertTrue(trial.requiresPlus)
        XCTAssertEqual(trial.freeRemaining, 1)
        XCTAssertTrue(trial.freeRemainingKnown)
        XCTAssertFalse(trial.plusActive)

        let used = try status("status_signed_in_free_used")
        XCTAssertEqual(used.freeRemaining, 0)
        XCTAssertTrue(used.freeRemainingKnown)
        XCTAssertFalse(used.plusActive)

        let member = try status("status_signed_in_plus_member")
        XCTAssertEqual(member.freeRemaining, 0)
        XCTAssertTrue(member.plusActive)
        XCTAssertEqual(member.allowance?.limit, 5)

        // Missing (an older server): 0 and false, and the answer is still usable.
        var old = try fixture("status_signed_in_free_trial")
        old.removeValue(forKey: "free_remaining")
        old.removeValue(forKey: "plus_active")
        let older = try XCTUnwrap(AISongStatus.decode(try data(old)))
        XCTAssertTrue(older.available)
        XCTAssertEqual(older.freeRemaining, 0)
        XCTAssertFalse(older.freeRemainingKnown)
        XCTAssertFalse(older.plusActive)

        // Wrong types, null, negative and fractional numbers read as missing; neighbours keep theirs.
        let badFree: [Any] = [NSNull(), "1", -1, 1.5, ["n": 1], [1]]
        for value in badFree {
            var object = try fixture("status_signed_in_free_trial")
            object["free_remaining"] = value
            let decoded = try XCTUnwrap(AISongStatus.decode(try data(object)), "free_remaining \(value)")
            XCTAssertEqual(decoded.freeRemaining, 0, "free_remaining \(value)")
            XCTAssertFalse(decoded.freeRemainingKnown, "free_remaining \(value)")
            XCTAssertTrue(decoded.available, "free_remaining \(value) never fails the answer")
            XCTAssertTrue(decoded.requiresPlus)
        }
        let badPlus: [Any] = [NSNull(), "true", ["a": true], [true]]
        for value in badPlus {
            var object = try fixture("status_signed_in_plus_member")
            object["plus_active"] = value
            let decoded = try XCTUnwrap(AISongStatus.decode(try data(object)), "plus_active \(value)")
            XCTAssertFalse(decoded.plusActive, "plus_active \(value)")
            XCTAssertTrue(decoded.available)
        }
        var many = try fixture("status_signed_in_free_trial")
        many["free_remaining"] = 2
        XCTAssertEqual(AISongStatus.decode(try data(many))?.freeRemaining, 2)

        // The signed-out answers carry neither key.
        for key in ["status_signed_out_available", "status_signed_out_unavailable"] {
            let signedOut = try status(key)
            XCTAssertEqual(signedOut.freeRemaining, 0)
            XCTAssertFalse(signedOut.plusActive)
        }
    }

    func testPlusOfferDecision() throws {
        // requires_plus off: nothing about HandStrudel+, whatever else is said.
        for (free, plus) in [(0, false), (1, false), (0, true), (1, true)] {
            let offer = AISongPlusOffer.decide(requiresPlus: false, freeRemaining: free, freeRemainingKnown: true,
                                               deviceHasPlus: plus)
            XCTAssertEqual(offer, .none)
            XCTAssertNil(offer.badge)
            XCTAssertFalse(offer.showsPlusPage)
        }
        // A member sees the month's allowance, free creation left or not.
        XCTAssertEqual(AISongPlusOffer.decide(requiresPlus: true, freeRemaining: 1, freeRemainingKnown: true,
                                              deviceHasPlus: true), .member)
        XCTAssertEqual(AISongPlusOffer.decide(requiresPlus: true, freeRemaining: 0, freeRemainingKnown: true,
                                              deviceHasPlus: true), .member)
        // Free left: the free label, no HandStrudel+ page.
        let free = AISongPlusOffer.decide(requiresPlus: true, freeRemaining: 1, freeRemainingKnown: true,
                                          deviceHasPlus: false)
        XCTAssertEqual(free, .free(remaining: 1))
        XCTAssertEqual(free.badge, .free(remaining: 1))
        XCTAssertFalse(free.showsPlusPage)
        // Free used: PLUS and the HandStrudel+ page.
        let used = AISongPlusOffer.decide(requiresPlus: true, freeRemaining: 0, freeRemainingKnown: true,
                                          deviceHasPlus: false)
        XCTAssertEqual(used, .needsPlus(usedFree: true))
        XCTAssertEqual(used.badge, .plus)
        XCTAssertTrue(used.showsPlusPage)
        // An older server without the key: the HandStrudel+ page, without "used your free AI song".
        XCTAssertEqual(AISongPlusOffer.decide(requiresPlus: true, freeRemaining: 0, freeRemainingKnown: false,
                                              deviceHasPlus: false), .needsPlus(usedFree: false))
        // No answer yet: nothing.
        XCTAssertEqual(AISongPlusOffer.decide(nil, deviceHasPlus: false), .none)
        // Signed out: nothing, not PLUS. The signed-out answers carry neither requires_plus nor
        // free_remaining; the account the player signs in with decides (2.3, as on Android).
        for key in ["status_signed_out_available", "status_signed_out_unavailable"] {
            let signedOut = AISongPlusOffer.decide(try status(key), deviceHasPlus: false)
            XCTAssertEqual(signedOut, .none, key)
            XCTAssertNil(signedOut.badge, key)
            XCTAssertFalse(signedOut.showsPlusPage, key)
        }

        // From the contract fixtures. plus_active never decides anything.
        XCTAssertEqual(AISongPlusOffer.decide(try status("status_signed_in_free_trial"), deviceHasPlus: false),
                       .free(remaining: 1))
        XCTAssertEqual(AISongPlusOffer.decide(try status("status_signed_in_free_used"), deviceHasPlus: false),
                       .needsPlus(usedFree: true))
        XCTAssertEqual(AISongPlusOffer.decide(try status("status_signed_in_plus_member"), deviceHasPlus: false),
                       .needsPlus(usedFree: true), "plus_active is display only")
        XCTAssertEqual(AISongPlusOffer.decide(try status("status_signed_in_plus_member"), deviceHasPlus: true), .member)
        XCTAssertEqual(AISongPlusOffer.decide(try status("status_signed_in"), deviceHasPlus: false), .none)

        // PLUS_REQUIRED from create.
        XCTAssertEqual(AISongPlusOffer.afterPlusRequired(deviceHasPlus: false), .plusPage)
        XCTAssertEqual(AISongPlusOffer.afterPlusRequired(deviceHasPlus: true), .notLinked)
    }

    func testPlusOfferLinesAndCopy() throws {
        let allowance = AISongAllowance(limit: 5, used: 3, remaining: 2, resetsAt: Self.date("2027-01-01T00:00:00.000Z"))
        let date: (Date) -> String = { _ in "Jan 1, 2027" }
        XCTAssertEqual(AISongPlusOffer.member.accountLine(allowance, date: date),
                       .allowance("2 of 5 AI songs left this month"))
        XCTAssertEqual(AISongPlusOffer.none.accountLine(allowance, date: date)?.identifier, "ai-song-allowance")
        XCTAssertNil(AISongPlusOffer.none.accountLine(nil, date: date))
        let free = try XCTUnwrap(AISongPlusOffer.free(remaining: 1).accountLine(allowance, date: date))
        XCTAssertEqual(free.text, "Your first AI song is free. After that, AI songs come with HandStrudel+.")
        XCTAssertEqual(free.identifier, "ai-song-free-note")
        XCTAssertEqual(AISongPlusOffer.free(remaining: 2).accountLine(nil)?.text,
                       "Your next 2 AI songs are free. After that, AI songs come with HandStrudel+.")
        XCTAssertNil(AISongPlusOffer.needsPlus(usedFree: true).accountLine(allowance, date: date))

        XCTAssertEqual(AISongText.freeBadge(remaining: 1), "1 free AI song")
        XCTAssertEqual(AISongText.freeBadge(remaining: 3), "3 free AI songs")

        // The HandStrudel+ page: the fixed first line (as Android's ai_song_plus_free_used), with
        // the allowance's limit, else 5…
        XCTAssertEqual(AISongText.plusFreeUsed(limit: 5),
                       "You've used your free AI song. HandStrudel+ includes 5 AI songs a month.")
        XCTAssertEqual(AISongText.memberLimit(allowance), 5)
        XCTAssertEqual(AISongText.memberLimit(nil), 5)
        XCTAssertEqual(AISongText.memberLimit(AISongAllowance(limit: 0, used: 0, remaining: 0,
                                                              resetsAt: Self.date("2027-01-01T00:00:00.000Z"))), 5)
        XCTAssertEqual(AISongText.memberLimit(AISongAllowance(limit: 8, used: 0, remaining: 8,
                                                              resetsAt: Self.date("2027-01-01T00:00:00.000Z"))), 8)
        // …and under it the server's plus_note, with {limit} filled in.
        let used = try status("status_signed_in_free_used")
        XCTAssertEqual(AISongText.plusFreeUsed(limit: AISongText.memberLimit(used.allowance)),
                       "You've used your free AI song. HandStrudel+ includes 5 AI songs a month.")
        XCTAssertEqual(AISongText.plusNote(used.copy, limit: used.allowance?.limit),
                       "Make up to 5 AI songs a month, inspired by your takes. A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro.")
    }

    func testFlowWithAFreeCreation() throws {
        let take = draft()
        // Consent still comes first.
        XCTAssertEqual(AISongFlow.next(input(take, status: try status("status_signed_in_free_trial"))), .consent)
        var trial = try status("status_signed_in_free_trial")
        trial.consent?.accepted = true
        // A free AI song left: straight to create, no HandStrudel+ page.
        XCTAssertEqual(AISongFlow.next(input(take, status: trial)), .create)
        // Used: the HandStrudel+ page, unless the device says HandStrudel+.
        let used = try status("status_signed_in_free_used")
        XCTAssertEqual(AISongFlow.next(input(take, status: used)), .plus)
        XCTAssertEqual(AISongFlow.next(input(take, status: used, plus: true)), .create)
        let member = try status("status_signed_in_plus_member")
        XCTAssertEqual(AISongFlow.next(input(take, status: member, plus: true)), .create)
    }

    @MainActor
    func testAStaleFreeCreationAnswersPlusRequiredAndTheNextStatusSaysUsed() async throws {
        let h = try Harness()
        h.fake.requiresPlus = true
        h.fake.freeRemaining = 1
        h.fake.refuseCreateAsPlusRequired = true
        let stale = h.status
        XCTAssertEqual(AISongPlusOffer.decide(stale, deviceHasPlus: false), .free(remaining: 1))
        let outcome = await h.runner.run(h.request(), status: stale)
        XCTAssertEqual(outcome, .plusRequired)
        XCTAssertEqual(AISongPlusOffer.afterPlusRequired(deviceHasPlus: false), .plusPage)
        XCTAssertEqual(AISongPlusOffer.decide(h.status, deviceHasPlus: false), .needsPlus(usedFree: true))
    }

    @MainActor
    func testTheFreeCreationIsUsedOnceQueued() async throws {
        let h = try Harness()
        h.fake.requiresPlus = true
        h.fake.freeRemaining = 1
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.status.freeRemaining, 0)
        XCTAssertEqual(AISongPlusOffer.decide(h.status, deviceHasPlus: false), .needsPlus(usedFree: true))
    }

    @MainActor
    func testNothingButStatusIsCalledBeforeAgreeingOrAfterDeclining() async throws {
        let fake = AISongFakeService(consentAccepted: false)
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        let take = draft()
        // What the draft button does on a tap: ask the coordinator, refreshing when it says so.
        var current = center.status
        var fresh = false
        var step = AISongFlow.next(input(take, status: current, fresh: fresh))
        while step == .refreshStatus {
            current = await center.refresh()
            fresh = true
            step = AISongFlow.next(input(take, status: current, fresh: fresh))
        }
        XCTAssertEqual(step, .consent)
        XCTAssertEqual(Set(fake.calls), ["status"], "only status before the agree button")

        // The flow sheet on its consent page; "Not now" closes it and sends nothing.
        let model = AISongFlowModel(draft: take, outputSeconds: 30, page: .consent, center: center)
        let before = fake.calls
        model.decline()
        XCTAssertTrue(model.closeRequested)
        for _ in 0..<20 { await Task.yield() }
        XCTAssertEqual(fake.calls, before, "nothing at all after declining")
        XCTAssertFalse(fake.calls.contains("create"))
        XCTAssertFalse(fake.calls.contains("accept_terms"))
    }

    @MainActor
    func testAgreeingRecordsConsentAndLeadsToTheCreatePage() async throws {
        let fake = AISongFakeService(consentAccepted: false)
        let center = makeCenter(fake)
        center.pinAccount(AISongAccount(id: UUID(), ready: true))
        await center.refresh()
        let model = AISongFlowModel(draft: draft(), outputSeconds: 30, page: .consent, center: center)
        try await model.acceptConsent(version: 1)
        XCTAssertEqual(fake.calls, ["status", "accept_terms"])
        await model.continueFlow()
        XCTAssertEqual(model.page, .create)
        XCTAssertFalse(model.closeRequested)
        XCTAssertFalse(fake.calls.contains("create"), "agreeing sends no audio by itself")
    }

    @MainActor
    func testTheFlowSheetFollowsTheRunnerAndAClosedSheetCancelsTheUpload() async throws {
        let h = try Harness()
        h.uploadDelay = 5
        let center = makeCenter(h.fake)
        let model = AISongFlowModel(draft: draft(), outputSeconds: 30, page: .create, center: center, runner: h.runner)
        var changes = 0
        let watcher = model.objectWillChange.sink { _ in changes += 1 }
        defer { watcher.cancel() }
        let runner = h.runner
        let work = Task { await runner.run(h.request(), status: h.status) }
        var waited = 0
        while !h.fake.calls.contains("create") || runner.phase != .uploading {
            try await Task.sleep(nanoseconds: 10_000_000)
            waited += 1
            if waited > 500 { break }
        }
        XCTAssertGreaterThan(changes, 0, "the sheet re-renders when the runner's phase changes")
        XCTAssertTrue(model.runner.isRunning, "swipe-to-dismiss is blocked while this holds")
        // A dismissal while uploading behaves like Cancel.
        model.sheetDisappeared()
        let outcome = await work.value
        XCTAssertEqual(outcome, .cancelled)
        XCTAssertFalse(model.isPresented)
        XCTAssertEqual(h.deletes.count, 1)
        XCTAssertTrue(h.fake.calls.contains("delete"))
        XCTAssertFalse(h.fake.calls.contains("submit"))
    }

    // MARK: 6. Style rule (style_test.ts)

    func testStyleRuleMatchesTheBackendSamples() {
        XCTAssertEqual(AISongStyleRule.validated("  dreamy \n\t synth   pop "), "dreamy synth pop")
        XCTAssertEqual(AISongStyleRule.validated("lo-fi & jazz / 90s (warm) #1, it's ok! +more’s."),
                       "lo-fi & jazz / 90s (warm) #1, it's ok! +more’s.")
        XCTAssertNil(AISongStyleRule.validated("ab"))
        XCTAssertEqual(AISongStyleRule.validated("  a  b  "), "a b")
        XCTAssertNil(AISongStyleRule.validated("  a   "))
        XCTAssertEqual(AISongStyleRule.validated("abc"), "abc")
        XCTAssertEqual(AISongStyleRule.validated(String(repeating: "a", count: 120)), String(repeating: "a", count: 120))
        XCTAssertNil(AISongStyleRule.validated(String(repeating: "a", count: 121)))
        XCTAssertEqual(AISongStyleRule.validated("e\u{0301}e"), "e\u{0301}e")
        XCTAssertNil(AISongStyleRule.validated("e\u{0301}"))
        XCTAssertEqual(AISongStyleRule.validated("Ballade für Klavier"), "Ballade für Klavier")
        XCTAssertEqual(AISongStyleRule.validated("日本のポップ"), "日本のポップ")
        XCTAssertEqual(AISongStyleRule.validated("مزاج هادئ"), "مزاج هادئ")
        XCTAssertNil(AISongStyleRule.validated("happy 🎹 piano"))
        XCTAssertNil(AISongStyleRule.validated("see https://x.y"))
        XCTAssertNil(AISongStyleRule.validated("cool_beat"))
        XCTAssertNil(AISongStyleRule.validated("a\"quoted\" style"))
        XCTAssertNil(AISongStyleRule.validated("50% faster"))
        XCTAssertNil(AISongStyleRule.validated("<b>bold</b>"))
        XCTAssertEqual(AISongStyleRule.codePoints(AISongStyleRule.limited(String(repeating: "x", count: 200), max: 120)), 120)
    }

    // MARK: 7. Copy

    func testEveryCodeHasCopy() throws {
        let signedIn = try status("status_signed_in")
        let silent: Set<String> = [AISongCode.signedOut, AISongCode.profileRequired, AISongCode.consentRequired,
                                   AISongCode.uploadMissing]
        for code in AISongCode.all {
            let text = AISongText.error(code: code, status: signedIn)
            if silent.contains(code) {
                XCTAssertNil(text, code)
            } else {
                XCTAssertFalse(text?.isEmpty ?? true, "no copy for \(code)")
                XCTAssertFalse(text?.contains("{") ?? false, code)
            }
        }
        XCTAssertEqual(AISongText.error(code: nil, status: nil), AISongText.generic)
        XCTAssertEqual(AISongText.error(code: "SOMETHING_NEW", message: "Server words.", status: nil), "Server words.")
        XCTAssertEqual(AISongText.error(code: "SOMETHING_NEW", message: " ", status: nil), AISongText.generic)
        XCTAssertEqual(AISongText.error(code: AISongCode.dailyCap, status: signedIn, time: { _ in "1:00 AM" }),
                       "Today's AI songs are all taken. New ones open at 1:00 AM.")
        XCTAssertEqual(AISongText.error(code: AISongCode.sourceTooShort, status: signedIn), AISongText.tooShort(min: 6))
    }

    func testEveryFailureHasCopy() {
        let failures = ["rejected", "provider_error", "timeout", "source_invalid", "daily_cap", "unavailable",
                        "canceled", "upload_expired", "something_new"]
        for failure in failures {
            XCTAssertFalse(AISongText.failure(failure, provider: "suno").isEmpty, failure)
        }
        XCTAssertTrue(AISongText.failure("rejected", provider: "suno").hasPrefix("Suno"))
        XCTAssertTrue(AISongText.failure("rejected", provider: "fake").hasPrefix("The test provider"))
        XCTAssertTrue(AISongText.failure("source_invalid", provider: "suno").contains("didn't use one of your AI songs"))
        XCTAssertFalse(AISongText.failure("provider_error", provider: "suno").contains("didn't use"))
        XCTAssertEqual(AISongText.failure(nil, provider: "suno"), "This AI song didn't finish.")
    }

    func testAllowanceLines() {
        let resets = Self.date("2027-01-01T00:00:00.000Z")
        let date: (Date) -> String = { _ in "Jan 1, 2027" }
        XCTAssertEqual(AISongText.allowanceLine(AISongAllowance(limit: 3, used: 1, remaining: 2, resetsAt: resets), date: date),
                       "2 of 3 AI songs left this month")
        XCTAssertEqual(AISongText.allowanceLine(AISongAllowance(limit: 3, used: 3, remaining: 0, resetsAt: resets), date: date),
                       "You've made your 3 AI songs for this month. You can make more from Jan 1, 2027.")
        XCTAssertEqual(AISongText.allowanceLine(AISongAllowance(limit: 3, used: 1, remaining: 0, resetsAt: resets), date: date),
                       "You've used this month's tries. You can try again from Jan 1, 2027.")
    }

    func testCopyFallsBackKeyByKey() {
        for key in AISongCopy.Key.allCases {
            XCTAssertFalse(AISongCopy.fallback[key].isEmpty, key.rawValue)
            XCTAssertEqual(AISongCopy(values: [key.rawValue: "Server"])[key], "Server")
            XCTAssertEqual(AISongCopy(values: [key.rawValue: "  "])[key], key.fallback)
        }
        let partial = AISongCopy(values: ["label": "Server label"])
        XCTAssertEqual(partial[.label], "Server label")
        XCTAssertEqual(partial[.shareText], AISongCopy.Key.shareText.fallback)
        XCTAssertEqual(AISongText.plusNote(.fallback, limit: 3).contains("up to 3 AI songs"), true)
    }

    /// The edge cases of 2.1, 2.5, 2.15 and 4.2 that Android implements the same way
    /// (AISongParityTest on android/1.0.2-songs).
    func testEdgeCaseFallbacksMatchAndroid() throws {
        // Consent: the body is required (one non-blank paragraph); title and agree fall back.
        func consentStatus(_ change: (inout [String: Any]) -> Void) throws -> AISongStatus? {
            var object = try fixture("status_signed_in")
            var consent = try XCTUnwrap(object["consent"] as? [String: Any])
            change(&consent)
            object["consent"] = consent
            return AISongStatus.decode(try data(object))
        }
        let noTitle = try XCTUnwrap(consentStatus { _ = $0.removeValue(forKey: "title") })
        XCTAssertTrue(noTitle.available)
        XCTAssertEqual(noTitle.consent?.displayTitle, "Before you make an AI song")
        let noAgree = try XCTUnwrap(consentStatus { $0["agree"] = " " })
        XCTAssertEqual(noAgree.consent?.displayAgree, "I'm 18 or older. Send my takes to Suno")
        let noLinks = try XCTUnwrap(consentStatus { _ = $0.removeValue(forKey: "links") })
        XCTAssertEqual(noLinks.consent?.links, [])
        let refused: [(inout [String: Any]) -> Void] = [
            { _ = $0.removeValue(forKey: "body") },
            { $0["body"] = [String]() },
            { $0["body"] = ["", "  "] },
            { $0["body"] = "One paragraph" },
            { _ = $0.removeValue(forKey: "version") },
        ]
        for change in refused {
            let decoded = try XCTUnwrap(consentStatus(change))
            XCTAssertNil(decoded.consent)
            XCTAssertFalse(decoded.available)
        }

        // Allowance needs resets_at.
        var noReset = try fixture("status_signed_in")
        var allowance = try XCTUnwrap(noReset["allowance"] as? [String: Any])
        allowance.removeValue(forKey: "resets_at")
        noReset["allowance"] = allowance
        let withoutReset = try XCTUnwrap(AISongStatus.decode(try data(noReset)))
        XCTAssertNil(withoutReset.allowance)
        XCTAssertFalse(withoutReset.available)

        // ALLOWANCE_USED with no allowance known; the server's text is not shown.
        XCTAssertEqual(AISongText.error(code: AISongCode.allowanceUsed, message: "Server words.", status: nil),
                       "You've made your AI songs for this month.")
        // Today full with no reset time.
        XCTAssertEqual(AISongText.dailyFull(resetsAt: nil), "Today's AI songs are all taken. Try again tomorrow.")
        var signedIn = try status("status_signed_in")
        signedIn.dailyResetsAt = nil
        XCTAssertEqual(AISongText.error(code: AISongCode.dailyCap, status: signedIn),
                       "Today's AI songs are all taken. Try again tomorrow.")

        // plus_note with no limit leaves its sentence out.
        XCTAssertEqual(AISongText.plusNote(.fallback, limit: nil),
                       "A limited number can be made each day. HandStrudel+ also includes camera filters, hand themes and everything in Pro.")
        XCTAssertEqual(AISongText.withoutLimitSentence("First. Up to {limit} songs. Last"), "First. Last")
        XCTAssertEqual(AISongText.withoutLimitSentence("Up to {limit} songs"), "")
        XCTAssertEqual(AISongText.withoutLimitSentence("No marker."), "No marker.")

        // File extension: ext cleaned, else from content_type, else bin.
        func version(_ object: [String: Any]) throws -> AISongVersion {
            try AISongDates.decoder().decode(AISongVersion.self, from: data(object))
        }
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/mpeg", "ext": "mp3"]).ext, "mp3")
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/mpeg"]).ext, "mp3")
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/wav", "ext": "./"]).ext, "wav")
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/mp4"]).ext, "m4a")
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/ogg"]).ext, "bin")
        XCTAssertEqual(try version(["n": 1]).ext, "bin")
        XCTAssertEqual(try version(["n": 1, "content_type": "audio/mpeg", "ext": "m/p3"]).ext, "mp3")
    }

    /// 4.2: one incomplete link, copy key, preset, version or job is dropped (or falls back) on
    /// its own. The same JSON and expectations as AISongParityTest.lenientPartsDecodeItemByItem
    /// on android/1.0.2-songs.
    func testLenientPartsMatchAndroid() throws {
        func json(_ text: String) throws -> Any {
            try JSONSerialization.jsonObject(with: Data(text.utf8), options: [.fragmentsAllowed])
        }
        func signedIn(_ key: String, _ value: String) throws -> AISongStatus {
            var object = try fixture("status_signed_in")
            object[key] = try json(value)
            return try XCTUnwrap(AISongStatus.decode(try data(object)))
        }

        // Links: only the incomplete ones are dropped.
        var linked = try fixture("status_signed_in")
        var consent = try XCTUnwrap(linked["consent"] as? [String: Any])
        consent["links"] = try json(#"[{"label":"Terms","url":"https://handstrudel.com/terms"},{"label":"No url"},{"url":"https://handstrudel.com/privacy"},{"label":7,"url":"https://handstrudel.com/x"},null,"text"]"#)
        linked["consent"] = consent
        let links = try XCTUnwrap(AISongStatus.decode(try data(linked)))
        XCTAssertTrue(links.available)
        XCTAssertEqual(links.consent?.links, [AISongConsentLink(label: "Terms", url: "https://handstrudel.com/terms")])

        // Copy: a null, number or blank value falls back for that key only.
        let copy = try signedIn("copy", #"{"label":null,"share_text":"Server share text","file_suffix":5,"button_note":"  ","send_note":"Server send note"}"#)
        XCTAssertTrue(copy.available)
        XCTAssertEqual(copy.copy[.label], "AI-generated · Made with Suno")
        XCTAssertEqual(copy.copy[.shareText], "Server share text")
        XCTAssertEqual(copy.copy[.fileSuffix], "Made with Suno")
        XCTAssertEqual(copy.copy[.buttonNote], "AI-generated with Suno")
        XCTAssertEqual(copy.copy[.sendNote], "Server send note")

        // Style: text bounds default to 3 and 120; an incomplete preset is dropped; presets are required.
        let style = try signedIn("style", #"{"presets":[{"id":"lofi","label":"Lo-fi"},{"id":"pop"},{"label":"No id"},"rock"]}"#)
        XCTAssertTrue(style.available)
        XCTAssertEqual(style.style?.textMin, 3)
        XCTAssertEqual(style.style?.textMax, 120)
        XCTAssertEqual(style.style?.presets, [AISongPreset(id: "lofi", label: "Lo-fi")])
        let noPresets = try signedIn("style", #"{"text_min":3,"text_max":120}"#)
        XCTAssertNil(noPresets.style)
        XCTAssertFalse(noPresets.available)

        // Active job: created_at may be missing.
        let active = try signedIn("active_job", #"{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","source_id":null}"#)
        XCTAssertEqual(active.activeJob?.id, UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11"))
        XCTAssertNil(active.activeJob?.sourceID)
        XCTAssertNil(active.activeJob?.createdAt)

        // Versions: one without a whole `n` is dropped; the rest are kept, ordered by n.
        let got = try AISongDates.decoder().decode(AISongJobResponse.self, from: Data(#"{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"ready","provider":"suno","versions":[{"n":2,"content_type":"audio/mpeg","ext":"mp3"},{"content_type":"audio/mpeg","ext":"mp3"},{"n":"three"},null,{"n":1,"content_type":"audio/wav"}]}}"#.utf8)).job
        XCTAssertEqual(got.status, .ready)
        XCTAssertNil(got.createdAt)
        XCTAssertEqual(got.style.label, "Your own")
        XCTAssertEqual(got.style.display, "Your own")
        XCTAssertEqual(got.versions.map(\.n), [1, 2])
        XCTAssertEqual(got.versions.map(\.ext), ["wav", "mp3"])

        // Jobs: one that doesn't decode is dropped; only `id` is required.
        let page = try AISongDates.decoder().decode(AISongPage.self, from: Data(#"{"jobs":[{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"ready","created_at":"2026-12-10T18:04:00.000Z","style":{"preset":"lofi","label":"Lo-fi","text":null}},{"status":"ready"},{"id":"not-a-uuid"},"text",null,{"id":"5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10"}],"next":null}"#.utf8))
        XCTAssertEqual(page.jobs.map(\.id), [UUID(uuidString: "0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")!,
                                             UUID(uuidString: "5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10")!])
        XCTAssertNil(page.next)
        XCTAssertEqual(page.jobs[0].createdAt, Self.date("2026-12-10T18:04:00.000Z"))
        XCTAssertEqual(page.jobs[0].style.display, "Lo-fi")
        let bare = page.jobs[1]
        XCTAssertEqual(bare.status, .failed)
        XCTAssertNil(bare.createdAt)
        XCTAssertEqual(bare.style.label, "Your own")
        XCTAssertEqual(bare.provider, "suno")
        XCTAssertTrue(bare.instrumental)
        XCTAssertTrue(bare.versions.isEmpty)
        XCTAssertThrowsError(try AISongDates.decoder().decode(AISongPage.self, from: Data(#"{"jobs":"none"}"#.utf8)))

        // Upload: expires_at may be missing and method defaults to PUT; without url there is no upload.
        let upload = try AISongDates.decoder().decode(AISongCreateResponse.self, from: Data(#"{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"url":"https://handstrudel.com/upload","headers":{"Content-Type":"audio/wav"}}}"#.utf8))
        XCTAssertEqual(upload.job.status, .awaitingUpload)
        XCTAssertEqual(upload.upload?.method, "PUT")
        XCTAssertEqual(upload.upload?.url.absoluteString, "https://handstrudel.com/upload")
        XCTAssertEqual(upload.upload?.headers, ["Content-Type": "audio/wav"])
        XCTAssertNil(upload.upload?.expiresAt)
        let noURL = try AISongDates.decoder().decode(AISongCreateResponse.self, from: Data(#"{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"method":"PUT"}}"#.utf8))
        XCTAssertNil(noURL.upload)
        // A header that is not a string, or is blank, is left out; the string headers are kept.
        let mixed = try AISongDates.decoder().decode(AISongCreateResponse.self, from: Data(#"{"job":{"id":"0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11","status":"awaiting_upload"},"upload":{"url":"https://handstrudel.com/upload","headers":{"Content-Type":"audio/wav","Content-Length":5,"X-Flag":true,"X-Null":null,"X-Blank":"  ","X-Object":{"a":"b"},"If-None-Match":"*"}}}"#.utf8))
        XCTAssertEqual(mixed.upload?.headers, ["Content-Type": "audio/wav", "If-None-Match": "*"])
    }

    func testFakeProviderStrings() {
        let fake = AISongLabels(provider: "fake", copy: AISongCopy(values: ["label": "Server label"]))
        XCTAssertEqual(fake.label, "AI-generated · Test song (not made by Suno)")
        XCTAssertEqual(fake.shareText, "Test song from HandStrudel.")
        let real = AISongLabels(provider: "suno", copy: .fallback)
        XCTAssertEqual(real.label, "AI-generated · Made with Suno")
        XCTAssertEqual(real.shareText, "AI-generated song made with HandStrudel and Suno.")
    }

    // MARK: 8. Link

    func testLinkParsing() {
        XCTAssertTrue(AISongLink.matches(URL(string: "handstrudel://ai-songs")!))
        XCTAssertTrue(AISongLink.matches(AISongLink.url))
        XCTAssertFalse(AISongLink.matches(URL(string: "handstrudel://ai-songs/x")!))
        XCTAssertFalse(AISongLink.matches(URL(string: "https://handstrudel.com/ai-songs")!))
        XCTAssertFalse(AISongLink.matches(URL(string: "https://ai-songs")!))
        XCTAssertFalse(AISongLink.matches(URL(string: "handstrudel://watch/ai-songs")!))
        XCTAssertEqual(PushSupport.link(from: ["link": "handstrudel://ai-songs"]), AISongLink.url)
        let pushes = ["push_ready", "push_failed"].compactMap { Self.fixtures[$0] as? [String: Any] }
        XCTAssertEqual(pushes.count, 2)
        for push in pushes {
            XCTAssertEqual(PushSupport.link(from: ["link": push["link"] as Any]), AISongLink.url)
        }
    }

    // MARK: 9. The create flow (4.11)

    /// A runner over the fake service, with every call and request id recorded.
    @MainActor
    private final class Harness {
        let fake = AISongFakeService(consentAccepted: true)
        let account = UUID()
        var requestIDs: [UUID] = []
        var exports = 0
        var deletes: [UUID] = []
        var createError: [AISongError] = []
        var submitError: [AISongError] = []
        var submitStatus: String?
        var uploadDelay: Double = 0
        var clock: [Date] = []
        /// Runs inside the export, before `exportError` is thrown.
        var duringExport: (() -> Void)?
        var exportError: Error?
        let file: URL
        let sourceID = UUID()

        init() throws {
            file = FileManager.default.temporaryDirectory.appending(path: "ai-song-runner-\(UUID().uuidString).wav")
            try Data(repeating: 7, count: 4_096).write(to: file)
        }

        lazy var runner: AISongCreateRunner = AISongCreateRunner(AISongCreateRunner.Dependencies(
            export: { [unowned self] format in
                exports += 1
                duringExport?()
                if let exportError { throw exportError }
                return AISongExportedSource(url: file, format: format, bytes: 4_096, seconds: 8, ownsFile: false)
            },
            create: { [unowned self] request in
                requestIDs.append(request.requestID)
                if !createError.isEmpty { throw createError.removeFirst() }
                return try await fake.create(request, accountID: account)
            },
            upload: { [unowned self] file, upload in
                if uploadDelay > 0 { try await Task.sleep(nanoseconds: UInt64(uploadDelay * 1_000_000_000)) }
                return try await fake.upload(file: file, to: upload)
            },
            submit: { [unowned self] id in
                if !submitError.isEmpty { throw submitError.removeFirst() }
                var job = try await fake.submit(id, accountID: account)
                if let submitStatus { job.rawStatus = submitStatus }
                return job
            },
            delete: { [unowned self] id in
                deletes.append(id)
                try await fake.delete(id, accountID: account)
            },
            refreshStatus: { [unowned self] in fake.currentStatus() },
            sleep: { _ in },
            now: { [unowned self] in clock.isEmpty ? Date() : clock.removeFirst() }))

        var status: AISongStatus { fake.currentStatus()! }

        func request(_ style: AISongStyleChoice = .preset("lofi")) -> AISongCreateRunner.Request {
            AISongCreateRunner.Request(style: style, instrumental: true, sourceID: sourceID, build: 1, region: nil)
        }

        deinit { try? FileManager.default.removeItem(at: file) }
    }

    @MainActor
    func testCreateHappyPath() async throws {
        let h = try Harness()
        let before = h.runner.requestID
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started(let job) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(job.status, .queued)
        XCTAssertEqual(h.fake.calls, ["create", "upload", "submit"])
        XCTAssertEqual(h.requestIDs, [before])
        XCTAssertNotEqual(h.runner.requestID, before, "a new request id after a queued job")
        XCTAssertEqual(h.runner.phase, .idle)
    }

    @MainActor
    func testReplayAfterANetworkErrorKeepsTheRequestID() async throws {
        let h = try Harness()
        h.createError = [.transport, .http(503)]
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.requestIDs.count, 3)
        XCTAssertEqual(Set(h.requestIDs).count, 1)
    }

    @MainActor
    func testUploadAnswer412IsStored() async throws {
        let h = try Harness()
        h.fake.uploadStatuses = [412]
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.fake.calls, ["create", "upload", "submit"])
    }

    @MainActor
    func testExpiredUploadLinkAsksCreateOnceMore() async throws {
        let h = try Harness()
        // The first check sees the link as expired.
        h.clock = [Date().addingTimeInterval(3_600)]
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.fake.calls, ["create", "create", "upload", "submit"])
        XCTAssertEqual(Set(h.requestIDs).count, 1)

        let forbidden = try Harness()
        forbidden.fake.uploadStatuses = [403]
        let second = await forbidden.runner.run(forbidden.request(), status: forbidden.status)
        guard case .started = second else { return XCTFail("\(second)") }
        XCTAssertEqual(forbidden.fake.calls, ["create", "upload", "create", "upload", "submit"])
    }

    @MainActor
    func testUploadFailureKeepsTheRequestIDForTryingAgain() async throws {
        let h = try Harness()
        h.fake.uploadStatuses = [500, 500]
        let outcome = await h.runner.run(h.request(), status: h.status)
        XCTAssertEqual(outcome, .error(AISongText.uploadFailed, code: nil))
        let first = h.requestIDs.first
        let again = await h.runner.run(h.request(), status: h.status)
        guard case .started = again else { return XCTFail("\(again)") }
        XCTAssertEqual(h.requestIDs.last, first)
    }

    @MainActor
    func testUploadMissingUploadsAgain() async throws {
        let h = try Harness()
        h.submitError = [.server(code: AISongCode.uploadMissing, message: "", httpStatus: 409)]
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.fake.calls, ["create", "upload", "create", "upload", "submit"])
        XCTAssertEqual(Set(h.requestIDs).count, 1)
    }

    @MainActor
    func testSourceFormatIsRetriedOnceWithANewExport() async throws {
        let h = try Harness()
        h.createError = [.server(code: AISongCode.sourceFormat, message: "", httpStatus: 422)]
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .started = outcome else { return XCTFail("\(outcome)") }
        XCTAssertEqual(h.exports, 2)
        XCTAssertEqual(h.requestIDs.count, 2)
        XCTAssertNotEqual(h.requestIDs[0], h.requestIDs[1])

        let twice = try Harness()
        twice.createError = [.server(code: AISongCode.sourceFormat, message: "", httpStatus: 422),
                             .server(code: AISongCode.sourceFormat, message: "", httpStatus: 422)]
        let second = await twice.runner.run(twice.request(), status: twice.status)
        XCTAssertEqual(second, .error(AISongText.couldNotPrepare, code: AISongCode.sourceFormat))
        XCTAssertEqual(twice.exports, 2)
    }

    @MainActor
    func testNewRequestIDPerPresentationAfterFailureAndAfterARefusedSubmit() async throws {
        let one = try Harness()
        let two = try Harness()
        XCTAssertNotEqual(one.runner.requestID, two.runner.requestID, "a new runner per presentation")

        let failed = try Harness()
        failed.submitStatus = "failed"
        let before = failed.runner.requestID
        let outcome = await failed.runner.run(failed.request(), status: failed.status)
        guard case .failed = outcome else { return XCTFail("\(outcome)") }
        XCTAssertNotEqual(failed.runner.requestID, before)

        let refused = try Harness()
        refused.submitError = [.server(code: AISongCode.rateLimited, message: "", httpStatus: 429)]
        let first = refused.runner.requestID
        let answer = await refused.runner.run(refused.request(), status: refused.status)
        XCTAssertEqual(answer, .error(AISongText.error(code: AISongCode.rateLimited, status: nil)!, code: AISongCode.rateLimited))
        XCTAssertNotEqual(refused.runner.requestID, first)

        // A different style is a new attempt too.
        let restyled = try Harness()
        restyled.fake.uploadStatuses = [500, 500]
        _ = await restyled.runner.run(restyled.request(.preset("lofi")), status: restyled.status)
        let kept = restyled.runner.requestID
        _ = await restyled.runner.run(restyled.request(.preset("pop")), status: restyled.status)
        XCTAssertNotEqual(restyled.requestIDs.last, kept)
    }

    @MainActor
    func testConsentAndSignInRefusalsAskForThem() async throws {
        let h = try Harness()
        h.createError = [.server(code: AISongCode.consentRequired, message: "", httpStatus: 403)]
        let outcome = await h.runner.run(h.request(), status: h.status)
        XCTAssertEqual(outcome, .needsConsent)

        let signedOut = try Harness()
        signedOut.createError = [.signedOut]
        let second = await signedOut.runner.run(signedOut.request(), status: signedOut.status)
        XCTAssertEqual(second, .needsSignIn)
    }

    @MainActor
    func testCancelDuringUploadDeletesTheReservation() async throws {
        let h = try Harness()
        h.uploadDelay = 5
        let runner = h.runner
        let work = Task { await runner.run(h.request(), status: h.status) }
        var waited = 0
        while !h.fake.calls.contains("create") || runner.phase != .uploading {
            try await Task.sleep(nanoseconds: 10_000_000)
            waited += 1
            if waited > 500 { break }
        }
        XCTAssertTrue(runner.canCancel)
        runner.cancel()
        let outcome = await work.value
        XCTAssertEqual(outcome, .cancelled)
        XCTAssertEqual(h.deletes.count, 1)
        XCTAssertTrue(h.fake.calls.contains("delete"))
        XCTAssertFalse(h.fake.calls.contains("submit"))
    }

    @MainActor
    func testAnExportCutOffInTheBackgroundReadsInterrupted() async throws {
        let h = try Harness()
        h.exportError = AISongSourceError.unreadable
        h.duringExport = { [unowned h] in h.runner.noteBackgrounded() }
        let interrupted = await h.runner.run(h.request(), status: h.status)
        XCTAssertEqual(interrupted, .error(AISongText.interrupted, code: nil))

        // Without leaving the foreground the same failure means the take's audio is the problem.
        h.duringExport = nil
        let failed = await h.runner.run(h.request(), status: h.status)
        XCTAssertEqual(failed, .error(AISongText.couldNotPrepare, code: nil))
        XCTAssertEqual(h.fake.calls, [], "nothing was sent")
    }

    @MainActor
    func testBackgroundAfterPreparingDoesNotReadInterrupted() async throws {
        let h = try Harness()
        h.createError = [.server(code: AISongCode.tryAgain, message: "", httpStatus: 503)]
        // Backgrounded while idle: not an interrupted export.
        h.runner.noteBackgrounded()
        let outcome = await h.runner.run(h.request(), status: h.status)
        guard case .error(let text, _) = outcome else { return XCTFail("\(outcome)") }
        XCTAssertNotEqual(text, AISongText.interrupted)
    }

    // MARK: 9b. Safeguards around the flow

    func testAJamThatStartsBeforeCaptureMarksTheTake() throws {
        // ContentView marks the active take whenever a jam becomes active, also while ReplayKit
        // still waits for the screen-recording permission (isRecording is still false then).
        XCTAssertNil(AISongEligibility.markedForJam(nil), "no take: nothing to mark")
        let take = draft(jam: false)
        let marked = AISongEligibility.markedForJam(take)
        XCTAssertEqual(marked?.recordedInJam, true)
        XCTAssertEqual(marked?.id, take.id)
        XCTAssertNil(AISongEligibility.markedForJam(draft(jam: true)), "already marked")
        let limits = AISongSourceLimits(format: .wav, contentType: "audio/wav", minSeconds: 6, maxSeconds: 60,
                                        maxBytes: 12_582_912)
        XCTAssertEqual(AISongEligibility.check(draft: try XCTUnwrap(marked), hasAudio: true, outputSeconds: 30,
                                               limits: limits),
                       .blocked(AISongText.jam))
    }

    @MainActor
    func testReportNoteIsLimitedInCodePointsWithoutNUL() {
        let emoji = String(repeating: "a", count: 299) + "👍🏽"
        let limited = AISongReportView.limitedNote(emoji)
        XCTAssertEqual(AISongStyleRule.codePoints(limited), 300, "the server counts code points")
        // 300 characters of e + combining acute are 600 code points: cut to 300.
        let combining = String(repeating: "e\u{301}", count: 300)
        XCTAssertEqual(combining.count, 300)
        XCTAssertEqual(AISongStyleRule.codePoints(AISongReportView.limitedNote(combining)), 300)
        XCTAssertEqual(AISongReportView.limitedNote("a\u{0}b"), "ab")
        XCTAssertEqual(AISongReportView.limitedNote("short note"), "short note")
    }

    func testDeletingRemovesTheDownloadedVersions() throws {
        let id = UUID()
        let version = AISongFiles.cacheFolder(jobID: id).appending(path: "v1.mp3")
        try FileManager.default.createDirectory(at: version.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(repeating: 1, count: 16).write(to: version)
        AISongFiles.removeCache(jobID: id)
        XCTAssertFalse(FileManager.default.fileExists(atPath: version.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: AISongFiles.cacheFolder(jobID: id).path))
    }

    // MARK: 10. WAV export

    func testWAVConversionStopsWhenCancelled() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "ai-song-wav-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let source = folder.appending(path: "take.m4a")
        // 44.1 kHz copies chunk by chunk; 32 kHz goes through the resampler.
        for rate in [44_100.0, 32_000.0] {
            try AISongFakeService.writeTone(to: source, seconds: 2, aac: true, sampleRate: rate, channels: 1)
            var checks = 0
            XCTAssertThrowsError(try AISongSourceAudio.convertToWAV(
                source: source, destination: folder.appending(path: "take.wav"),
                isCancelled: { checks += 1; return checks > 1 })) { error in
                XCTAssertTrue(error is CancellationError, "\(error)")
            }
            XCTAssertEqual(checks, 2, "stopped at the first chunk")
        }
    }

    private func wavHeader(_ url: URL) throws -> (format: UInt16, channels: UInt16, rate: UInt32, bits: UInt16, dataBytes: UInt32) {
        let bytes = [UInt8](try Data(contentsOf: url))
        func u16(_ at: Int) -> UInt16 { UInt16(bytes[at]) | UInt16(bytes[at + 1]) << 8 }
        func u32(_ at: Int) -> UInt32 {
            UInt32(bytes[at]) | UInt32(bytes[at + 1]) << 8 | UInt32(bytes[at + 2]) << 16 | UInt32(bytes[at + 3]) << 24
        }
        func tag(_ at: Int) -> String { String(decoding: bytes[at..<at + 4], as: UTF8.self) }
        XCTAssertEqual(tag(0), "RIFF")
        XCTAssertEqual(tag(8), "WAVE")
        var offset = 12
        var format: (UInt16, UInt16, UInt32, UInt16)?
        var dataBytes: UInt32?
        while offset + 8 <= bytes.count {
            let id = tag(offset)
            let size = Int(u32(offset + 4))
            if id == "fmt " { format = (u16(offset + 8), u16(offset + 10), u32(offset + 12), u16(offset + 22)) }
            if id == "data" { dataBytes = UInt32(size) }
            offset += 8 + size + (size % 2)
        }
        let fmt = try XCTUnwrap(format, "no fmt chunk")
        return (fmt.0, fmt.1, fmt.2, fmt.3, try XCTUnwrap(dataBytes, "no data chunk"))
    }

    func testWAVExportFromAnAACFixture() throws {
        for channels: AVAudioChannelCount in [1, 2] {
            let folder = FileManager.default.temporaryDirectory.appending(path: "ai-song-wav-\(UUID().uuidString)")
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: folder) }
            let source = folder.appending(path: "take.m4a")
            try AISongFakeService.writeTone(to: source, seconds: 2, aac: true, sampleRate: 44_100, channels: channels)
            let input = try AVAudioFile(forReading: source)
            let inputSeconds = Double(input.length) / input.processingFormat.sampleRate

            let wav = folder.appending(path: "take.wav")
            let result = try AISongSourceAudio.convertToWAV(source: source, destination: wav)
            XCTAssertEqual(result.rate, 44_100)

            let header = try wavHeader(wav)
            XCTAssertEqual(header.format, 1, "PCM")
            XCTAssertEqual(header.channels, UInt16(channels))
            XCTAssertEqual(header.rate, 44_100)
            XCTAssertEqual(header.bits, 16)
            let seconds = Double(header.dataBytes) / Double(UInt32(channels) * 2) / 44_100
            XCTAssertEqual(seconds, inputSeconds, accuracy: 0.05)
            XCTAssertEqual(Double(result.count) / result.rate, inputSeconds, accuracy: 0.05)
        }
    }

    func testWAVExportResamplesOddRates() throws {
        let folder = FileManager.default.temporaryDirectory.appending(path: "ai-song-wav-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let source = folder.appending(path: "take.m4a")
        try AISongFakeService.writeTone(to: source, seconds: 2, aac: true, sampleRate: 32_000, channels: 1)
        let wav = folder.appending(path: "take.wav")
        let result = try AISongSourceAudio.convertToWAV(source: source, destination: wav)
        XCTAssertEqual(result.rate, 44_100)
        XCTAssertEqual(try wavHeader(wav).rate, 44_100)
        XCTAssertEqual(Double(result.count) / result.rate, 2, accuracy: 0.1)
    }

    // MARK: 11. File names and share text

    func testFileNamesAndShareText() {
        let real = AISongLabels(provider: "suno", copy: .fallback)
        let name = real.fileName(styleLabel: "Lo-fi", version: 1, ext: "mp3")
        XCTAssertTrue(name.contains("AI"))
        XCTAssertTrue(name.contains("Suno"))
        XCTAssertTrue(name.hasSuffix(".mp3"))
        XCTAssertFalse(name.contains("/"))

        let fake = AISongLabels(provider: "fake", copy: .fallback)
        let fakeName = fake.fileName(styleLabel: "dreamy: synth/pop", version: 2, ext: "wav")
        XCTAssertTrue(fakeName.contains("AI"))
        XCTAssertTrue(fakeName.contains("test"))
        XCTAssertFalse(fakeName.contains("Suno"))
        XCTAssertFalse(fakeName.contains(":"))
        XCTAssertFalse(fakeName.dropLast(4).contains("/"))
        XCTAssertTrue(fakeName.hasSuffix(".wav"))
        XCTAssertEqual(real.shareText, AISongCopy.Key.shareText.fallback)
    }
}
