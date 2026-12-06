import Foundation

/// What the client does to make one AI song (docs/ai-songs.md 4.11): export, `create`, upload,
/// `submit`, with the retries and the idempotency key of that section. Everything it touches
/// comes in as closures, so it runs in unit tests without a network or a draft.
@MainActor
final class AISongCreateRunner: ObservableObject {
    enum Phase: Equatable {
        case idle, preparing, uploading, starting
    }

    enum Outcome: Equatable {
        /// `queued`, `generating` or `ready`: show the job screen.
        case started(AISongJob)
        /// The job failed: show its failure copy inline.
        case failed(AISongJob)
        /// Show this text inline; `refresh` asks for a status refresh.
        case error(String, code: String?)
        /// The server needs something first: sign-in or consent.
        case needsSignIn
        case needsConsent
        /// HandStrudel+ is required but the device's membership isn't linked yet.
        case plusRequired
        case cancelled
    }

    struct Dependencies {
        var export: @MainActor (AISongSourceFormat) async throws -> AISongExportedSource
        var create: @MainActor (AISongCreateRequest) async throws -> AISongCreateResponse
        var upload: @MainActor (URL, AISongUpload) async throws -> Int
        var submit: @MainActor (UUID) async throws -> AISongJob
        var delete: @MainActor (UUID) async throws -> Void
        var refreshStatus: @MainActor () async -> AISongStatus?
        var sleep: @MainActor (Double) async throws -> Void = { seconds in
            try await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
        }
        var now: @MainActor () -> Date = { Date() }
    }

    struct Request: Equatable {
        var style: AISongStyleChoice
        var instrumental: Bool
        var sourceID: UUID?
        var build: Int
        var region: String?
    }

    @Published private(set) var phase: Phase = .idle
    /// The idempotency key of the current attempt (4.11).
    private(set) var requestID = UUID()
    private var lastRequest: Request?
    private var exported: AISongExportedSource?
    private var createdJobID: UUID?
    private var task: Task<Outcome, Never>?
    private let deps: Dependencies
    /// The app went to the background while the audio was being prepared (2.9).
    private var backgroundedWhilePreparing = false

    init(_ deps: Dependencies) {
        self.deps = deps
    }

    var isRunning: Bool { phase != .idle }
    /// Cancel is offered while preparing and uploading, not while starting.
    var canCancel: Bool { phase == .preparing || phase == .uploading }

    /// The app went to the background. An export that then fails was cut off, not unusable:
    /// it reads "Preparing was interrupted. Try again." (2.9).
    func noteBackgrounded() {
        if phase == .preparing { backgroundedWhilePreparing = true }
    }

    /// The copy for an export that failed: interrupted when the app left the foreground while
    /// preparing, else "couldn't be prepared".
    private var preparingFailedText: String {
        backgroundedWhilePreparing ? AISongText.interrupted : AISongText.couldNotPrepare
    }

    /// A new attempt: the next run makes a new request id and exports again.
    func resetAttempt() {
        requestID = UUID()
        exported = nil
        createdJobID = nil
        lastRequest = nil
    }

    /// Runs one attempt. A second call while one runs returns `.cancelled` without doing anything.
    func run(_ request: Request, status: AISongStatus) async -> Outcome {
        guard task == nil else { return .cancelled }
        // A change of style, vocals or take is a new attempt.
        if let lastRequest, lastRequest.style != request.style || lastRequest.instrumental != request.instrumental
            || lastRequest.sourceID != request.sourceID {
            resetAttempt()
        }
        lastRequest = request
        let work = Task { await self.attempt(request, status: status) }
        task = work
        let outcome = await work.value
        task = nil
        phase = .idle
        switch outcome {
        case .started, .failed:
            resetAttempt()
        case .cancelled:
            break
        default:
            break
        }
        return outcome
    }

