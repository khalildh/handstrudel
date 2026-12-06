import Foundation
import SwiftUI

/// The account an AI song call is made as.
struct AISongAccount: Equatable {
    let id: UUID
    /// Signed in with a finished profile (username and accepted terms).
    let ready: Bool
}

/// Where the remembered library flag of 2.2 is kept: `UserDefaults` in the app, memory in tests.
protocol AISongFlagStore: AnyObject {
    func bool(forKey defaultName: String) -> Bool
    func set(_ value: Bool, forKey defaultName: String)
}

extension UserDefaults: AISongFlagStore {}

/// The shared holder of section 2.2 and 2.3: the last successful `ai_song_status` answer for the
/// current account, the refresh triggers, the remembered library flag, and the library sheet.
/// Shared like `InviteManager.shared`, because the draft editor is presented outside the root
/// modifier's scope.
@MainActor
final class AISongCenter: ObservableObject {
    static let shared = AISongCenter()

    /// nil until a call succeeds; reset when the account changes. A failed refresh keeps it.
    @Published private(set) var status: AISongStatus?
    @Published private(set) var account: AISongAccount?
    /// False until the sign-in state is known (a cold launch restores the session
    /// asynchronously). Until then an answer can't be trusted to be the account's.
    @Published private(set) var accountKnown = false
    @Published var libraryPresented = false
    @Published var linkAlert: String?

    private(set) var service: AISongService
    private let defaults: AISongFlagStore
    private let statusRequest: () -> AISongStatusRequest
    private let sleep: (Double) async -> Void
    private var generation = 0
    private var lastRefresh: Date?
    private var lastEditorTrigger: Date?
    private var retryTask: Task<Void, Never>?
    private var isForeground = true
    /// Set by tests and the UI-test fake: the account doesn't follow AuthManager.
    private var accountPinned = false
    /// The `handstrudel://ai-songs` link waiting for an answer for the current account (2.3).
    private var pendingLink: UUID?
    /// How many AI song screens are showing; the instrument stays paused while any of them is.
    private var instrumentHolds = 0

    weak var drafts: RecordingDrafts?
    weak var storeManager: StoreManager?
    weak var auth: AuthManager?
    /// Pause and resume the instrument while an AI song plays over a running session. Called
    /// through `holdInstrument` / `releaseInstrument`.
    var pauseInstrument: () -> Void = {}
    var resumeInstrument: () -> Void = {}

    init(service: AISongService? = nil, defaults: AISongFlagStore = UserDefaults.standard,
         statusRequest: @escaping () -> AISongStatusRequest = { AISongClientInfo.statusRequest() },
         sleep: @escaping (Double) async -> Void = { seconds in
             try? await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
         }) {
        self.defaults = defaults
        self.statusRequest = statusRequest
        self.sleep = sleep
        if let service {
            self.service = service
            return
        }
        self.service = AISongLiveService()
        #if DEBUG
        if let scenario = AISongUITestScenario.current, scenario != .off {
            let fake = AISongFakeService.make(scenario)
            self.service = fake
            fake.onCall = { [weak self] in self?.objectWillChange.send() }
            account = AISongAccount(id: AISongUITestScenario.fakeAccount, ready: true)
            accountKnown = true
            accountPinned = true
            status = fake.currentStatus()
        }
        #endif
    }

    #if DEBUG
    /// The calls the UI-test fake has seen, for UI tests to read.
    var fakeCallLog: String? {
        (service as? AISongFakeService).map { $0.calls.joined(separator: ",") }
    }
    #endif

    /// Tests: use this account and never follow AuthManager.
    func pinAccount(_ account: AISongAccount?) {
        accountPinned = true
        setAccountValue(account, known: true)
    }

    // MARK: Visibility

    var isConfigured: Bool { service.isConfigured }

    /// Create entry points (2.2).
    var showsCreate: Bool { isConfigured && AISongVisibility.showsCreate(status) }

    /// Library entry points (2.2).
    var showsLibrary: Bool {
        guard isConfigured else { return false }
        return AISongVisibility.showsLibrary(status, remembered: rememberedLibrary)
    }

    var rememberedLibrary: Bool {
        guard let id = account?.id else { return false }
        return defaults.bool(forKey: AISongVisibility.rememberKey(id))
    }

    var deviceHasPlus: Bool { storeManager?.hasPlusFeatures ?? false }

    // MARK: Account

    /// The signed-in account changed, or finished its profile. `known` is false while the auth
    /// layer has not yet reported its first session (a cold launch).
    func accountChanged(_ id: UUID?, ready: Bool, known: Bool = true) {
        guard !accountPinned else { return }
        setAccountValue(id.map { AISongAccount(id: $0, ready: ready) }, known: known)
    }

