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
        XCTAssertEqual(SunoLinks.embedURL("HTTPS://SUNO.COM/embed/\(clip)/"), embed)
        XCTAssertNil(SunoLinks.embedURL("https://suno.com/Embed/\(clip)"))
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
    }

    // MARK: - Navigation policy

    private func decide(_ text: String?, mainFrame: Bool? = true, link: Bool = false) -> SunoEmbedPolicy.Decision {
        SunoEmbedPolicy.navigation(to: text.flatMap { URL(string: $0) }, embed: embed,
                                   isMainFrame: mainFrame, isLinkActivation: link)
    }

    func testTheTopLevelStaysOnTheEmbed() {
        XCTAssertEqual(decide(embed.absoluteString), .allow)
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)/"), .allow)
        XCTAssertEqual(decide("https://suno.com/embed/\(clip)?__cf_chl_tk=abc"), .allow, "a bot check reloads the same page")
        XCTAssertEqual(decide(embed.absoluteString, link: true), .allow)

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

    func testResponsesAndErrors() {
        XCTAssertTrue(SunoEmbedPolicy.responseFails(statusCode: 404, isMainFrame: true))
        XCTAssertTrue(SunoEmbedPolicy.responseFails(statusCode: 503, isMainFrame: true))
        XCTAssertFalse(SunoEmbedPolicy.responseFails(statusCode: 200, isMainFrame: true))
        XCTAssertFalse(SunoEmbedPolicy.responseFails(statusCode: 404, isMainFrame: false))
        XCTAssertFalse(SunoEmbedPolicy.responseFails(statusCode: nil, isMainFrame: true))

        func error(_ domain: String, _ code: Int) -> Error { NSError(domain: domain, code: code) }
        XCTAssertEqual(SunoEmbedPolicy.phase(after: error(NSURLErrorDomain, NSURLErrorNotConnectedToInternet)),
                       .failed(offline: true))
        XCTAssertEqual(SunoEmbedPolicy.phase(after: error(NSURLErrorDomain, NSURLErrorNetworkConnectionLost)),
                       .failed(offline: true))
        XCTAssertEqual(SunoEmbedPolicy.phase(after: error(NSURLErrorDomain, NSURLErrorTimedOut)), .failed(offline: false))
        XCTAssertEqual(SunoEmbedPolicy.phase(after: error(NSURLErrorDomain, NSURLErrorBadServerResponse)),
                       .failed(offline: false))
        XCTAssertNil(SunoEmbedPolicy.phase(after: error(NSURLErrorDomain, NSURLErrorCancelled)))
        XCTAssertNil(SunoEmbedPolicy.phase(after: error("WebKitErrorDomain", 102)), "a navigation the policy blocked")
        XCTAssertEqual(SunoEmbedPolicy.phase(after: error(WKErrorDomain, 1)), .failed(offline: false))
    }

    // MARK: - Copy and the fake

    func testCopy() {
        XCTAssertEqual(AISongText.embedLabel(title: "HandStrudel AI song"), "Suno player for HandStrudel AI song")
        XCTAssertEqual(AISongText.playsFromSuno, "Plays from Suno")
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