    /// Stops the export or the upload, closes the reservation if one was made, and drops the
    /// request id. Does nothing while starting.
    func cancel() {
        guard canCancel else { return }
        task?.cancel()
    }

    private func attempt(_ request: Request, status initial: AISongStatus) async -> Outcome {
        var status = initial
        var formatRetried = false
        while true {
            let outcome = await attemptOnce(request, status: status)
            if case .error(_, let code) = outcome, code == AISongCode.sourceFormat, !formatRetried {
                // The server changed the format meanwhile: export again, new request id, once.
                formatRetried = true
                guard let fresh = await deps.refreshStatus(), fresh.available, fresh.source != nil else {
                    return .error(AISongText.error(code: AISongCode.unavailable, status: nil) ?? AISongText.generic,
                                  code: AISongCode.unavailable)
                }
                status = fresh
                resetAttempt()
                lastRequest = request
                continue
            }
            return outcome
        }
    }

    private func attemptOnce(_ request: Request, status: AISongStatus) async -> Outcome {
        guard let limits = status.source else {
            return .error(AISongText.error(code: AISongCode.unavailable, status: status) ?? AISongText.generic,
                          code: AISongCode.unavailable)
        }
        do {
            // 1. Export (kept for retries with the same request id).
            backgroundedWhilePreparing = false
            phase = .preparing
            if let current = exported, current.format == limits.format, current.exists {
                // reuse
            } else {
                if exported != nil { requestID = UUID(); createdJobID = nil }
                exported = nil
                exported = try await deps.export(limits.format)
            }
            backgroundedWhilePreparing = false
            try Task.checkCancellation()
            guard let file = exported else { return .error(AISongText.couldNotPrepare, code: nil) }
            if file.bytes > limits.maxBytes || file.bytes < 1_024 {
                resetAttempt()
                return .error(AISongText.couldNotPrepare, code: nil)
            }
            if file.seconds < limits.minSeconds - 0.25 {
                resetAttempt()
                return .error(AISongText.tooShort(min: limits.minSeconds), code: AISongCode.sourceTooShort)
            }
            if file.seconds > limits.maxSeconds + 1 {
                resetAttempt()
                return .error(AISongText.tooLong(max: limits.maxSeconds), code: AISongCode.sourceTooLong)
            }
            let body = AISongCreateRequest(requestID: requestID, build: request.build, region: request.region,
                                           style: request.style, instrumental: request.instrumental,
                                           sourceID: request.sourceID, format: limits.format,
                                           bytes: file.bytes, seconds: file.seconds)

            // 2. create
            phase = .uploading
            var created = try await createWithRetries(body)
            createdJobID = created.job.id
            var job = created.job
            if job.status == .awaitingUpload {
                var uploadMissingRetried = false
                while true {
                    // 3. upload, then submit
                    created = try await uploadFile(file, created: created, body: body)
                    try Task.checkCancellation()
                    phase = .starting
                    do {
                        job = try await submitWithRetries(created.job.id)
                        break
                    } catch AISongError.server(let code, _, _) where code == AISongCode.uploadMissing && !uploadMissingRetried {
                        uploadMissingRetried = true
                        phase = .uploading
                        created = try await createWithRetries(body)
                        continue
                    }
                }
            }
            switch job.status {
            case .queued, .generating, .ready:
                _ = await deps.refreshStatus()
                return .started(job)
            case .failed:
                return .failed(job)
            case .awaitingUpload:
                return .error(AISongText.generic, code: nil)
            }
        } catch is CancellationError {
            return await cancelled()
        } catch is UploadFailed {
            // The request id is kept: trying again uploads the same file under the same key.
            return .error(AISongText.uploadFailed, code: nil)
        } catch AISongSourceError.noAudio {
            resetAttempt()
            return .error(AISongText.noSound, code: nil)
        } catch is AISongSourceError {
            let text = preparingFailedText
            resetAttempt()
            return .error(text, code: nil)
        } catch let error as AISongError {
            if Task.isCancelled { return await cancelled() }
            return await handle(error, status: status)
        } catch {
            if Task.isCancelled { return await cancelled() }
            let text = preparingFailedText
            resetAttempt()
            return .error(text, code: nil)
        }
    }

