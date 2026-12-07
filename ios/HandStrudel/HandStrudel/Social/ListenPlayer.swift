import AVFoundation
import Combine
import Foundation
import SwiftUI
import UIKit

/// What a playback engine reports about the item it plays (docs/listen.md 5.1).
enum ListenEngineEvent: Equatable {
    /// The item is ready and has audio.
    case started(UUID)
    case time(UUID, Double)
    case duration(UUID, Double)
    case ended(UUID)
    /// Failed to load or play; `gone` when the media answered 404/410 (hidden or deleted).
    case failed(UUID, gone: Bool)
    /// Loaded, but has no audio track.
    case noAudio(UUID)
}

/// Plays one track at a time and keeps the next one buffered. The live engine is an
/// `AVQueuePlayer`; tests and UI tests use `FixturePlaybackEngine`.
@MainActor
protocol ListenPlaybackEngine: AnyObject {
    var onEvent: ((ListenEngineEvent) -> Void)? { get set }
    /// Makes `track` current (keeping it if it already is) and buffers `next`.
    func load(_ track: ListenTrack, next: ListenTrack?)
    func play()
    func pause()
    func seek(to seconds: Double)
    func stop()
    /// Stops and lets go of everything the engine holds; it is not used again afterwards.
    func release()
}

@MainActor
extension ListenPlaybackEngine {
    func release() { stop() }
}

/// The list a queue was taken from: the queue grows only through that list's pages.
@MainActor
protocol ListenQueueSource: AnyObject {
    /// Rows the list already holds after `id`.
    func tracks(after id: UUID) -> [ListenTrack]
    var canLoadMore: Bool { get }
    func loadNextPage() async
}

enum ListenPlaybackError: Equatable {
    case playFailed
}

/// The queue and transport (docs/listen.md 3.1 and 5.1). The queue is a snapshot of the list a
/// row was tapped in; switching segment or refreshing a list never changes it.
@MainActor
final class ListenPlayer: ObservableObject {
    static let previousRestartThreshold: Double = 3
    static let maxConsecutiveFailures = 3
    static let scrubberStep: Double = 5

    @Published private(set) var queue: [ListenTrack] = []
    @Published private(set) var index: Int?
    @Published private(set) var playing = false
    @Published private(set) var position: Double = 0
    @Published private(set) var duration: Double?
    @Published private(set) var failedIDs: Set<UUID> = []
    @Published private(set) var error: ListenPlaybackError?
    @Published private(set) var loadingMore = false
    /// How many times the end of the queue asked the source list for another page.
    private(set) var loadMoreRequests = 0

    /// A row answered 404/410: the lists drop it too.
    var onGone: ((UUID) -> Void)?
    /// The player moved to another track by itself or by a control.
    var onTrackChange: ((ListenTrack) -> Void)?
    /// The app's own `.playback` + `.mixWithOthers` session, as the AI song player uses (L1).
    var beforePlay: () -> Void = { restoreInstrumentAudio() }

    private let makeEngine: () -> ListenPlaybackEngine
    private var engineStorage: ListenPlaybackEngine?
    private weak var source: ListenQueueSource?
    private var consecutiveFailures = 0
    private var atEnd = false
    private var resumeAfterInterruption = false
    private var queueGeneration = 0
    private var sessionObservers: [AnyCancellable] = []

    /// The engine is made on first use, so nothing is created while Listen is never opened.
    init(makeEngine: @escaping () -> ListenPlaybackEngine) {
        self.makeEngine = makeEngine
    }

    var engine: ListenPlaybackEngine {
        if let engineStorage { return engineStorage }
        let made = makeEngine()
        made.onEvent = { [weak self] event in self?.handle(event) }
        engineStorage = made
        return made
    }

    var current: ListenTrack? {
        guard let index, queue.indices.contains(index) else { return nil }
        return queue[index]
    }

    var isAtEnd: Bool { atEnd }

    func isCurrent(_ id: UUID) -> Bool { current?.id == id }

    // MARK: Queue

    /// Plays `list` from `start`. The queue becomes a snapshot of that list.
    func play(_ list: [ListenTrack], at start: Int, source: ListenQueueSource?) {
        guard list.indices.contains(start) else { return }
        queueGeneration += 1
        queue = list
        self.source = source
        failedIDs = []
        error = nil
        consecutiveFailures = 0
        loadingMore = false
        startTrack(at: start)
    }

