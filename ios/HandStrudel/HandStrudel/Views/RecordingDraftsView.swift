import AVKit
import Photos
import SwiftUI

struct RecordingDraft: Codable, Identifiable, Equatable {
    static let titleLimit = 60

    let id: UUID
    let createdAt: Date
    let instrument: String?
    let mode: String?
    var soundSetup: SoundSetup? = nil
    var backingCredit: BackingCredit? = nil
    /// Set when the take was recorded with "Reply with a take"; posting offers to answer that post.
    var replyTo: ReplyTarget? = nil
    var recordedAtHalfSpeed: Bool? = nil
    var trimStart: Double?
    var trimEnd: Double?
    var title: String? = nil
    var postSubmissions: [UUID: DraftPostSubmission]? = nil
    /// Notes played during the take, in seconds since capture started (before trim or speed changes).
    var capturedNotes: [NoteTrack.Note]? = nil
    /// The instrument file the take was played on (structure only; the sound is `soundSetup`).
    var playedInstrument: PostedInstrument? = nil
    /// Whether "Include microphone" was on for this take. nil for takes recorded before 1.0.2,
    /// which can't be turned into AI songs (docs/ai-songs.md 2.4).
    var includesMicrophone: Bool? = nil
    /// Whether a jam was running at any point while recording.
    var recordedInJam: Bool? = nil
    /// Set before capture when the take must be cropped into a portrait video afterwards (an iPad take,
    /// docs/ipad-native.md section 2.7); cleared once `take.mp4` holds the portrait video. Always nil on iPhone.
    var pendingReframe: PendingReframe? = nil
    /// The take is the whole recorded frame, because the capture matched neither the window nor the screen,
    /// or because reframing failed twice.
    var reframeFallback: Bool? = nil
    /// One line describing what was captured and how it was framed (`take-capture-readout`, DEBUG).
    var captureNote: String? = nil

    var displayTitle: String { title ?? instrument ?? "Performance" }
    var outputScale: Double { recordedAtHalfSpeed == true ? 0.5 : 1 }
    /// The notes as they line up with the clip that gets posted.
    var postedNoteTrack: NoteTrack? {
        capturedNotes.flatMap { NoteTrack.posted(from: $0, trimStart: trimStart, trimEnd: trimEnd, outputScale: outputScale) }
    }

    static func normalizedTitle(_ input: String) -> String? {
        let singleLine = input.split { character in
            character.isWhitespace || character.unicodeScalars.allSatisfy { $0.properties.generalCategory == .control }
        }.joined(separator: " ")
        let title = String(singleLine.prefix(titleLimit)).trimmingCharacters(in: .whitespaces)
        return title.isEmpty ? nil : title
    }

    /// The name "Save audio" offers in Files: the private name if there is one, otherwise the
    /// instrument and the recording time, e.g. `Piano take 2026-12-06 14.05.m4a`.
    var audioFileName: String { Self.audioFileName(title: title, instrument: instrument, createdAt: createdAt) }

    static func audioFileName(title: String?, instrument: String?, createdAt: Date,
                              timeZone: TimeZone = .current) -> String {
        if let name = safeFileStem(title) { return "\(name).m4a" }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute], from: createdAt)
        func padded(_ value: Int?, _ width: Int = 2) -> String {
            let digits = String(value ?? 0)
            return String(repeating: "0", count: max(0, width - digits.count)) + digits
        }
        let stamp = "\(padded(parts.year, 4))-\(padded(parts.month))-\(padded(parts.day)) \(padded(parts.hour)).\(padded(parts.minute))"
        let lead = safeFileStem(instrument) ?? "HandStrudel"
        return "\(lead) take \(stamp).m4a"
    }

    /// Drops what Files can't hold in a name (path separators, colons, control characters),
    /// leading dots and runs of spaces. nil when nothing usable is left.
    static func safeFileStem(_ input: String?) -> String? {
        guard let input else { return nil }
        let replaced = String(String.UnicodeScalarView(input.unicodeScalars.map { scalar -> Unicode.Scalar in
            let unsafe = scalar == "/" || scalar == ":" || scalar == "\\"
                || scalar.properties.generalCategory == .control || scalar.properties.isWhitespace
            return unsafe ? " " : scalar
        }))
        var stem = replaced.split(separator: " ").joined(separator: " ")
        while stem.hasPrefix(".") { stem.removeFirst() }
        stem = String(stem.prefix(titleLimit)).trimmingCharacters(in: .whitespaces)
        return stem.isEmpty ? nil : stem
    }
}

struct DraftTrimSelection: Equatable {
    enum Edge { case start, end }

    let duration: Double
    let start: Double
    let end: Double

    var minimumLength: Double { min(0.25, duration) }
    var isFullLength: Bool { start == 0 && end == duration }

    init?(duration: Double, start: Double? = nil, end: Double? = nil) {
        let first = start ?? 0
        let last = end ?? duration
        guard duration.isFinite, first.isFinite, last.isFinite,
              first >= 0, first < last, last <= duration else { return nil }
        self.duration = duration
        self.start = first
        self.end = last
    }

    func moving(_ edge: Edge, to capturedTime: Double) -> Self {
        guard capturedTime.isFinite else { return self }
        switch edge {
        case .start:
            return Self(duration: duration, start: min(max(0, end - minimumLength), max(0, capturedTime)), end: end) ?? self
        case .end:
            return Self(duration: duration, start: start, end: max(min(duration, start + minimumLength), min(duration, capturedTime))) ?? self
        }
    }

    var range: CMTimeRange {
        CMTimeRange(start: CMTime(seconds: start, preferredTimescale: 600),
                    end: CMTime(seconds: end, preferredTimescale: 600))
    }
}

@MainActor
final class RecordingDrafts: ObservableObject {
    static let recordingLimit = 60
    @Published private(set) var drafts: [RecordingDraft] = []
    @Published private(set) var loadError: String?
    /// Draft id to 0...1 while its take is being reframed (section 2.7, item 6).
    @Published private(set) var reframeProgress: [UUID: Double] = [:]
    private var reframeTasks: [UUID: Task<Void, Never>] = [:]
    private var foregroundObserver: NSObjectProtocol?
    #if DEBUG
    /// `--uitest-reframe=hold`: the reframe task waits until `releaseHeldReframes()`.
    @Published private(set) var reframeHeld = ProcessInfo.processInfo.arguments.contains("--uitest-reframe=hold")
    #endif
    private let directory: URL
    private let files = FileManager.default

