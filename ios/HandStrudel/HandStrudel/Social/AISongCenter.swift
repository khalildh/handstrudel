import Foundation
import SwiftUI

/// The account an AI song call is made as.
struct AISongAccount: Equatable {
    let id: UUID
    /// Signed in with a finished profile (username and accepted terms).
    let ready: Bool
}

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
    @Published var libraryPresented = false
    @Published var linkAlert: String?

    private(set) var service: AISongService
    private let defaults: UserDefaults
    private let statusRequest: () -> AISongStatusRequest
    private let sleep: (Double) async -> Void
    private var generation = 0
    private var lastRefresh: Date?
    private var lastEditorTrigger: Date?
    private var retryTask: Task<Void, Never>?
    private var isForeground = true
    /// Set by tests and the UI-test fake: the account doesn't follow AuthManager.
    private var accountPinned = false

    weak var drafts: RecordingDrafts?
    weak var storeManager: StoreManager?
    weak var auth: AuthManager?
    /// Pause and resume the instrument while an AI song plays over a running session.
    var pauseInstrument: () -> Void = {}
    var resumeInstrument: () -> Void = {}

    init(service: AISongService? = nil, defaults: UserDefaults = .standard,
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
        setAccountValue(account)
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

    /// The signed-in account changed, or finished its profile.
    func accountChanged(_ id: UUID?, ready: Bool) {
        guard !accountPinned else { return }
        setAccountValue(id.map { AISongAccount(id: $0, ready: ready) })
    }

    private func setAccountValue(_ next: AISongAccount?) {
        let changed = next?.id != account?.id
        account = next
        if changed {
            generation += 1
            status = nil
            lastRefresh = nil
            retryTask?.cancel()
            retryTask = nil
            libraryPresented = false
        }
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

    /// The draft editor opened: refresh at most once per 60 s.
    func editorOpened() {
        let now = Date()
        if let lastRefresh, now.timeIntervalSince(lastRefresh) < 60 { return }
        // The editor's init runs on every re-render; ask once per opening, not once per render.
        if let lastEditorTrigger, now.timeIntervalSince(lastEditorTrigger) < 5 { return }
        lastEditorTrigger = now
        refreshSoon()
    }

    func scenePhaseChanged(active: Bool) {
        isForeground = active
        if active { refreshSoon() } else { retryTask?.cancel() }
    }

    // MARK: Library and link

    func openLibrary() {
        guard showsLibrary else { return }
        libraryPresented = true
    }

    /// `handstrudel://ai-songs`: open the library, waiting up to 8 s for an answer.
    func openFromLink() {
        Task { [weak self] in
            guard let self else { return }
            if self.status == nil {
                let deadline = Date().addingTimeInterval(8)
                if await self.refresh() == nil {
                    while self.status == nil, Date() < deadline {
                        await self.sleep(0.5)
                        if Date() < deadline, self.status == nil { _ = await self.refresh() }
                    }
                }
            }
            guard self.isConfigured else { return }
            guard let status = self.status else {
                self.linkAlert = AISongText.linkNoAnswer
                return
            }
            if status.library { self.libraryPresented = true }
        }
    }

    /// Something changed on the server (an action, a consent change): ask again.
    func changed() { refreshSoon() }
}