    private func startTrack(at target: Int, autoplay: Bool = true) {
        guard queue.indices.contains(target) else { return }
        let restarting = current?.id == queue[target].id
        index = target
        atEnd = false
        position = 0
        duration = queue[target].durationS
        let next = queue.indices.contains(target + 1) ? queue[target + 1] : nil
        engine.load(queue[target], next: next)
        if restarting { engine.seek(to: 0) }
        if autoplay {
            beforePlay()
            engine.play()
            playing = true
        } else {
            engine.pause()
            playing = false
        }
        onTrackChange?(queue[target])
    }

    /// Rows the source list holds after the queue's last row.
    private func sourceTail() -> [ListenTrack] {
        guard let last = queue.last, let source else { return [] }
        let known = Set(queue.map(\.id))
        return source.tracks(after: last.id).filter { !known.contains($0.id) }
    }

    /// Goes to the row after `from`; at the end of the queue asks the source list for its next page.
    private func advance(from: Int) {
        if from + 1 < queue.count { return startTrack(at: from + 1) }
        let tail = sourceTail()
        if !tail.isEmpty {
            queue += tail
            return startTrack(at: from + 1)
        }
        guard let source, source.canLoadMore else { return stopAtEnd() }
        loadMoreRequests += 1
        loadingMore = true
        let generation = queueGeneration
        Task { [weak self, weak source] in
            await source?.loadNextPage()
            guard let self, self.queueGeneration == generation else { return }
            self.loadingMore = false
            let more = self.sourceTail()
            if more.isEmpty { return self.stopAtEnd() }
            let start = self.queue.count
            self.queue += more
            self.startTrack(at: start)
        }
    }

    /// No more pages: stop on the last track. Play then starts again from the first.
    private func stopAtEnd() {
        engineStorage?.pause()
        playing = false
        atEnd = true
    }

    // MARK: Transport

    func togglePlay() {
        if playing { pause() } else { play() }
    }

    func play() {
        guard let index else { return }
        if atEnd || error != nil {
            let target = atEnd ? 0 : index
            error = nil
            consecutiveFailures = 0
            return startTrack(at: target)
        }
        beforePlay()
        engine.play()
        playing = true
    }

    func pause() {
        engineStorage?.pause()
        playing = false
    }

    func next() {
        guard let index else { return }
        error = nil
        advance(from: index)
    }

    /// More than 3 s in: restart. Otherwise the previous track; at the first, restart.
    func previous() {
        guard let index else { return }
        if position > Self.previousRestartThreshold || index == 0 {
            seek(to: 0)
        } else {
            error = nil
            startTrack(at: index - 1)
        }
    }

    func seek(to seconds: Double) {
        guard current != nil else { return }
        var target = max(0, seconds.isFinite ? seconds : 0)
        if let duration, duration > 0 { target = min(target, duration) }
        position = target
        engine.seek(to: target)
    }

    /// The scrubber's VoiceOver increment and decrement (±5 s).
    func skip(by delta: Double) { seek(to: position + delta) }

    // MARK: Engine events

    func handle(_ event: ListenEngineEvent) {
        guard let current, let index else { return }
        switch event {
        case .started(let id):
            if id == current.id { consecutiveFailures = 0 }
        case .time(let id, let seconds):
            if id == current.id, seconds.isFinite, position != seconds { position = max(0, seconds) }
        case .duration(let id, let seconds):
            if id == current.id, seconds.isFinite, seconds > 0, duration != seconds { duration = seconds }
        case .ended(let id):
            guard id == current.id else { return }
            advance(from: index)
        case .failed(let id, let gone):
            guard id == current.id else { return }
            trackFailed(gone: gone)
        case .noAudio(let id):
            guard id == current.id else { return }
            trackFailed(gone: false)
        }
    }