    private func setAccountValue(_ next: AISongAccount?, known: Bool) {
        let changed = next?.id != account?.id
        account = next
        accountKnown = known
        if changed {
            generation += 1
            status = nil
            lastRefresh = nil
            retryTask?.cancel()
            retryTask = nil
            libraryPresented = false
        }
        resolvePendingLink()
    }

    // MARK: Refresh

    /// Asks `ai_song_status` once. Only a successful answer for the same account replaces
    /// `status`. Returns the answer, or nil when there was none.
    @discardableResult
    func refresh() async -> AISongStatus? {
        guard service.isConfigured else { return nil }
        let asked = generation
        let accountID = account?.id
        let answer = await service.status(statusRequest(), accountID: accountID)
        guard asked == generation else { return nil }
        guard let answer else { return nil }
        // An answer for a signed-in account that says signed out (an expired session) is not
        // this account's answer.
        if accountID != nil && !answer.signedIn { return nil }
        status = answer
        lastRefresh = Date()
        if let id = accountID { defaults.set(answer.library, forKey: AISongVisibility.rememberKey(id)) }
        resolvePendingLink()
        return answer
    }

    /// A refresh trigger (launch, foreground, account change, after an action): one call, and
    /// while the app is in front, retries after 2 s, 5 s and 15 s if it failed.
    func refreshSoon() {
        guard service.isConfigured else { return }
        retryTask?.cancel()
        let asked = generation
        retryTask = Task { [weak self] in
            guard let self else { return }
            if await self.refresh() != nil { return }
            for wait in [2.0, 5.0, 15.0] {
                await self.sleep(wait)
                guard !Task.isCancelled, asked == self.generation, self.isForeground else { return }
                if await self.refresh() != nil { return }
            }
        }
    }

    /// The draft editor opened: refresh at most once per 60 s (2.2). Attempts count as well as
    /// answers, so an editor that keeps opening while offline doesn't keep asking.
    func editorOpened() {
        let now = Date()
        if let lastRefresh, now.timeIntervalSince(lastRefresh) < 60 { return }
        if let lastEditorTrigger, now.timeIntervalSince(lastEditorTrigger) < 60 { return }
        lastEditorTrigger = now
        refreshSoon()
    }

    func scenePhaseChanged(active: Bool) {
        isForeground = active
        // Before the sign-in state is known, the account change that follows asks instead.
        if active { if accountKnown { refreshSoon() } } else { retryTask?.cancel() }
    }

    // MARK: Library and link

    func openLibrary() {
        guard showsLibrary else { return }
        libraryPresented = true
    }

    /// `handstrudel://ai-songs`: open the library once there is an answer for the current
    /// account, waiting up to 8 s for it (2.3). On a cold launch the link can arrive before the
    /// session is restored; an answer asked as nobody then doesn't count. The 8 s are counted
    /// from the link, whatever requests are still on their way.
    func openFromLink() {
        guard isConfigured else { return }
        let token = UUID()
        pendingLink = token
        if resolvePendingLink() { return }
        // Once the account is known an answer is asked for here; before that, the account
        // change asks (the root modifier refreshes on every change).
        if accountKnown { refreshSoon() }
        Task { [weak self] in
            guard let wait = self?.sleep else { return }
            await wait(8)
            guard let self, self.pendingLink == token else { return }
            self.pendingLink = nil
            self.linkAlert = AISongText.linkNoAnswer
        }
    }

    /// Opens the library for a waiting link once the answer is the current account's.
    @discardableResult
    private func resolvePendingLink() -> Bool {
        guard pendingLink != nil, accountKnown, let status else { return false }
        pendingLink = nil
        if status.library { libraryPresented = true }
        return true
    }

    /// Something changed on the server (an action, a consent change): ask again.
    func changed() { refreshSoon() }

    // MARK: Instrument

    /// An AI song screen appeared: the instrument is paused while any of them shows.
    func holdInstrument() {
        instrumentHolds += 1
        if instrumentHolds == 1 { pauseInstrument() }
    }

    /// A screen that held the instrument went away; the last one resumes it (only if it was
    /// paused for AI songs).
    func releaseInstrument() {
        guard instrumentHolds > 0 else { return }
        instrumentHolds -= 1
        if instrumentHolds == 0 {
            // The instrument gets the audio back: no Suno player keeps playing over it (15.11).
            SunoEmbedModel.stopAll()
            resumeInstrument()
        }
    }
}
