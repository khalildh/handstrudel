import WebKit
import XCTest
@testable import HandStrudel

/// docs/ai-songs.md 4.5, 15.10, 15.11: embed versions decode leniently, only Suno's own embed
/// links are accepted, and the player's navigation policy keeps it on the embed.
final class SunoEmbedTests: XCTestCase {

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

    private func fixture(_ key: String) throws -> [String: Any] {
        try XCTUnwrap(Self.fixtures[key] as? [String: Any], "missing fixture \(key)")
    }

    private func job(_ object: [String: Any]) throws -> AISongJob {
        let data = try JSONSerialization.data(withJSONObject: object)
        return try AISongDates.decoder().decode(AISongJobResponse.self, from: data).job
    }

    /// The embed fixture with version 1 changed by `change`.
    private func embedJob(_ change: (inout [String: Any]) -> Void) throws -> AISongJob {
        var response = try fixture("get_response_ready_embed")
        var job = try XCTUnwrap(response["job"] as? [String: Any])
        var versions = try XCTUnwrap(job["versions"] as? [[String: Any]])
        change(&versions[0])
        job["versions"] = versions
        response["job"] = job
        return try self.job(response)
    }

    private let clip = "c7208d82-d1c3-4edc-bd2e-f5dbc5337b2b"
    private var embed: URL { URL(string: "https://suno.com/embed/\(clip)")! }

    // MARK: - Decoding

    func testTheEmbedFixtureDecodes() throws {
        let job = try job(fixture("get_response_ready_embed"))
        XCTAssertEqual(job.status, .ready)
        XCTAssertEqual(job.versions.count, 2)

        let first = job.versions[0]
        XCTAssertEqual(first.playback, .embed(embed))
        XCTAssertFalse(first.hasFile)
        XCTAssertNil(first.url)
        XCTAssertNil(first.urlExpiresAt)
        XCTAssertNil(first.bytes)
        XCTAssertEqual(first.seconds, 55.16)
        XCTAssertEqual(first.clipID, clip)
        XCTAssertEqual(first.title, "HandStrudel AI song")
        XCTAssertEqual(first.style, "lo-fi, warm keys")
        XCTAssertEqual(first.songURL, URL(string: "https://suno.com/song/\(clip)"))
        XCTAssertEqual(first.coverImageURL, URL(string: "https://cdn2.suno.ai/image_\(clip).jpeg"))

        let reported = job.versions[1]
        XCTAssertTrue(reported.reported)
        XCTAssertEqual(reported.playback, .embed(nil))
        XCTAssertNil(reported.playback.embedURL)
        XCTAssertNil(reported.songURL)
        XCTAssertNil(reported.clipID)
        XCTAssertFalse(reported.hasFile)
        // Hidden (2.11): nothing of Suno's content shows next to "You reported this version".
        XCTAssertNil(reported.coverImageURL)
        XCTAssertNil(reported.title)
        XCTAssertNil(reported.style)
    }

    func testReportingAVersionHidesItsContent() throws {
        var version = try job(fixture("get_response_ready_embed")).versions[0]
        XCTAssertNotNil(version.coverImageURL)
        version.hideReported()
        XCTAssertTrue(version.reported)
        XCTAssertEqual(version.playback, .embed(nil))
        XCTAssertNil(version.songURL)
        XCTAssertNil(version.clipID)
        XCTAssertNil(version.coverImageURL)
        XCTAssertNil(version.title)
        XCTAssertNil(version.style)
    }

    func testAudioFixturesStayAudio() throws {
        let job = try job(fixture("get_response_ready"))
        XCTAssertEqual(job.versions.map(\.playback), [.audio, .audio])
        XCTAssertTrue(job.versions.allSatisfy(\.hasFile))
        XCTAssertNotNil(job.versions[0].url)
        XCTAssertNil(job.versions[0].songURL)
        XCTAssertNil(job.versions[0].title)
    }

    func testA102AnswerWithoutPlaybackIsAudio() throws {
        var response = try fixture("get_response_ready")
        var job = try XCTUnwrap(response["job"] as? [String: Any])
        var versions = try XCTUnwrap(job["versions"] as? [[String: Any]])
        for index in versions.indices {
            for key in ["playback", "clip_id", "title", "style", "song_url", "cover_image_url"] {
                versions[index].removeValue(forKey: key)
            }
        }
        job["versions"] = versions
        response["job"] = job
        let decoded = try self.job(response)
        XCTAssertEqual(decoded.versions.map(\.playback), [.audio, .audio])
        XCTAssertNotNil(decoded.versions[0].url)

        let null = try embedJob { $0["playback"] = NSNull() }
        XCTAssertEqual(null.versions[0].playback, .audio)
    }