    /// Marks the row "No sound" and skips it; a gone row leaves the queue. Three failures in a
    /// row stop playback with "Couldn't play these tracks."
    private func trackFailed(gone: Bool) {
        guard let index, queue.indices.contains(index) else { return }
        let id = queue[index].id
        failedIDs.insert(id)
        consecutiveFailures += 1
        if gone {
            queue.remove(at: index)
            onGone?(id)
        }
        if consecutiveFailures >= Self.maxConsecutiveFailures {
            engineStorage?.pause()
            playing = false
            error = .playFailed
            if gone { self.index = queue.isEmpty ? nil : min(index, queue.count - 1) }
            return
        }
        guard gone else { return advance(from: index) }
        if queue.isEmpty {
            engineStorage?.stop()
            self.index = nil
            playing = false
        } else if index < queue.count {
            startTrack(at: index)
        } else {
            advance(from: index - 1)
        }
    }

    // MARK: Editing

    /// Report and Block: matching rows leave the queue; playback skips if the current one did.
    func remove(where match: (ListenTrack) -> Bool) {
        guard let oldIndex = index, !queue.isEmpty else {
            queue.removeAll(where: match)
            return
        }
        let currentID = current?.id
        let currentAffected = current.map(match) ?? false
        let removedBefore = queue.prefix(oldIndex).filter(match).count
        queue.removeAll(where: match)
        if queue.isEmpty { return stop() }
        if !currentAffected {
            index = queue.firstIndex { $0.id == currentID }
            if let index, let current {
                engine.load(current, next: queue.indices.contains(index + 1) ? queue[index + 1] : nil)
            }
            return
        }
        let wasPlaying = playing
        let target = oldIndex - removedBefore
        if target < queue.count {
            startTrack(at: target, autoplay: wasPlaying)
        } else {
            index = queue.count - 1
            stopAtEnd()
        }
    }

    /// Likes made in Listen update the queued copy too.
    func update(_ id: UUID, _ change: (inout ListenTrack) -> Void) {
        guard let position = queue.firstIndex(where: { $0.id == id }) else { return }
        change(&queue[position])
    }

    /// Closing Listen: everything stops and is released. The engine is made again on next use.
    func stop() {
        queueGeneration += 1
        if let engineStorage {
            engineStorage.onEvent = nil
            engineStorage.release()
            self.engineStorage = nil
        }
        queue = []
        index = nil
        playing = false
        position = 0
        duration = nil
        failedIDs = []
        error = nil
        atEnd = false
        loadingMore = false
        source = nil
        consecutiveFailures = 0
        resumeAfterInterruption = false
    }

    // MARK: Lifecycle and audio session

    /// `.background` pauses and never resumes; `.inactive` (Control Center, a call banner) does nothing.
    func scenePhaseChanged(_ phase: ScenePhase) {
        guard phase == .background else { return }
        resumeAfterInterruption = false
        if playing { pause() }
    }

    func interruptionBegan() {
        resumeAfterInterruption = playing
        if playing { pause() }
    }

    func interruptionEnded(shouldResume: Bool, sceneActive: Bool) {
        let resume = shouldResume && resumeAfterInterruption && sceneActive
        resumeAfterInterruption = false
        if resume { play() }
    }

    /// Headphones unplugged.
    func routeLost() {
        resumeAfterInterruption = false
        if playing { pause() }
    }

    func startObservingSession() {
        guard sessionObservers.isEmpty else { return }
        sessionObservers.append(NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .sink { [weak self] note in
                let info = note.userInfo
                let type = (info?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init(rawValue:))
                let options = AVAudioSession.InterruptionOptions(rawValue: info?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
                DispatchQueue.main.async { [weak self] in
                    guard let self, let type else { return }
                    switch type {
                    case .began:
                        self.interruptionBegan()
                    case .ended:
                        self.interruptionEnded(shouldResume: options.contains(.shouldResume),
                                               sceneActive: UIApplication.shared.applicationState == .active)
                    @unknown default:
                        break
                    }
                }
            })
        sessionObservers.append(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)
            .sink { [weak self] note in
                let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt)
                    .flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
                guard reason == .oldDeviceUnavailable else { return }
                DispatchQueue.main.async { [weak self] in self?.routeLost() }
            })
    }

    func stopObservingSession() {
        sessionObservers.removeAll()
    }
}

// MARK: - AVQueuePlayer engine