    init(directory: URL = URL.applicationSupportDirectory.appending(path: "PerformanceDrafts", directoryHint: .isDirectory)) {
        self.directory = directory
        do {
            try prepareDirectory()
            drafts = try files.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil, options: .skipsHiddenFiles)
                .compactMap { folder in
                    guard let id = UUID(uuidString: folder.lastPathComponent),
                          files.fileExists(atPath: videoURL(for: id).path) else { return nil }
                    if let data = try? Data(contentsOf: metadataURL(for: id)),
                       let draft = try? JSONDecoder().decode(RecordingDraft.self, from: data), draft.id == id {
                        return draft
                    }
                    let date = (try? files.attributesOfItem(atPath: videoURL(for: id).path)[.creationDate] as? Date) ?? Date()
                    return RecordingDraft(id: id, createdAt: date, instrument: nil, mode: nil)
                }
                .sorted { $0.createdAt > $1.createdAt }
        } catch {
            loadError = error.localizedDescription
        }
        // A reframe cut short (the app was killed or ran out of background time) starts again from the
        // untouched original when the app comes back.
        foregroundObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.resumeReframes() }
        }
    }

    private func prepareDirectory() throws {
        try files.createDirectory(at: directory, withIntermediateDirectories: true)
        var localDirectory = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try localDirectory.setResourceValues(values)
    }

    // Create metadata before capture, so a completed file is discoverable after an app restart.
    func begin(instrument: String?, mode: String?, soundSetup: SoundSetup? = nil,
               backingCredit: BackingCredit? = nil, replyTo: ReplyTarget? = nil,
               halfSpeed: Bool = false,
               playedInstrument: PostedInstrument? = nil,
               pendingReframe: PendingReframe? = nil) throws -> RecordingDraft {
        try prepareDirectory()
        var draft = RecordingDraft(id: UUID(), createdAt: Date(), instrument: instrument, mode: mode,
                                   soundSetup: soundSetup, backingCredit: backingCredit, replyTo: replyTo,
                                   recordedAtHalfSpeed: halfSpeed ? true : nil)
        draft.playedInstrument = playedInstrument
        draft.pendingReframe = pendingReframe
        try files.createDirectory(at: folder(for: draft.id), withIntermediateDirectories: false)
        do {
            try writeMetadata(draft)
        } catch {
            discardUnfinished(draft)
            throw error
        }
        return draft
    }

    func complete(_ draft: RecordingDraft) throws {
        let url = videoURL(for: draft.id)
        let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        guard size > 0 else { throw DraftError.unreadable }
        // Notes and the capture context are only final once capture ends; keep them with the take.
        if draft.capturedNotes != nil || draft.includesMicrophone != nil || draft.recordedInJam != nil {
            try writeMetadata(draft)
        }
        if !drafts.contains(where: { $0.id == draft.id }) { drafts.insert(draft, at: 0) }
    }

    /// Writes the capture context (microphone, jam) of a take that is still being recorded, so it
    /// survives an app restart. The take isn't in the list yet, so only its file changes.
    func recordCaptureContext(_ draft: RecordingDraft) throws {
        try writeMetadata(draft)
    }

    @discardableResult
    func saveTrim(_ draft: RecordingDraft) throws -> RecordingDraft {
        try updateDraft(draft.id) {
            $0.trimStart = draft.trimStart
            $0.trimEnd = draft.trimEnd
        }
    }

    func rename(_ id: UUID, to title: String) throws -> RecordingDraft {
        try updateDraft(id) { $0.title = RecordingDraft.normalizedTitle(title) }
    }

    func postSubmission(for draftID: UUID, accountID: UUID) -> DraftPostSubmission? {
        drafts.first { $0.id == draftID }?.postSubmissions?[accountID]
    }

    @discardableResult
    func replacePostSubmission(_ previous: DraftPostSubmission?, with next: DraftPostSubmission?,
                               draftID: UUID, accountID: UUID) throws -> Bool {
        guard postSubmission(for: draftID, accountID: accountID) == previous else { return false }
        try updateDraft(draftID) {
            var submissions = $0.postSubmissions ?? [:]
            submissions[accountID] = next
            $0.postSubmissions = submissions.isEmpty ? nil : submissions
        }
        return true
    }

    private func updateDraft(_ id: UUID, _ update: (inout RecordingDraft) -> Void) throws -> RecordingDraft {
        guard let index = drafts.firstIndex(where: { $0.id == id }) else { throw DraftError.missingDraft }
        var updated = drafts[index]
        update(&updated)
        try writeMetadata(updated)
        drafts[index] = updated
        return updated
    }

    func delete(_ draft: RecordingDraft) throws {
        reframeTasks[draft.id]?.cancel()
        reframeTasks[draft.id] = nil
        reframeProgress[draft.id] = nil
        try files.removeItem(at: folder(for: draft.id))
        drafts.removeAll { $0.id == draft.id }
    }

    // MARK: Reframing (docs/ipad-native.md, section 2.7, item 6)

    /// True while the draft's take still has to become a portrait video. Post, share and trim wait for it.
    func isFinishing(_ id: UUID) -> Bool {
        drafts.first { $0.id == id }?.pendingReframe != nil
    }

    /// Starts the reframe of a draft that needs one, unless it is already running. Called when a take is
    /// complete, when the review or the drafts list appears and when the app becomes active.
    func reframeIfNeeded(_ id: UUID) {
        guard reframeTasks[id] == nil, let pending = drafts.first(where: { $0.id == id })?.pendingReframe else { return }
        reframeProgress[id] = 0
        let background = UIApplication.shared.beginBackgroundTask(withName: "Finishing take") { [weak self] in
            Task { @MainActor in self?.reframeTasks[id]?.cancel() }
        }
        reframeTasks[id] = Task { [weak self] in
            await self?.reframe(id, pending: pending)
            self?.reframeTasks[id] = nil
            if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
        }
    }

    func resumeReframes() {
        for draft in drafts where draft.pendingReframe != nil { reframeIfNeeded(draft.id) }
    }

    #if DEBUG
    func releaseHeldReframes() { reframeHeld = false }
    #endif

    private func reframe(_ id: UUID, pending: PendingReframe) async {
        let source = videoURL(for: id)
        let temporary = folder(for: id).appending(path: "take-reframed.mp4")
        try? files.removeItem(at: temporary)
        do {
            #if DEBUG
            while reframeHeld {
                try await Task.sleep(nanoseconds: 200_000_000)
            }
            #endif
            let asset = AVURLAsset(url: source)
            guard let track = try await asset.loadTracks(withMediaType: .video).first else { throw DraftError.unreadable }
            let natural = try await track.load(.naturalSize)
            let transform = try await track.load(.preferredTransform)
            let shown = natural.applying(transform)
            let videoSize = CGSize(width: abs(shown.width), height: abs(shown.height))
            let capture = TakeFramer.capture(pending, videoSize: videoSize)
            let crop: CGRect
            let plan: TakeFramer.Plan
            let match: String
            switch capture {
            case .window(let rect):
                crop = rect; match = "window"
                plan = TakeFramer.plan(region: pending.region, window: pending.windowSize)
            case .screen(let rect):
                crop = rect; match = "screen"
                plan = TakeFramer.plan(region: pending.region, window: pending.windowSize)
            case .unknown:
                crop = CGRect(origin: .zero, size: videoSize); match = "unknown"
                plan = TakeFramer.fallbackPlan(videoSize: videoSize)
            }
            var finalSize = videoSize
            if plan != .none {
                try await TakeFramer.reframe(source: source, crop: crop, plan: plan, to: temporary) { [weak self] value in
                    Task { @MainActor in
                        guard let self, self.reframeProgress[id] != nil else { return }
                        self.reframeProgress[id] = value
                    }
                }
                try Task.checkCancellation()
                _ = try files.replaceItemAt(source, withItemAt: temporary)
                switch plan {
                case .crop(let size), .letterbox(let size, _): finalSize = size
                case .none: break
                }
            }
            let fallback = capture == .unknown
            let note = Self.captureNote(videoSize: videoSize, pending: pending, match: match, fallback: fallback, output: finalSize)
            _ = try? updateDraft(id) {
                $0.pendingReframe = nil
                $0.reframeFallback = fallback ? true : nil
                $0.captureNote = note
            }
        } catch {
            try? files.removeItem(at: temporary)
            // Cancelled (deleted, or out of background time): the original is untouched and the next
            // `reframeIfNeeded` starts again.
            if !Task.isCancelled {
                _ = try? updateDraft(id) {
                    guard var next = $0.pendingReframe else { return }
                    next.attempts += 1
                    if next.attempts >= 2 {
                        // The draft becomes an ordinary draft holding the raw capture; it never stays locked.
                        $0.pendingReframe = nil
                        $0.reframeFallback = true
                        $0.captureNote = Self.captureNote(videoSize: nil, pending: next, match: "failed", fallback: true,
                                                          output: nil)
                    } else {
                        $0.pendingReframe = next
                    }
                }
            }
        }
        reframeProgress[id] = nil
    }

    /// `capture=<w>x<h>px;window=<w>x<h>pt;screen=<w>x<h>pt;scale=<s>;match=<window|screen|unknown>;fallback=<0|1>;final=<w>x<h>`
    nonisolated static func captureNote(videoSize: CGSize?, pending: PendingReframe, match: String, fallback: Bool,
                            output: CGSize?) -> String {
        func size(_ size: CGSize?) -> String {
            guard let size else { return "-" }
            return "\(Int(size.width.rounded()))x\(Int(size.height.rounded()))"
        }
        return "capture=\(size(videoSize))px;window=\(size(pending.windowSize))pt;screen=\(size(pending.screenSize))pt;"
            + "scale=\(String(format: "%g", Double(pending.displayScale)));match=\(match);fallback=\(fallback ? 1 : 0);"
            + "final=\(size(output))"
    }

    func discardUnfinished(_ draft: RecordingDraft) {
        try? files.removeItem(at: folder(for: draft.id))
    }

    func videoURL(for id: UUID) -> URL {
        folder(for: id).appending(path: "take.mp4")
    }

    private func folder(for id: UUID) -> URL {
        directory.appending(path: id.uuidString, directoryHint: .isDirectory)
    }

    private func metadataURL(for id: UUID) -> URL {
        folder(for: id).appending(path: "draft.json")
    }

    private func writeMetadata(_ draft: RecordingDraft) throws {
        try JSONEncoder().encode(draft).write(to: metadataURL(for: draft.id), options: .atomic)
    }

    /// `fileName` names the copy (for the Files exporter); without it the copy gets a unique name.
    func makeExport(for draft: RecordingDraft, audioOnly: Bool = false,
                    fileName: String? = nil) async throws -> RecordingDraftExport {
        let source = videoURL(for: draft.id)
        let asset = AVURLAsset(url: source)
        let duration = try await asset.load(.duration).seconds
        guard let trim = DraftTrimSelection(duration: duration, start: draft.trimStart, end: draft.trimEnd)
        else { throw DraftError.invalidTrim }
        if audioOnly, try await asset.loadTracks(withMediaType: .audio).isEmpty {
            throw DraftError.noAudio
        }
        return try await RecordingDraftExport.prepare(audioOnly: audioOnly, fileName: fileName) { output in
            if !audioOnly, draft.outputScale == 1, trim.isFullLength {
                try files.copyItem(at: source, to: output)
                return
            }
            let range = trim.range
            guard range.duration > .zero else { throw DraftError.invalidTrim }
            let exportAsset: AVAsset
            if draft.outputScale < 1 {
                exportAsset = try await Self.scaledAsset(asset, range: range, scale: draft.outputScale)
            } else {
                exportAsset = asset
            }
            let preset = audioOnly ? AVAssetExportPresetAppleM4A : AVAssetExportPresetHighestQuality
            guard let exporter = AVAssetExportSession(asset: exportAsset, presetName: preset) else { throw DraftError.unreadable }
            exporter.outputURL = output
            exporter.outputFileType = audioOnly ? .m4a : .mp4
            if draft.outputScale == 1 { exporter.timeRange = range }
            else { exporter.audioTimePitchAlgorithm = .spectral }
            try Task.checkCancellation()
            await exporter.export()
            guard exporter.status == .completed else { throw exporter.error ?? DraftError.unreadable }
        }
    }

    static func scaledAsset(_ asset: AVAsset, range: CMTimeRange, scale: Double) async throws -> AVComposition {
        let composition = AVMutableComposition()
        for type in [AVMediaType.video, .audio] {
            for track in try await asset.loadTracks(withMediaType: type) {
                let available = try await track.load(.timeRange)
                let selection = available.intersection(range)
                guard selection.isValid, !selection.isEmpty else { continue }
                guard let output = composition.addMutableTrack(withMediaType: type, preferredTrackID: kCMPersistentTrackID_Invalid)
                else { throw DraftError.unreadable }
                try output.insertTimeRange(selection, of: track, at: selection.start - range.start)
                if type == .video { output.preferredTransform = try await track.load(.preferredTransform) }
            }
        }
        guard composition.duration > .zero else { throw DraftError.unreadable }
        let outputRange = CMTimeRange(start: .zero, duration: composition.duration)
        composition.scaleTimeRange(outputRange,
                                   toDuration: CMTimeMultiplyByFloat64(composition.duration, multiplier: scale))
        return composition
    }
}