    func testUnknownOrMalformedPlaybackIsUnavailable() throws {
        let cases: [Any] = [
            ["kind": "hls", "embed_url": "https://suno.com/embed/\(clip)"],
            ["kind": "EMBED", "embed_url": "https://suno.com/embed/\(clip)"],
            ["embed_url": "https://suno.com/embed/\(clip)"],
            ["kind": 1],
            "embed",
            [1, 2],
        ]
        for value in cases {
            let job = try embedJob { $0["playback"] = value }
            XCTAssertEqual(job.versions.count, 2, "one odd version never drops its neighbours: \(value)")
            XCTAssertEqual(job.versions[0].playback, .unavailable, "\(value)")
            XCTAssertFalse(job.versions[0].hasFile)
            XCTAssertNil(job.versions[0].url)
        }
    }

    func testAnEmbedWithABadLinkHasNoPlayer() throws {
        let bad: [Any] = [
            NSNull(), 7, "",
            "http://suno.com/embed/\(clip)",
            "https://www.suno.com/embed/\(clip)",
            "https://suno.com.evil.example/embed/\(clip)",
            "https://evil.example/embed/\(clip)",
            "https://suno.com:8443/embed/\(clip)",
            "https://user:pass@suno.com/embed/\(clip)",
            "https://suno.com/embed/\(clip)?autoplay=1",
            "https://suno.com/embed/\(clip)#t=1",
            "https://suno.com/song/\(clip)",
            "https://suno.com/embed/not-a-clip",
            "https://suno.com/embed/\(clip)/extra",
            "https://suno.com/embed//\(clip)",
            "javascript:alert(1)",
        ]
        for value in bad {
            let job = try embedJob { $0["playback"] = ["kind": "embed", "embed_url": value] as [String: Any] }
            XCTAssertEqual(job.versions[0].playback, .embed(nil), "\(value)")
        }
    }

    func testAFileLinkOnAnEmbedVersionIsIgnored() throws {
        let job = try embedJob {
            $0["url"] = "https://example.com/file.mp3"
            $0["url_expires_at"] = "2026-12-10T18:21:41.000Z"
        }
        XCTAssertNil(job.versions[0].url)
        XCTAssertNil(job.versions[0].urlExpiresAt)
        XCTAssertEqual(job.versions[0].playback, .embed(embed))
    }

    func testDisplayFieldsAreLenient() throws {
        let job = try embedJob {
            $0["title"] = "   "
            $0["style"] = 42
            $0["clip_id"] = "nope"
            $0["song_url"] = "https://evil.example/song/\(self.clip)"
            $0["cover_image_url"] = "http://cdn2.suno.ai/image.jpeg"
        }
        let version = job.versions[0]
        XCTAssertNil(version.title)
        XCTAssertNil(version.style)
        XCTAssertNil(version.clipID)
        XCTAssertNil(version.songURL)
        XCTAssertNil(version.coverImageURL)
        XCTAssertEqual(version.playback, .embed(embed), "the player doesn't depend on the display fields")
    }

    // MARK: - Links

    func testEmbedAndSongLinksAreRebuiltCanonically() {
        XCTAssertEqual(SunoLinks.embedURL("https://suno.com/embed/\(clip.uppercased())"), embed)
        // Exactly the lowercase form, as on Android (AISongEmbed.clipId).
        XCTAssertNil(SunoLinks.embedURL("HTTPS://SUNO.COM/embed/\(clip)"))
        XCTAssertNil(SunoLinks.embedURL("https://Suno.com/embed/\(clip)"))
        XCTAssertNil(SunoLinks.embedURL("https://suno.com/embed/\(clip)/"))
        XCTAssertNil(SunoLinks.embedURL(" https://suno.com/embed/\(clip)"))
        XCTAssertNil(SunoLinks.embedURL("https://suno.com/Embed/\(clip)"))
        XCTAssertNil(SunoLinks.songURL("https://suno.com/song/\(clip)/"))
        XCTAssertNil(SunoLinks.songURL("https://suno.com/song/\(clip)?sh=1"))
        XCTAssertNil(SunoLinks.embedURL(nil))
        XCTAssertEqual(SunoLinks.songURL("https://suno.com/song/\(clip)"), URL(string: "https://suno.com/song/\(clip)"))
        XCTAssertNil(SunoLinks.songURL("https://suno.com/embed/\(clip)"))
        XCTAssertEqual(SunoLinks.clipID(clip.uppercased()), clip)
        XCTAssertNil(SunoLinks.clipID("\(clip)x"))
    }