/// One `AVQueuePlayer` without a layer: the current item and the next one, so the next buffers
/// while this one plays. Video tracks are turned off; an item without audio is reported.
@MainActor
final class ListenAVEngine: ListenPlaybackEngine {
    var onEvent: ((ListenEngineEvent) -> Void)?

    private let player = AVQueuePlayer()
    private var timeObserver: Any?
    private var ids: [ObjectIdentifier: UUID] = [:]
    private var items: [ObjectIdentifier: AVPlayerItem] = [:]
    private var statusObservations: [ObjectIdentifier: NSKeyValueObservation] = [:]
    private var notifications: [ObjectIdentifier: [AnyCancellable]] = [:]
    private var withAudio: Set<ObjectIdentifier> = []
    private var silent: Set<ObjectIdentifier> = []
    private var reportedFailures: Set<ObjectIdentifier> = []

    init() {
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .advance
        let interval = CMTime(seconds: 0.25, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            MainActor.assumeIsolated {
                self?.tick(time)
            }
        }
    }

    func load(_ track: ListenTrack, next: ListenTrack?) {
        let currentItem: AVPlayerItem
        if let existing = player.currentItem, ids[ObjectIdentifier(existing)] == track.id, existing.status != .failed {
            currentItem = existing
            for item in player.items() where item !== existing { player.remove(item) }
        } else {
            player.removeAllItems()
            currentItem = makeItem(track)
            player.insert(currentItem, after: nil)
        }
        if let next {
            let nextItem = makeItem(next)
            if player.canInsert(nextItem, after: currentItem) { player.insert(nextItem, after: currentItem) }
        }
        forgetRemovedItems()
        let key = ObjectIdentifier(currentItem)
        DispatchQueue.main.async { [weak self] in self?.checkCurrent(key) }
    }

    func play() { player.play() }

    func pause() { player.pause() }

    func seek(to seconds: Double) {
        player.seek(to: CMTime(seconds: max(0, seconds), preferredTimescale: 600))
    }

    func stop() {
        player.pause()
        player.removeAllItems()
        forgetRemovedItems()
    }

    func release() {
        stop()
        if let timeObserver {
            player.removeTimeObserver(timeObserver)
            self.timeObserver = nil
        }
        onEvent = nil
    }

    private func makeItem(_ track: ListenTrack) -> AVPlayerItem {
        let item = AVPlayerItem(url: track.mediaURL)
        let key = ObjectIdentifier(item)
        ids[key] = track.id
        items[key] = item
        statusObservations[key] = item.observe(\.status, options: [.initial, .new]) { @Sendable [weak self] item, _ in
            let status = item.status
            DispatchQueue.main.async { [weak self] in self?.statusChanged(key, status: status) }
        }
        notifications[key] = [
            NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification, object: item)
                .sink { [weak self] _ in
                    DispatchQueue.main.async { [weak self] in self?.ended(key) }
                },
            NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
                .sink { [weak self] _ in
                    DispatchQueue.main.async { [weak self] in self?.failed(key) }
                },
        ]
        return item
    }

    private func forgetRemovedItems() {
        let live = Set(player.items().map { ObjectIdentifier($0) })
        for key in Array(items.keys) where !live.contains(key) {
            items[key] = nil
            ids[key] = nil
            statusObservations[key]?.invalidate()
            statusObservations[key] = nil
            notifications[key] = nil
            withAudio.remove(key)
            silent.remove(key)
            reportedFailures.remove(key)
        }
    }

    private func isCurrent(_ key: ObjectIdentifier) -> Bool {
        player.currentItem.map { ObjectIdentifier($0) == key } ?? false
    }

    /// An item that became current after it was checked while buffered.
    private func checkCurrent(_ key: ObjectIdentifier) {
        guard isCurrent(key), let id = ids[key], let item = items[key] else { return }
        if item.status == .failed { return failed(key) }
        if silent.contains(key) { onEvent?(.noAudio(id)) }
        else if withAudio.contains(key) { onEvent?(.started(id)) }
    }

    private func statusChanged(_ key: ObjectIdentifier, status: AVPlayerItem.Status) {
        guard let item = items[key], let id = ids[key] else { return }
        switch status {
        case .readyToPlay:
            guard !withAudio.contains(key), !silent.contains(key) else { return }
            for track in item.tracks where track.assetTrack?.mediaType == .video { track.isEnabled = false }
            Task { [weak self] in
                let audio = (try? await item.asset.loadTracks(withMediaType: .audio)) ?? []
                guard let self, self.items[key] != nil else { return }
                if audio.isEmpty { self.silent.insert(key) } else { self.withAudio.insert(key) }
                guard self.isCurrent(key) else { return }
                self.onEvent?(audio.isEmpty ? .noAudio(id) : .started(id))
            }
        case .failed:
            failed(key)
        default:
            break
        }
    }

    private func ended(_ key: ObjectIdentifier) {
        guard let id = ids[key] else { return }
        onEvent?(.ended(id))
    }

    /// Reported once, and only for the current item (a buffered one is reported when it becomes
    /// current). A HEAD request tells a gone post (404/410) from a network failure.
    private func failed(_ key: ObjectIdentifier) {
        guard let id = ids[key], let item = items[key], isCurrent(key), !reportedFailures.contains(key) else { return }
        reportedFailures.insert(key)
        let url = (item.asset as? AVURLAsset)?.url
        Task { [weak self] in
            let gone = await ListenAVEngine.isGone(url)
            self?.onEvent?(.failed(id, gone: gone))
        }
    }

    private func tick(_ time: CMTime) {
        guard let item = player.currentItem, let id = ids[ObjectIdentifier(item)] else { return }
        let seconds = time.seconds
        if seconds.isFinite { onEvent?(.time(id, seconds)) }
        let length = item.duration.seconds
        if length.isFinite, length > 0 { onEvent?(.duration(id, length)) }
    }

    nonisolated static func isGone(_ url: URL?) async -> Bool {
        guard let url else { return false }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        request.httpMethod = "HEAD"
        guard let result = try? await URLSession.shared.data(for: request),
              let http = result.1 as? HTTPURLResponse else { return false }
        return http.statusCode == 404 || http.statusCode == 410
    }
}