// Owns only a temporary copy, never the draft's source file.
final class RecordingDraftExport: Identifiable {
    let url: URL
    /// A named copy lives alone in its own folder, which goes with it.
    private let folder: URL?
    var id: URL { url }

    private init(url: URL, folder: URL? = nil) {
        self.url = url
        self.folder = folder
    }

    @MainActor
    static func prepare(in directory: URL = FileManager.default.temporaryDirectory, audioOnly: Bool,
                        fileName: String? = nil,
                        write: @MainActor (URL) async throws -> Void) async throws -> RecordingDraftExport {
        try Task.checkCancellation()
        let suffix = audioOnly ? "m4a" : "mp4"
        let export: RecordingDraftExport
        if let fileName, !fileName.isEmpty, !fileName.contains("/") {
            let folder = directory.appending(path: "HandStrudel-\(UUID())", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            export = RecordingDraftExport(url: folder.appending(path: fileName), folder: folder)
        } else {
            export = RecordingDraftExport(url: directory.appending(path: "HandStrudel-\(UUID()).\(suffix)"))
        }
        try await write(export.url)
        // A writer may finish even after the editor goes away.
        try Task.checkCancellation()
        return export
    }

    func remove() { try? FileManager.default.removeItem(at: folder ?? url) }

    deinit { remove() }
}

private enum DraftError: LocalizedError {
    case unreadable, invalidTrim, photosDenied, noAudio, missingDraft