    private func cancelled() async -> Outcome {
        if let id = createdJobID {
            let delete = deps.delete
            // A new task, so the cancellation of this one doesn't stop the call.
            await Task { try? await delete(id) }.value
        }
        resetAttempt()
        return .cancelled
    }

    private func handle(_ error: AISongError, status: AISongStatus) async -> Outcome {
        switch error {
        case .signedOut:
            return .needsSignIn
        case .server(let code, let message, _):
            switch code {
            case AISongCode.signedOut, AISongCode.profileRequired:
                return .needsSignIn
            case AISongCode.consentRequired:
                resetAttempt()
                _ = await deps.refreshStatus()
                return .needsConsent
            case AISongCode.plusRequired:
                return .plusRequired
            case AISongCode.sourceFormat:
                return .error(AISongText.couldNotPrepare, code: code)
            default:
                let fresh = await deps.refreshStatus() ?? status
                // Upload problems keep the request id; every other refusal ends the attempt.
                if code != AISongCode.tryAgain { resetAttempt() }
                return .error(AISongText.error(code: code, message: message, status: fresh) ?? AISongText.generic,
                              code: code)
            }
        case .transport, .http, .decoding:
            return .error(AISongText.generic, code: nil)
        }
    }

    /// Network failure, a time-out or a 5xx without a code: the same request id after 1 s and 3 s.
    private func createWithRetries(_ body: AISongCreateRequest) async throws -> AISongCreateResponse {
        var waits: [Double] = [1, 3]
        while true {
            do {
                return try await deps.create(body)
            } catch let error as AISongError where error.isRetryableTransport && !waits.isEmpty {
                try await deps.sleep(waits.removeFirst())
                try Task.checkCancellation()
            }
        }
    }

    /// `TRY_AGAIN` or a network failure: after 1 s, 2 s and 4 s.
    private func submitWithRetries(_ id: UUID) async throws -> AISongJob {
        var waits: [Double] = [1, 2, 4]
        while true {
            do {
                return try await deps.submit(id)
            } catch let error as AISongError where (error.code == AISongCode.tryAgain || error.isRetryableTransport)
                && !waits.isEmpty {
                try await deps.sleep(waits.removeFirst())
            }
        }
    }

    private struct UploadFailed: Error {}

    /// 4.7: 200, 201 and 412 are stored; 403 or an expired link → `create` again for a fresh link
    /// and one more PUT; anything else → one more PUT, then the upload error.
    private func uploadFile(_ file: AISongExportedSource, created: AISongCreateResponse,
                            body: AISongCreateRequest) async throws -> AISongCreateResponse {
        var current = created
        var refreshedLink = false
        var repeated = false
        while true {
            try Task.checkCancellation()
            guard file.exists else {
                resetAttempt()
                throw AISongSourceError.unreadable
            }
            guard let upload = current.upload else { return current }
            let expired = upload.expiresAt.map { deps.now() >= $0 } ?? false
            var answer: Int?
            if !expired {
                do {
                    answer = try await deps.upload(file.url, upload)
                } catch is CancellationError {
                    throw CancellationError()
                } catch {
                    answer = nil
                }
            }
            try Task.checkCancellation()
            if let answer, answer == 200 || answer == 201 || answer == 412 { return current }
            if expired || answer == 403 || upload.expiresAt.map({ deps.now() >= $0 }) == true {
                guard !refreshedLink else { throw UploadFailed() }
                refreshedLink = true
                current = try await createWithRetries(body)
                if current.job.status != .awaitingUpload { return current }
                continue
            }
            guard !repeated else {
                throw UploadFailed()
            }
            repeated = true
        }
    }
}