#if DEBUG
// MARK: - Fixture engine (DEBUG only)

/// A fake clock instead of audio. Unit tests drive it by hand; with `autoTick` (UI tests) it
/// advances every 0.25 s and ends a track after its `duration_s` (or 3 s when that is null).
@MainActor
final class FixturePlaybackEngine: ListenPlaybackEngine {
    static let fakeDuration: Double = 3

    var onEvent: ((ListenEngineEvent) -> Void)?
    private(set) var current: ListenTrack?
    private(set) var buffered: ListenTrack?
    private(set) var isPlaying = false
    private(set) var position: Double = 0
    private(set) var seeks: [Double] = []
    private(set) var loads: [UUID] = []
    private var started = false
    private var ticker: Timer?
    let autoTick: Bool

    init(autoTick: Bool = false) {
        self.autoTick = autoTick
    }

    var length: Double { current?.durationS ?? Self.fakeDuration }

    func load(_ track: ListenTrack, next: ListenTrack?) {
        if current?.id != track.id {
            current = track
            position = 0
            started = false
        }
        buffered = next
        loads.append(track.id)
    }

    func play() {
        isPlaying = true
        if autoTick, ticker == nil {
            ticker = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.tick(by: 0.25)
                }
            }
        }
    }

    func pause() { isPlaying = false }

    func seek(to seconds: Double) {
        position = seconds
        seeks.append(seconds)
    }

    func stop() {
        isPlaying = false
        current = nil
        buffered = nil
        ticker?.invalidate()
        ticker = nil
    }

    func emit(_ event: ListenEngineEvent) { onEvent?(event) }

    func finish() {
        guard let current else { return }
        onEvent?(.ended(current.id))
    }

    func fail(gone: Bool = false) {
        guard let current else { return }
        onEvent?(.failed(current.id, gone: gone))
    }

    func reportNoAudio() {
        guard let current else { return }
        onEvent?(.noAudio(current.id))
    }

    func tick(by step: Double) {
        guard isPlaying, let current else { return }
        if !started {
            started = true
            onEvent?(.started(current.id))
            onEvent?(.duration(current.id, length))
        }
        position += step
        onEvent?(.time(current.id, position))
        if position >= length { onEvent?(.ended(current.id)) }
    }
}
#endif