    var errorDescription: String? {
        switch self {
        case .unreadable: return "This video could not be read or exported."
        case .invalidTrim: return "This trim no longer fits the video. Reset it or choose a new range before exporting."
        case .noAudio: return "This take doesn't have an audio track to export."
        case .photosDenied: return "Allow HandStrudel to add photos in Settings, or use Share to save the video to Files."
        case .missingDraft: return "This draft is no longer in Private drafts."
        }
    }
}

struct RecordingDraftsView: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var store: RecordingDrafts
    @ObservedObject var auth: AuthManager
    let openedDraft: RecordingDraft?
    let onRetake: (() -> Void)?
    var onSuccessfulTake: (UUID) -> Void = { _ in }
    let onViewPost: (UUID) -> Void
    let onReturnToMusic: () -> Void
    let onPostUpdate: (DraftPostUpdate) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if let openedDraft {
                    editor(openedDraft)
                } else if store.drafts.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "film.stack").font(.largeTitle).foregroundStyle(palette.accent)
                        Text(store.loadError == nil ? "No drafts yet" : "Drafts couldn’t load").font(.headline)
                        Text(store.loadError ?? "Your recordings stay here until you delete them.")
                            .foregroundStyle(.secondary)
                    }
                    .multilineTextAlignment(.center)
                    .padding()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    List(store.drafts) { draft in
                        NavigationLink {
                            editor(draft)
                        } label: {
                            VStack(alignment: .leading, spacing: 5) {
                                Text(draft.displayTitle).font(.headline).lineLimit(2)
                                if draft.title != nil, let instrument = draft.instrument {
                                    Text(instrument).font(.subheadline).foregroundStyle(.secondary)
                                }
                                Text(draft.createdAt.formatted(date: .abbreviated, time: .shortened))
                                    .font(.subheadline).foregroundStyle(.secondary)
                                if store.isFinishing(draft.id) {
                                    Label("Finishing", systemImage: "hourglass")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(palette.accent)
                                }
                            }
                        }
                        .accessibilityIdentifier("private-draft-row")
                    }
                    .scrollContentBackground(.hidden)
                    .onAppear { store.resumeReframes() }
                }
            }
            .navigationTitle(openedDraft == nil ? "Private drafts" : "Review take")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .background(palette.background)
        }
        .tint(palette.accent)
    }

    private func editor(_ draft: RecordingDraft) -> some View {
        RecordingDraftEditor(store: store, auth: auth, draft: draft, onRetake: onRetake,
                             onSuccessfulTake: onSuccessfulTake, onViewPost: onViewPost,
                             onReturnToMusic: onReturnToMusic, onPostUpdate: onPostUpdate)
    }
}