    func testCoverImagesComeOnlyFromSunoHosts() {
        XCTAssertNotNil(SunoLinks.coverImageURL("https://cdn2.suno.ai/image_\(clip).jpeg"))
        XCTAssertNotNil(SunoLinks.coverImageURL("https://suno.ai/a.png"))
        XCTAssertNotNil(SunoLinks.coverImageURL("https://cdn1.suno.com/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("http://cdn2.suno.ai/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("https://evilsuno.ai/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("https://suno.ai.evil.example/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("https://cdn2.suno.ai:444/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("https://u@cdn2.suno.ai/a.png"))
        XCTAssertNil(SunoLinks.coverImageURL("data:image/png;base64,AAAA"))
        // The same rule as Android's AISongEmbed.isCoverUrl: no query, fragment or bare host.
        XCTAssertNil(SunoLinks.coverImageURL("https://cdn2.suno.ai/a.png?w=100"))
        XCTAssertNil(SunoLinks.coverImageURL("https://cdn2.suno.ai/a.png#x"))
        XCTAssertNil(SunoLinks.coverImageURL("https://cdn2.suno.ai"))
        XCTAssertNil(SunoLinks.coverImageURL("https://cdn2.suno.ai/"))
        XCTAssertNil(SunoLinks.coverImageURL("HTTPS://cdn2.suno.ai/a.png"))
    }

    // MARK: - Navigation policy

    private func decide(_ text: String?, mainFrame: Bool? = true, link: Bool = false) -> SunoEmbedPolicy.Decision {
        SunoEmbedPolicy.navigation(to: text.flatMap { URL(string: $0) }, embed: embed,
                                   isMainFrame: mainFrame, isLinkActivation: link)
    }

    func testTheTopLevelStaysOnTheEmbed() {
        XCTAssertEqual(decide(embed.absoluteString), .allow)
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)#t=1"), .allow, "the same page with a fragment")
        XCTAssertEqual(decide("https://suno.com/embed/\(clip.uppercased())"), .allow)
        XCTAssertEqual(decide(embed.absoluteString, link: true), .allow)

        // The same rule as Android's AISongEmbed.navigation: exactly the embed, no query.
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)?autoplay=1"), .block)
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)?__cf_chl_tk=abc"), .block)
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)/"), .block)
        XCTAssertEqual(decide("HTTPS://SUNO.COM/embed/\(clip)"), .block)

        XCTAssertEqual(decide("https://suno.com/"), .block, "the SUNO logo")
        XCTAssertEqual(decide("https://suno.com/", link: true), .block)
        XCTAssertEqual(decide("https://suno.com/song/\(clip)", link: true), .block)
        XCTAssertEqual(decide("https://suno.com/embed/00000000-0000-4000-8000-00000000000a"), .block, "another song")
        XCTAssertEqual(decide("http://suno.com/embed/\(clip)"), .block)
        XCTAssertEqual(decide("https://www.suno.com/embed/\(clip)"), .block)
        XCTAssertEqual(decide("https://evil.example/embed/\(clip)"), .block)
        XCTAssertEqual(decide("https://suno.com:444/embed/\(clip)"), .block)
        XCTAssertEqual(decide("itms-apps://apps.apple.com/app/suno"), .block)
        XCTAssertEqual(decide("about:blank"), .block)
        XCTAssertEqual(decide(nil), .block)
    }

    func testFramesMayLoadButLinksInsideThemAreBlocked() {
        XCTAssertEqual(decide("https://challenges.example/frame", mainFrame: false), .allow)
        XCTAssertEqual(decide("about:blank", mainFrame: false), .allow)
        XCTAssertEqual(decide("about:srcdoc", mainFrame: false), .allow)
        XCTAssertEqual(decide("https://suno.com/", mainFrame: false, link: true), .block)
        XCTAssertEqual(decide("http://insecure.example/", mainFrame: false), .block)
        XCTAssertEqual(decide("data:text/html,hi", mainFrame: false), .block)
        XCTAssertEqual(decide("javascript:alert(1)", mainFrame: false), .block)
        XCTAssertEqual(decide("sms:123", mainFrame: false), .block)
    }

    func testANewWindowIsNeverOpened() {
        XCTAssertEqual(decide(embed.absoluteString, mainFrame: nil), .block)
        XCTAssertEqual(decide("https://suno.com/", mainFrame: nil, link: true), .block)
    }

    func testHTTPErrorsAreGoneOrRetried() {
        func failure(_ status: Int?, mainFrame: Bool = true) -> SunoEmbedPolicy.HTTPFailure? {
            SunoEmbedPolicy.httpFailure(statusCode: status, isMainFrame: mainFrame)
        }
        // The same table as Android's AISongEmbed.httpFailure.
        XCTAssertNil(failure(200))
        XCTAssertNil(failure(304))
        XCTAssertNil(failure(399))
        XCTAssertNil(failure(nil))
        XCTAssertNil(failure(404, mainFrame: false), "a frame's error is the page's business")
        for status in [400, 401, 403, 404, 410, 451, 499] {
            XCTAssertEqual(failure(status), .gone, "\(status): the clip is not there, no Try again")
        }
        for status in [408, 429, 500, 502, 503, 504, 599] {
            XCTAssertEqual(failure(status), .retry, "\(status)")
        }
    }

    func testLoadErrors() {
        func error(_ domain: String, _ code: Int) -> Error { NSError(domain: domain, code: code) }
        func phase(_ error: Error, initial: Bool) -> SunoEmbedPhase? {
            SunoEmbedPolicy.phase(after: error, isInitialLoad: initial)
        }
        for initial in [true, false] {
            XCTAssertEqual(phase(error(NSURLErrorDomain, NSURLErrorNotConnectedToInternet), initial: initial),
                           .failed(offline: true))
            XCTAssertEqual(phase(error(NSURLErrorDomain, NSURLErrorNetworkConnectionLost), initial: initial),
                           .failed(offline: true))
            XCTAssertEqual(phase(error(NSURLErrorDomain, NSURLErrorTimedOut), initial: initial), .failed(offline: false))
            XCTAssertEqual(phase(error(NSURLErrorDomain, NSURLErrorBadServerResponse), initial: initial),
                           .failed(offline: false))
            XCTAssertEqual(phase(error(WKErrorDomain, 1), initial: initial), .failed(offline: false))
        }
        // While the player first loads, a blocked redirect (102, e.g. a removed clip sent to
        // suno.com or a sign-in page) or a cancelled load fails the card, so Try again shows.
        XCTAssertEqual(phase(error("WebKitErrorDomain", 102), initial: true), .failed(offline: false))
        XCTAssertEqual(phase(error(WKErrorDomain, 102), initial: true), .failed(offline: false))
        XCTAssertEqual(phase(error(NSURLErrorDomain, NSURLErrorCancelled), initial: true), .failed(offline: false))
        // Once it has loaded, they are a link the policy blocked: nothing changes.
        XCTAssertNil(phase(error("WebKitErrorDomain", 102), initial: false), "a navigation the policy blocked")
        XCTAssertNil(phase(error(NSURLErrorDomain, NSURLErrorCancelled), initial: false))
    }

    // MARK: - Copy and the fake

    func testCopy() {
        XCTAssertEqual(AISongText.embedLabel(title: "HandStrudel AI song"), "Suno player for HandStrudel AI song")
        XCTAssertEqual(AISongText.playsFromSuno, "Plays from Suno")
        XCTAssertEqual(AISongText.embedGone, "This version isn't available on Suno anymore.")
    }

    @MainActor
    func testTheFakeNeverGivesAnEmbedVersionAFile() async throws {
        let fake = AISongFakeService(consentAccepted: true, library: true, jobs: [AISongFakeService.readyEmbedJob()])
        let job = try await fake.get(AISongFakeService.readyEmbedJob().id, accountID: UUID())
        XCTAssertEqual(job.versions.count, 2)
        for version in job.versions {
            XCTAssertTrue(version.playback.isEmbed)
            XCTAssertNotNil(version.playback.embedURL)
            XCTAssertNotNil(version.songURL)
            XCTAssertNil(version.url)
        }
        XCTAssertFalse(fake.calls.contains("download"))
    }
}
