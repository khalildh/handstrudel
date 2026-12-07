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
        // 8. HandStrudel+, unless a free AI song is left (2.7, 15.12).
        if AISongPlusOffer.decide(status, deviceHasPlus: input.deviceHasPlus).showsPlusPage { return .plus }
        // 9. Create.
        return .create
    }
}

/// What HandStrudel+ means for the player right now (docs/ai-songs.md 2.3, 2.7, 2.8, 15.12), as a
/// pure function of the last status and the device's own purchase state. It decides the label on
/// the entry button, the line on the create page and whether the HandStrudel+ page comes before
/// creating. The server decides who may create (8.3); `status.plus_active` is never read here.
enum AISongPlusOffer: Equatable {
    /// `requires_plus` is off, there is no answer yet, or the player is signed out (the account
    /// they sign in with decides): nothing about HandStrudel+ is shown.
    case none
    /// The device says HandStrudel+: the month's allowance, as before.
    case member
    /// A free AI song is left: the entry says so, the create page says it is free, and there is
    /// no HandStrudel+ page.
    case free(remaining: Int)
    /// No free AI song left and no HandStrudel+ on this device: the PLUS capsule and the
    /// HandStrudel+ page. `usedFree` is true when the server said so (`free_remaining` 0), false
    /// for an older server that has no free creations.
    case needsPlus(usedFree: Bool)

    /// What the entry button carries next to its title.
    enum Badge: Equatable {
        case free(remaining: Int)
        case plus
    }

    /// What to do when `create` answers `PLUS_REQUIRED` (2.7).
    enum PlusRequiredStep: Equatable {
        /// The device says no HandStrudel+ (the free AI song was used meanwhile, for example on
        /// another device): refresh `status` and show the HandStrudel+ page.
        case plusPage
        /// The device says HandStrudel+ but the server doesn't know it: "isn't linked yet" with
        /// a button to the store.
        case notLinked
    }

    /// The account line of the create page, the library and a failed job.
    enum AccountLine: Equatable {
        case allowance(String)
        case free(String)

        var text: String {
            switch self {
            case .allowance(let text), .free(let text): return text
            }
        }

        /// `ai-song-allowance` or `ai-song-free-note`.
        var identifier: String {
            switch self {
            case .allowance: return "ai-song-allowance"
            case .free: return "ai-song-free-note"
            }
        }
    }

    static func decide(requiresPlus: Bool, freeRemaining: Int, freeRemainingKnown: Bool,
                       deviceHasPlus: Bool) -> AISongPlusOffer {
        guard requiresPlus else { return .none }
        if deviceHasPlus { return .member }
        if freeRemaining > 0 { return .free(remaining: freeRemaining) }
        return .needsPlus(usedFree: freeRemainingKnown)
    }

    static func decide(_ status: AISongStatus?, deviceHasPlus: Bool) -> AISongPlusOffer {
        // Signed out, the answer carries neither `requires_plus` nor `free_remaining` (4.2), so it
        // says nothing about the account the player will sign in with: no badge. The tap goes to
        // sign-in first and the signed-in status decides (2.3, as on Android).
        guard let status, status.signedIn else { return .none }
        return decide(requiresPlus: status.requiresPlus, freeRemaining: status.freeRemaining,
                      freeRemainingKnown: status.freeRemainingKnown, deviceHasPlus: deviceHasPlus)
    }

    static func afterPlusRequired(deviceHasPlus: Bool) -> PlusRequiredStep {
        deviceHasPlus ? .notLinked : .plusPage
    }

    var badge: Badge? {
        switch self {
        case .none, .member: return nil
        case .free(let remaining): return .free(remaining: remaining)
        case .needsPlus: return .plus
        }
    }

    var showsPlusPage: Bool {
        if case .needsPlus = self { return true }
        return false
    }

    /// The free note while a free AI song is left, else the allowance line of 2.8: nil without an
    /// allowance, and on the way to the HandStrudel+ page, where a month's count would mislead.
    func accountLine(_ allowance: AISongAllowance?,
                     date: (Date) -> String = AISongText.mediumDate) -> AccountLine? {
        switch self {
        case .free(let remaining):
            return .free(AISongText.freeNote(remaining: remaining))
        case .needsPlus:
            return nil
        case .none, .member:
            return allowance.map { .allowance(AISongText.allowanceLine($0, date: date)) }
        }
    }
}
