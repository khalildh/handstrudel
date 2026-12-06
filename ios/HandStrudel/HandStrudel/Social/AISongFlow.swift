import Foundation

/// What a tap on "Make an AI song" leads to (docs/ai-songs.md 2.5), as a pure function of the
/// draft, the session and the last `ai_song_status` answer. It never calls anything itself: the
/// only service call the caller makes before the player agrees is the status refresh this asks
/// for with `.refreshStatus`.
enum AISongFlow {
    enum Step: Equatable {
        /// An alert titled "AI song" with this text; the flow stops.
        case alert(String)
        /// Present the sign-in sheet; when it closes signed in with a finished profile, ask again.
        case signIn
        /// Refresh `status`, then ask again with `statusIsFresh`.
        case refreshStatus
        /// The refresh got no answer.
        case noAnswer
        /// Nothing to show (for example a banned account): the flow stops without a word.
        case stop
        /// This draft's AI song is already being made: open its job screen.
        case openJob(UUID)
        /// Another take's AI song is being made: the information page.
        case activeElsewhere(UUID)
        case consent
        case plus
        case create
    }

    struct Input {
        var draft: RecordingDraft
        var hasAudio: Bool
        var outputSeconds: Double
        var signedInWithProfile: Bool
        var status: AISongStatus?
        var statusIsFresh: Bool
        /// The device's own purchase state; it only picks which page is shown.
        var deviceHasPlus: Bool
    }

    static func next(_ input: Input) -> Step {
        let status = input.status
        // 1. Eligibility, before anything else.
        if case .blocked(let text) = AISongEligibility.check(draft: input.draft, hasAudio: input.hasAudio,
                                                              outputSeconds: input.outputSeconds,
                                                              limits: status?.source) {
            return .alert(text)
        }
        // 2. Today's capacity, early: before sign-in, consent and any paywall.
        if let status, status.dailyCapacityFull {
            return .alert(AISongText.dailyFull(resetsAt: status.dailyResetsAt))
        }
        // 3. Account.
        guard input.signedInWithProfile else { return .signIn }
        // 4. A fresh status.
        guard input.statusIsFresh else { return .refreshStatus }
        guard let status else { return .noAnswer }
        guard status.available else { return .stop }
        // 5. An AI song already in the making.
        if let active = status.activeJob {
            return active.sourceID == input.draft.id ? .openJob(active.id) : .activeElsewhere(active.id)
        }
        // 6. Capacity and allowance again, now for the account.
        if status.dailyCapacityFull { return .alert(AISongText.dailyFull(resetsAt: status.dailyResetsAt)) }
        if let allowance = status.allowance, allowance.remaining <= 0 {
            return .alert(AISongText.allowanceLine(allowance))
        }
        // 7. Consent.
        if status.consent?.accepted != true { return .consent }
        // 8. HandStrudel+.
        if status.requiresPlus && !input.deviceHasPlus { return .plus }
        // 9. Create.
        return .create
    }
}