private struct RecordingDraftEditor: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var store: RecordingDrafts
    @ObservedObject var auth: AuthManager
    @State var draft: RecordingDraft
    let onRetake: (() -> Void)?
    let onSuccessfulTake: (UUID) -> Void
    let onViewPost: (UUID) -> Void
    let onReturnToMusic: () -> Void
    let onPostUpdate: (DraftPostUpdate) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var player: AVPlayer?
    @State private var duration = 0.0
    @State private var frames: [Int: CGImage] = [:]
    @State private var pendingTrim: DraftTrimSelection?
    @State private var scrubPosition: Double?
    @State private var previewVersion = 0
    @State private var fineTrimExpanded = false
    @State private var exportTask: Task<Void, Never>?
    @State private var message: String?
    @State private var showNameEditor = false
    @State private var confirmDelete = false
    @State private var sharing: RecordingDraftExport?
    @State private var savingAudio: RecordingDraftExport?
    @State private var exportingAudio = false
    @State private var saveAudioError: String?
    @State private var posting: RecordingDraftExport?
    @State private var challenging: URL?
    /// Regular width: share and challenge popovers pointing at their controls (section 4.4).
    @State private var shareRequest: ShareRequest?
    @State private var sharedCopy: RecordingDraftExport?
    @State private var challengeRequest: ShareRequest?
    /// Width over height of the take as it plays, once loaded.
    @State private var clipAspect: CGFloat?
    @Environment(\.layoutContext) private var layout
    @State private var pendingPost: RecordingDraftExport?
    @State private var returnAfterPosting = false
    @State private var signIn = false
    @StateObject private var postStatus = VideoUploader()
    private var busy: Bool { exportTask != nil }

    private var postSubmission: DraftPostSubmission? {
        auth.userId.flatMap { store.postSubmission(for: draft.id, accountID: $0) }
    }

    private var savedTrim: DraftTrimSelection? {
        DraftTrimSelection(duration: duration, start: draft.trimStart, end: draft.trimEnd)
    }

    /// The take is still being reframed into a portrait video (iPad, section 2.7): it cannot be posted,
    /// shared or trimmed yet. Rename and Delete still work.
    private var finishing: Bool { store.isFinishing(draft.id) }

    private var canExport: Bool { savedTrim != nil && pendingTrim == nil && !finishing }

    var body: some View {
        editorLayout
        .background(palette.background)
        // AI songs: the editor opening is a status refresh trigger (docs/ai-songs.md 2.2).
        .onAppear { AISongCenter.shared.editorOpened() }
        .task(id: auth.userId) { await refreshPostStatus(waitForResult: false) }
        .onAppear { store.reframeIfNeeded(draft.id) }
        // Loads the take, and loads it again once a reframe has replaced the file.
        .task(id: finishing) {
            guard !finishing else { return }
            let url = store.videoURL(for: draft.id)
            frames = [:]
            do {
                let asset = AVURLAsset(url: url)
                let mediaDuration = try await asset.load(.duration)
                let seconds = mediaDuration.seconds
                guard seconds.isFinite, seconds > 0 else { throw DraftError.unreadable }
                let item: AVPlayerItem
                if draft.outputScale < 1 {
                    let composition = try await RecordingDrafts.scaledAsset(
                        asset, range: CMTimeRange(start: .zero, duration: mediaDuration), scale: draft.outputScale)
                    item = AVPlayerItem(asset: composition)
                    item.audioTimePitchAlgorithm = .spectral
                } else {
                    item = AVPlayerItem(asset: asset)
                }
                if let track = try? await asset.loadTracks(withMediaType: .video).first,
                   let shape = try? await track.load(.naturalSize, .preferredTransform) {
                    let upright = shape.0.applying(shape.1)
                    if abs(upright.height) > 0 { clipAspect = abs(upright.width) / abs(upright.height) }
                }
                guard !Task.isCancelled else { return }
                player = AVPlayer(playerItem: item)
                duration = seconds
                if let savedTrim { seek(to: savedTrim.start) }
                else { message = DraftError.invalidTrim.localizedDescription; seek(to: 0) }
                await loadFilmstrip(for: asset, duration: seconds)
            } catch { message = error.localizedDescription }
        }
        .onDisappear {
            previewVersion += 1
            player?.currentItem?.cancelPendingSeeks()
            player?.pause()
            exportTask?.cancel()
        }
        .interactiveDismissDisabled(busy)
        .sheet(isPresented: $showNameEditor) {
            PrivateDraftNameEditor(name: draft.title ?? "") { name in
                draft = try store.rename(draft.id, to: name)
            }
        }
        .sheet(item: $sharing) { copy in
            ShareSheet(activityItems: [copy.url])
                .onDisappear(perform: copy.remove)
        }
        // The system "Export to Files" picker; a sheet (form sheet on iPad), so no popover anchor.
        .sheet(item: $savingAudio) { copy in
            AISongExporter(url: copy.url) { saved in finishSavingAudio(copy, saved: saved) }
                .ignoresSafeArea()
                .onDisappear(perform: copy.remove)
        }
        .alert("Couldn't save audio", isPresented: Binding(
            get: { saveAudioError != nil },
            set: { if !$0 { saveAudioError = nil } }
        )) {
            Button("OK", role: .cancel) { saveAudioError = nil }
        } message: {
            Text(saveAudioError ?? "")
        }
        .sheet(item: $challenging) { link in
            ShareSheet(activityItems: [Self.challengeText, link])
        }
        .onChange(of: shareRequest?.id) { id in
            // Regular width: the share popover closed, so the exported copy is no longer needed.
            if id == nil, let copy = sharedCopy {
                copy.remove()
                sharedCopy = nil
            }
        }
        .sheet(item: $posting, onDismiss: {
            if returnAfterPosting {
                returnAfterPosting = false
                onReturnToMusic()
            }
        }) { copy in
            PostComposerView(clip: copy.url, draftID: draft.id, drafts: store,
                             instrument: draft.instrument, mode: draft.mode, soundSetup: draft.soundSetup,
                             backingCredit: draft.backingCredit, replyTo: draft.replyTo, auth: auth, onSubmissionAccepted: {
                returnAfterPosting = true
            }, onPostUpdate: { update in
                if case .posted = update { onSuccessfulTake(draft.id) }
                onPostUpdate(update)
            })
            .onDisappear(perform: copy.remove)
        }
        .sheet(isPresented: $signIn, onDismiss: {
            guard let copy = pendingPost else { return }
            pendingPost = nil
            if auth.isSignedIn && !auth.needsProfileSetup { posting = copy }
        }) { SignInView(auth: auth) }
    }

    private static let challengeText = "I challenge you to answer this with your own take on HandStrudel"

    /// Compact: today's single column with the 330 pt player. Regular width (section 3.2): in a sheet at least
    /// 700 pt wide, the player on the left at the clip's own shape and everything else on the right; narrower,
    /// one column with a taller player.
    @ViewBuilder private var editorLayout: some View {
        if layout.isRegular {
            GeometryReader { proxy in
                ScrollView {
                    regularColumns(proxy.size)
                        .disabled(busy)
                }
            }
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 17) {
                    titleBlock
                    takePlayer(width: nil, height: 330)
                    takeNotes
                    takeActions
                }
                .padding(20)
                .disabled(busy)
            }
        }
    }

    @ViewBuilder private func regularColumns(_ size: CGSize) -> some View {
        if size.width >= 700 {
            let aspect = max(0.3, min(2.5, clipAspect ?? Self.phoneTakeAspect))
            let available = max(240, size.height - 40)
            let columnWidth = min(360, available * 0.46)
            let playerHeight = min(available, columnWidth / aspect)
            HStack(alignment: .top, spacing: 24) {
                VStack(alignment: .leading, spacing: 17) {
                    takePlayer(width: min(columnWidth, playerHeight * aspect), height: playerHeight)
                    takeNotes
                }
                .frame(width: columnWidth)
                VStack(alignment: .leading, spacing: 17) {
                    titleBlock
                    takeActions
                }
                .frame(maxWidth: 420, alignment: .leading)
            }
            .padding(20)
            .frame(maxWidth: .infinity)
        } else {
            VStack(alignment: .leading, spacing: 17) {
                titleBlock
                takePlayer(width: nil, height: min(480, max(330, size.height * 0.5)))
                takeNotes
                takeActions
            }
            .padding(20)
        }
    }

    /// A phone take, 720 x 1560, until the clip's own size is known.
    private static let phoneTakeAspect: CGFloat = 720.0 / 1560.0

    private var titleBlock: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(draft.displayTitle)
                .font(.title2.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
            Button {
                player?.pause()
                showNameEditor = true
            } label: {
                Label(draft.title == nil ? "Name private draft" : "Rename private draft", systemImage: "pencil")
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityIdentifier("rename-private-draft")
            .disabled(busy)
        }
    }

    private func takePlayer(width: CGFloat?, height: CGFloat) -> some View {
        VideoPlayer(player: finishing ? nil : player)
            .frame(width: width, height: height)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .overlay {
                if finishing {
                    VStack(spacing: 10) {
                        Text("Finishing take").font(.headline)
                        ProgressView(value: store.reframeProgress[draft.id] ?? 0)
                            .frame(maxWidth: 220)
                    }
                    .padding(18)
                    .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 14))
                    .foregroundStyle(.white)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("finishing-take")
                }
            }
    }

    @ViewBuilder private var takeNotes: some View {
        #if DEBUG
        if let note = store.drafts.first(where: { $0.id == draft.id })?.captureNote {
            Text(note)
                .font(.caption2.monospaced())
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("take-capture-readout")
        }
        if finishing, store.reframeHeld {
            Button("Release reframe") { store.releaseHeldReframes() }
                .font(.caption2)
                .accessibilityIdentifier("uitest-release-reframe")
        }
        #endif
    }

    @ViewBuilder private var takeActions: some View {
        if draft.recordedAtHalfSpeed == true {
            Label("Recorded at half tempo. Preview and exports play at normal tempo.", systemImage: "tortoise")
                .font(.footnote).foregroundStyle(.secondary)
        }
        if let message {
            Text(message).font(.footnote).foregroundStyle(.secondary)
                .accessibilityIdentifier("draft-message")
        }
        if busy {
            ProgressView(exportingAudio ? "Preparing audio" : "Preparing video")
                .accessibilityIdentifier("draft-export-progress")
        }
        if SocialConfig.isConfigured {
            postAction
                .buttonStyle(StudioActionStyle())
        }
        AISongDraftButton(draft: draft, savedTrim: canExport ? savedTrim : nil, busy: busy,
                          onWillPresent: { player?.pause() })
        // One row when it fits; stacked at large Dynamic Type sizes or narrow widths.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) {
                saveToPhotosButton
                saveAudioButton
                shareMenu
                Spacer(minLength: 0)
                retakeButton
            }
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    saveToPhotosButton
                    saveAudioButton
                }
                HStack(spacing: 12) {
                    shareMenu
                    Spacer(minLength: 0)
                    retakeButton
                }
            }
            VStack(alignment: .leading, spacing: 12) {
                saveToPhotosButton
                saveAudioButton
                shareMenu
                retakeButton
            }
        }
        // Once, on the whole row: ViewThatFits holds several copies of the Share menu. Regular: the share
        // popover points at the row. Compact never sets `shareRequest` (today's sheet via `sharing`).
        .sharePresenter($shareRequest)
        if let trim = pendingTrim ?? savedTrim ?? DraftTrimSelection(duration: duration) {
            trimControls(trim).disabled(finishing)
        }
        // The dialog sits on the button, so on iPad its popover points at it; iPhone shows the same action sheet.
        Button("Delete draft", role: .destructive) { confirmDelete = true }
            .padding(.top, 6)
            .confirmationDialog("Delete this private draft?", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Delete draft", role: .destructive) {
                    do { try store.delete(draft); dismiss() }
                    catch { message = error.localizedDescription }
                }
            } message: {
                Text("Copies you’ve already saved or shared will stay where you put them.")
            }
    }

    /// Compact: today's share sheet. Regular: a popover pointing at the Share menu.
    private func share(_ copy: RecordingDraftExport) {
        if layout.isRegular {
            sharedCopy?.remove()
            sharedCopy = copy
            shareRequest = ShareRequest(items: [copy.url])
        } else {
            sharing = copy
        }
    }

    private func challenge(_ link: URL) {
        if layout.isRegular {
            challengeRequest = ShareRequest(items: [Self.challengeText, link])
        } else {
            challenging = link
        }
    }

    @ViewBuilder private var postAction: some View {
        switch postSubmission {
        case .pending:
            Button(postStatus.isBusy ? "Checking post…" : "Check post status") {
                Task { await refreshPostStatus(waitForResult: true) }
            }
            .disabled(postStatus.isBusy)
        case .published(let id):
            Button("View post", systemImage: "play.rectangle") { onViewPost(id) }
            Button("Challenge a friend", systemImage: "flag.checkered") { challenge(ChallengeLink.url(for: id)) }
                .accessibilityIdentifier("draft-challenge-friend")
                .sharePresenter($challengeRequest)
        case nil:
            Button("Post to HandStrudel", systemImage: "arrow.up.circle") {
                export { copy in
                    if auth.isSignedIn && !auth.needsProfileSetup { posting = copy }
                    else { pendingPost = copy; signIn = true }
                }
            }
            .disabled(!canExport)
            .opacity(canExport ? 1 : 0.55)
        }
    }

    private func refreshPostStatus(waitForResult: Bool) async {
        guard let accountID = auth.userId, postSubmission?.isPending == true, !postStatus.isBusy else { return }
        let posted = await postStatus.resume(draftID: draft.id, accountID: accountID, store: store, waitForResult: waitForResult)
        guard !Task.isCancelled, auth.userId == accountID else { return }
        if posted {
            message = "Posted. The original is still in Private drafts."
            onSuccessfulTake(draft.id)
        } else {
            switch postStatus.phase {
            case .failed(let detail): message = detail
            case .pending(let detail) where postSubmission?.isPending == true: message = detail
            default: break
            }
        }
    }

    private func trimControls(_ trim: DraftTrimSelection) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Trim").font(.headline)
                Spacer()
                Button("Reset") {
                    if let full = DraftTrimSelection(duration: duration) { editTrim(full, seekTo: 0, commit: true) }
                }
                .disabled(trim.isFullLength && savedTrim != nil)
                .accessibilityIdentifier("draft-trim-reset")
            }
            Text("Drag the handles to trim. Tap a frame to preview it.")
                .font(.caption).foregroundStyle(palette.muted)
            DraftTrimFilmstrip(trim: trim, frames: frames, scrubPosition: scrubPosition, outputScale: draft.outputScale,
                               onScrub: { if !busy { seek(to: $0) } }, onEdit: editTrim)
            HStack(alignment: .firstTextBaseline) {
                Text("\(timeLabel(trim.start)) to \(timeLabel(trim.end))")
                    .foregroundStyle(palette.muted)
                    .accessibilityIdentifier("draft-trim-range")
                Spacer()
                Text("\(timeLabel(trim.end - trim.start)) selected")
                    .fontWeight(.semibold)
            }
            .font(.caption.monospacedDigit())
            Button("Play selection", systemImage: "play.fill") { playSelection(trim) }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("draft-play-selection")
            DisclosureGroup("Fine trim", isExpanded: $fineTrimExpanded) {
                VStack(spacing: 5) {
                    trimNudges(trim, edge: .start)
                    trimNudges(trim, edge: .end)
                }
                .padding(.top, 6)
            }
            .font(.subheadline)
            .accessibilityIdentifier("draft-fine-trim")
        }
    }

    private func trimNudges(_ trim: DraftTrimSelection, edge: DraftTrimSelection.Edge) -> some View {
        let name = edge == .start ? "Start" : "End"
        let position = edge == .start ? trim.start : trim.end
        let step = 0.1 / draft.outputScale
        return HStack {
            Text(name).font(.subheadline.weight(.semibold))
            Spacer()
            ForEach([-1, 1], id: \.self) { direction in
                let next = trim.moving(edge, to: position + Double(direction) * step)
                Button {
                    editTrim(next, seekTo: edge == .start ? next.start : next.end, commit: true)
                } label: {
                    Image(systemName: direction < 0 ? "minus" : "plus").frame(minWidth: 28, minHeight: 32)
                }
                .buttonStyle(.bordered)
                .disabled(next == trim)
                .accessibilityLabel("\(name) 0.1 seconds \(direction < 0 ? "earlier" : "later")")
            }
        }
    }

    private func editTrim(_ trim: DraftTrimSelection, seekTo time: Double, commit: Bool) {
        guard !busy else { return }
        seek(to: time)
        if !commit { pendingTrim = trim; return }
        pendingTrim = nil
        var updated = draft
        updated.trimStart = trim.isFullLength ? nil : trim.start
        updated.trimEnd = trim.isFullLength ? nil : trim.end
        if updated == draft { return }
        do {
            draft = try store.saveTrim(updated)
            message = nil
        }
        catch { message = error.localizedDescription }
    }

    private func loadFilmstrip(for asset: AVAsset, duration: Double) async {
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 152, height: 152)
        generator.requestedTimeToleranceBefore = CMTime(seconds: 0.1, preferredTimescale: 600)
        generator.requestedTimeToleranceAfter = generator.requestedTimeToleranceBefore
        let count = DraftTrimFilmstrip.frameCount
        let times = (0..<count).map { CMTime(seconds: duration * (Double($0) + 0.5) / Double(count), preferredTimescale: 600) }
        for await result in generator.images(for: times) {
            guard !Task.isCancelled else { generator.cancelAllCGImageGeneration(); return }
            if case .success(let time, let image, _) = result, let index = times.firstIndex(of: time) {
                frames[index] = image
            }
        }
    }

    private func timeLabel(_ captured: Double) -> String {
        "\((captured * draft.outputScale).formatted(.number.precision(.fractionLength(2)))) s"
    }

    private func playSelection(_ trim: DraftTrimSelection) {
        guard let player else { return }
        seek(to: trim.start)
        let version = previewVersion
        player.currentItem?.forwardPlaybackEndTime = playbackTime(trim.end)
        player.seek(to: playbackTime(trim.start), toleranceBefore: .zero, toleranceAfter: .zero) { finished in
            if finished {
                Task { @MainActor in
                    guard version == previewVersion else { return }
                    player.play()
                }
            }
        }
    }

    private func playbackTime(_ captured: Double) -> CMTime {
        CMTime(seconds: captured * draft.outputScale, preferredTimescale: 600)
    }

    private func seek(to time: Double) {
        previewVersion += 1
        scrubPosition = time
        player?.pause()
        player?.currentItem?.cancelPendingSeeks()
        player?.currentItem?.forwardPlaybackEndTime = .invalid
        player?.seek(to: playbackTime(time), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private var saveToPhotosButton: some View {
        Button("Save to Photos", systemImage: "photo.badge.plus") { export(saveToPhotos) }
            .buttonStyle(.bordered)
            .disabled(!canExport)
    }

    /// Photos can't hold an audio-only file, so the M4A goes to Files (iCloud Drive, On My iPhone…).
    private var saveAudioButton: some View {
        Button("Save audio", systemImage: "waveform.badge.plus") {
            export(audioOnly: true, fileName: draft.audioFileName,
                   onFailure: { saveAudioError = $0.localizedDescription }) { savingAudio = $0 }
        }
        .buttonStyle(.bordered)
        .disabled(!canExport)
        .accessibilityHint("Saves the trimmed take's sound as an M4A file in Files.")
        .accessibilityIdentifier("draft.saveAudio")
    }

    private var shareMenu: some View {
        Menu("Share", systemImage: "square.and.arrow.up") {
            Button("Share video", systemImage: "film") { export { share($0) } }
            Button("Share audio (M4A)", systemImage: "waveform") { export(audioOnly: true) { share($0) } }
        }
        .buttonStyle(.bordered)
        .disabled(!canExport)
    }

    @ViewBuilder private var retakeButton: some View {
        if let onRetake { Button("Retake", action: onRetake) }
    }

    /// Every export (Photos, Share, Save audio) goes through `RecordingDrafts.makeExport`, so trim
    /// and half-speed handling are the same whichever way the take leaves the app.
    private func export(audioOnly: Bool = false, fileName: String? = nil,
                        onFailure: (@MainActor (Error) -> Void)? = nil,
                        _ use: @escaping @MainActor (RecordingDraftExport) async throws -> Void) {
        guard !busy, savedTrim != nil, pendingTrim == nil else { return }
        previewVersion += 1
        player?.currentItem?.cancelPendingSeeks()
        player?.pause()
        message = nil
        exportingAudio = audioOnly
        exportTask = Task {
            defer {
                exportTask = nil
                exportingAudio = false
            }
            do {
                try Task.checkCancellation()
                let copy = try await store.makeExport(for: draft, audioOnly: audioOnly, fileName: fileName)
                try Task.checkCancellation()
                try await use(copy)
            } catch {
                guard !Task.isCancelled else { return }
                if let onFailure { onFailure(error) } else { message = error.localizedDescription }
            }
        }
    }

    private func finishSavingAudio(_ copy: RecordingDraftExport, saved: Bool) {
        savingAudio = nil
        copy.remove()
        guard saved else { return }
        message = "Saved audio to Files."
        onSuccessfulTake(draft.id)
    }

    private func saveToPhotos(_ copy: RecordingDraftExport) async throws {
        defer { copy.remove() }
        let status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        try Task.checkCancellation()
        guard status == .authorized || status == .limited else { throw DraftError.photosDenied }
        let url = copy.url
        try await PHPhotoLibrary.shared().performChanges {
            PHAssetCreationRequest.forAsset().addResource(with: .video, fileURL: url, options: nil)
        }
        try Task.checkCancellation()
        message = "Saved to Photos."
        onSuccessfulTake(draft.id)
    }
}

private struct DraftTrimFilmstrip: View {
    static let frameCount = 7
    private static let space = "draft-timeline"
    private static let gutter: CGFloat = 22
    private static let height: CGFloat = 65

    @Environment(\.studioPalette) private var palette
    let trim: DraftTrimSelection
    let frames: [Int: CGImage]
    let scrubPosition: Double?
    let outputScale: Double
    let onScrub: (Double) -> Void
    let onEdit: (DraftTrimSelection, Double, Bool) -> Void
    @State private var dragOrigin: DraftTrimSelection?

    var body: some View {
        GeometryReader { geometry in
            let gutter = min(Self.gutter, geometry.size.width / 4)
            let width = max(1, geometry.size.width - 2 * gutter)
            let startX = gutter + width * trim.start / trim.duration
            let endX = gutter + width * trim.end / trim.duration
            ZStack(alignment: .topLeading) {
                filmFrames(width: width)
                    .position(x: gutter + width / 2, y: Self.height / 2)
                    .accessibilityHidden(true)
                    .gesture(DragGesture(minimumDistance: 0, coordinateSpace: .named(Self.space))
                        .onChanged { value in onScrub(trim.duration * min(1, max(0, (value.location.x - gutter) / width))) })
                selectionOverlay(gutter: gutter, width: width, startX: startX, endX: endX)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
                handle(.start, center: startX - 9, width: width)
                handle(.end, center: endX + 9, width: width)
            }
        }
        .coordinateSpace(name: Self.space)
        .frame(height: Self.height)
        .accessibilityIdentifier("draft-filmstrip")
    }

    private func filmFrames(width: CGFloat) -> some View {
        HStack(spacing: 0) {
            ForEach(0..<Self.frameCount, id: \.self) { index in
                Rectangle()
                    .fill(palette.muted.opacity(0.19))
                    .overlay {
                        if let image = frames[index] {
                            Image(decorative: image, scale: 1).resizable().scaledToFill()
                        } else {
                            Image(systemName: "film").font(.caption).foregroundStyle(palette.muted)
                        }
                    }
                    .frame(width: width / CGFloat(Self.frameCount), height: Self.height)
                    .clipped()
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 6))
        .contentShape(Rectangle())
    }

    private func selectionOverlay(gutter: CGFloat, width: CGFloat, startX: CGFloat, endX: CGFloat) -> some View {
        ZStack(alignment: .topLeading) {
            Rectangle().fill(.black.opacity(0.63))
                .frame(width: max(0, startX - gutter), height: Self.height)
                .offset(x: gutter)
            Rectangle().fill(.black.opacity(0.63))
                .frame(width: max(0, gutter + width - endX), height: Self.height)
                .offset(x: endX)
            RoundedRectangle(cornerRadius: 5).strokeBorder(palette.accent, lineWidth: 2.5)
                .frame(width: max(1, endX - startX), height: Self.height)
                .offset(x: startX)
            if let scrubPosition {
                Rectangle().fill(.white)
                    .frame(width: 2, height: Self.height - 8)
                    .shadow(color: .black.opacity(0.8), radius: 2)
                    .offset(x: gutter + min(1, max(0, scrubPosition / trim.duration)) * width - 1, y: 4)
            }
        }
    }

    private func handle(_ edge: DraftTrimSelection.Edge, center: CGFloat, width: CGFloat) -> some View {
        let isStart = edge == .start
        let value = isStart ? trim.start : trim.end
        return RoundedRectangle(cornerRadius: 6)
            .fill(palette.accent)
            .overlay {
                Image(systemName: isStart ? "chevron.compact.left" : "chevron.compact.right")
                    .font(.caption.weight(.black)).foregroundStyle(palette.onAccent)
            }
            .frame(width: 18, height: Self.height)
            .frame(width: 44, height: Self.height, alignment: isStart ? .trailing : .leading)
            .contentShape(Rectangle())
            .position(x: center + (isStart ? -13 : 13), y: Self.height / 2)
            .gesture(DragGesture(minimumDistance: 0, coordinateSpace: .named(Self.space))
                .onChanged { gesture in
                    if dragOrigin == nil { dragOrigin = trim }
                    applyDrag(edge, translation: gesture.translation.width, width: width, commit: false)
                }
                .onEnded { gesture in
                    applyDrag(edge, translation: gesture.translation.width, width: width, commit: true)
                    dragOrigin = nil
                })
            .accessibilityLabel(isStart ? "Trim start" : "Trim end")
            .accessibilityValue("\((value * outputScale).formatted(.number.precision(.fractionLength(2)))) seconds")
            .accessibilityIdentifier(isStart ? "draft-trim-start" : "draft-trim-end")
            .accessibilityAdjustableAction { direction in
                let step = 0.1 / outputScale
                switch direction {
                case .increment: update(edge, trim: trim, to: value + step, commit: true)
                case .decrement: update(edge, trim: trim, to: value - step, commit: true)
                @unknown default: break
                }
            }
    }

    private func applyDrag(_ edge: DraftTrimSelection.Edge, translation: CGFloat, width: CGFloat, commit: Bool) {
        let origin = dragOrigin ?? trim
        let start = edge == .start ? origin.start : origin.end
        update(edge, trim: origin, to: start + origin.duration * translation / width, commit: commit)
    }

    private func update(_ edge: DraftTrimSelection.Edge, trim: DraftTrimSelection, to value: Double, commit: Bool) {
        let next = trim.moving(edge, to: value)
        onEdit(next, edge == .start ? next.start : next.end, commit)
    }
}

private struct PrivateDraftNameEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State var name: String
    @State private var error: String?
    let onSave: (String) throws -> Void

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Draft name", text: $name)
                        .accessibilityIdentifier("private-draft-name")
                        .submitLabel(.done)
                        .onSubmit(save)
                    if let error {
                        Text(error).foregroundStyle(.red)
                    }
                } footer: {
                    Text("This name stays on this device and isn't shared or posted. Leave it blank to remove it. Only the first \(RecordingDraft.titleLimit) characters are saved.")
                }
            }
            .navigationTitle("Private draft name")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save) }
            }
        }
    }

    private func save() {
        do {
            try onSave(name)
            dismiss()
        } catch {
            self.error = error.localizedDescription
        }
    }
}
