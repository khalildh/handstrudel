import AVFoundation
import Combine
import SwiftUI
import UIKit

// The AI song screens (docs/ai-songs.md section 2): the draft button with its own sheets, the
// flow sheet (consent, HandStrudel+, create, job), the library, privacy and report pages.
// Every surface that shows a result labels it "AI-generated · Made with Suno" (from the server's
// copy) and never shows a Suno logo.

// MARK: - Small shared pieces

enum AISongAnnounce {
    static func say(_ text: String) {
        UIAccessibility.post(notification: .announcement, argument: text)
    }
}

/// A small uppercase section label, built here because the app's own eyebrow is private.
struct AISongSectionLabel: View {
    @Environment(\.studioPalette) private var palette
    let text: String

    var body: some View {
        Text(text.uppercased())
            .font(.caption.weight(.semibold))
            .tracking(0.8)
            .foregroundStyle(palette.muted)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Next to the draft button title (2.3, 15.12): "PLUS" when HandStrudel+ is needed, "1 free AI
/// song" while a free one is left.
struct AISongPlusBadge: View {
    @Environment(\.studioPalette) private var palette
    var badge: AISongPlusOffer.Badge = .plus

    private var text: String {
        switch badge {
        case .plus: return AISongText.plusBadge
        case .free(let remaining): return AISongText.freeBadge(remaining: remaining)
        }
    }

    private var label: String {
        switch badge {
        case .plus: return AISongText.plusBadgeLabel
        case .free(let remaining): return AISongText.freeBadge(remaining: remaining)
        }
    }

    var body: some View {
        Text(text)
            .font(.caption2.weight(.bold))
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .foregroundStyle(palette.ink)
            .overlay(Capsule().strokeBorder(badge == .plus ? palette.muted : palette.accent))
            .accessibilityLabel(label)
    }
}

/// Suno's cover image for a version (only `SunoLinks.coverImageURL` addresses reach here), or a
/// plain note while it loads or when there is none. Decorative: the title next to it says it all.
struct AISongCoverArt: View {
    @Environment(\.studioPalette) private var palette
    let url: URL?
    let size: CGFloat

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10).fill(palette.background)
            Image(systemName: "music.note")
                .font(.system(size: size * 0.35, weight: .semibold))
                .foregroundStyle(palette.muted)
            if let url {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    }
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .accessibilityHidden(true)
    }
}

/// A card on the palette's surface colour, like the studio sheets.
struct AISongCard<Content: View>: View {
    @Environment(\.studioPalette) private var palette
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(palette.border) }
    }
}

/// Chips that wrap onto more lines instead of truncating.
struct AISongChipLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0
        var y: CGFloat = 0
        var rowHeight: CGFloat = 0
        var widest: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(ProposedViewSize(width: width.isFinite ? width : nil, height: nil))
            if x > 0 && x + size.width > width {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            x += size.width + spacing
            widest = max(widest, x - spacing)
            rowHeight = max(rowHeight, size.height)
        }
        return CGSize(width: width.isFinite ? width : widest, height: y + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        var y = bounds.minY
        var rowHeight: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            if x > bounds.minX && x + size.width > bounds.maxX {
                x = bounds.minX
                y += rowHeight + spacing
                rowHeight = 0
            }
            view.place(at: CGPoint(x: x, y: y), anchor: .topLeading,
                       proposal: ProposedViewSize(width: min(size.width, bounds.width), height: size.height))
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}

struct AISongChip: View {
    @Environment(\.studioPalette) private var palette
    let title: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .frame(minHeight: 44)
                .foregroundStyle(selected ? palette.onAccent : palette.ink)
                .background(selected ? palette.accent : palette.surface, in: Capsule())
                .overlay { Capsule().strokeBorder(selected ? palette.accent : palette.border) }
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }
}

/// A short message at the top of a page that goes away by itself and is announced.
struct AISongToast: ViewModifier {
    @Binding var text: String?

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .top) {
                if let text {
                    Text(text)
                        .font(.subheadline.weight(.semibold))
                        .padding(12)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                        .padding(.top, 8)
                        .accessibilityIdentifier("ai-song-toast")
                        .allowsHitTesting(false)
                }
            }
            .task(id: text) {
                guard let shown = text else { return }
                AISongAnnounce.say(shown)
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                if !Task.isCancelled, text == shown { text = nil }
            }
    }
}

extension View {
    func aiSongToast(_ text: Binding<String?>) -> some View { modifier(AISongToast(text: text)) }
}

/// The system "Export to Files" picker (2.11 Save).
struct AISongExporter: UIViewControllerRepresentable {
    let url: URL
    let onFinish: (Bool) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onFinish: (Bool) -> Void
        init(onFinish: @escaping (Bool) -> Void) { self.onFinish = onFinish }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            onFinish(true)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            onFinish(false)
        }
    }
}

// MARK: - The draft button (2.3, 2.5)

/// Renders nothing unless the create rule of 2.2 held when the editor appeared. Owns its own
/// sheets (sign-in and the flow sheet), so nothing at the root has to present over the editor.
struct AISongDraftButton: View {
    let draft: RecordingDraft
    let savedTrim: DraftTrimSelection?
    let busy: Bool
    let onWillPresent: () -> Void

    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.studioPalette) private var palette
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    /// The create rule, read once when the editor appears (no pop-in while editing).
    @State private var latched: Bool
    @State private var sheet: Sheet?
    @State private var afterDismiss: (() -> Void)?
    @State private var alert: String?
    @State private var checking = false

    enum Sheet: Identifiable {
        case signIn
        case flow(AISongFlowModel)

        var id: String {
            switch self {
            case .signIn: return "sign-in"
            case .flow(let model): return model.id.uuidString
            }
        }
    }

    init(draft: RecordingDraft, savedTrim: DraftTrimSelection?, busy: Bool, onWillPresent: @escaping () -> Void) {
        self.draft = draft
        self.savedTrim = savedTrim
        self.busy = busy
        self.onWillPresent = onWillPresent
        // Only the first value is kept by SwiftUI; later inits (re-renders) don't change it. The
        // refresh of 2.2 is triggered by the editor's onAppear, not here.
        _latched = State(initialValue: Self.createRule(AISongCenter.shared))
    }

    /// The create rule the button latches when the editor appears.
    static func createRule(_ center: AISongCenter) -> Bool { center.showsCreate }

    var body: some View {
        if latched {
            content
        }
    }

    private var status: AISongStatus? { center.status }

    private var title: String {
        if let active = status?.activeJob, active.sourceID == draft.id { return "AI song in the making…" }
        return "Make an AI song"
    }

    /// "PLUS" or "1 free AI song" next to the title (2.3, 15.12).
    private var badge: AISongPlusOffer.Badge? {
        AISongPlusOffer.decide(status, deviceHasPlus: center.deviceHasPlus).badge
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button(action: tap) {
                // At accessibility text sizes the badge goes under the title instead of squeezing it.
                let layout = dynamicTypeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(spacing: 6)) : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    HStack(spacing: 8) {
                        if checking {
                            ProgressView()
                        } else {
                            Image(systemName: "wand.and.stars")
                        }
                        Text(title)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let badge { AISongPlusBadge(badge: badge) }
                }
                .frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.bordered)
            .disabled(busy || savedTrim == nil || checking)
            .accessibilityIdentifier("draft-ai-song")
            Text((status?.copy ?? .fallback)[.buttonNote])
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
            #if DEBUG
            if let log = center.fakeCallLog {
                Text(log.isEmpty ? "-" : log)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("ai-song-fake-calls")
            }
            #endif
        }
        .sheet(item: $sheet, onDismiss: {
            let next = afterDismiss
            afterDismiss = nil
            next?()
        }) { item in
            switch item {
            case .signIn:
                if let auth = center.auth {
                    SignInView(auth: auth, reason: "Sign in to make AI songs from your takes.")
                }
            case .flow(let model):
                AISongFlowSheet(model: model)
            }
        }
        .alert(AISongText.alertTitle, isPresented: Binding(get: { alert != nil }, set: { if !$0 { alert = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(alert ?? "")
        }
    }

    private var outputSeconds: Double {
        guard let trim = savedTrim else { return 0 }
        return AISongEligibility.outputSeconds(trimStart: trim.start, trimEnd: trim.end, outputScale: draft.outputScale)
    }

    private func tap() {
        guard savedTrim != nil, !busy, !checking else { return }
        checking = true
        let seconds = outputSeconds
        Task {
            var hasAudio = false
            if let drafts = center.drafts {
                hasAudio = await AISongSourceAudio.hasAudio(drafts.videoURL(for: draft.id))
            }
            await advance(hasAudio: hasAudio, seconds: seconds)
            checking = false
        }
    }

    private func advance(hasAudio: Bool, seconds: Double) async {
        var status = center.status
        var fresh = false
        while true {
            let step = AISongFlow.next(.init(draft: draft, hasAudio: hasAudio, outputSeconds: seconds,
                                             signedInWithProfile: center.account?.ready == true,
                                             status: status, statusIsFresh: fresh,
                                             deviceHasPlus: center.deviceHasPlus))
            switch step {
            case .refreshStatus:
                status = await center.refresh()
                fresh = true
                continue
            case .alert(let text):
                alert = text
            case .noAnswer:
                alert = AISongText.noAnswer
            case .stop:
                break
            case .signIn:
                guard center.auth != nil else { return }
                afterDismiss = { resumeAfterSignIn(hasAudio: hasAudio, seconds: seconds) }
                present(.signIn)
            case .openJob(let id):
                present(.flow(AISongFlowModel(draft: draft, outputSeconds: seconds, page: .job(id))))
            case .activeElsewhere(let id):
                present(.flow(AISongFlowModel(draft: draft, outputSeconds: seconds, page: .info(id))))
            case .consent:
                present(.flow(AISongFlowModel(draft: draft, outputSeconds: seconds, page: .consent)))
            case .plus:
                present(.flow(AISongFlowModel(draft: draft, outputSeconds: seconds, page: .plus)))
            case .create:
                present(.flow(AISongFlowModel(draft: draft, outputSeconds: seconds, page: .create)))
            }
            return
        }
    }

    private func resumeAfterSignIn(hasAudio: Bool, seconds: Double) {
        guard let auth = center.auth, auth.isSignedIn, !auth.needsProfileSetup else { return }
        center.accountChanged(auth.userId, ready: true)
        checking = true
        Task {
            await advance(hasAudio: hasAudio, seconds: seconds)
            checking = false
        }
    }

    private func present(_ next: Sheet) {
        onWillPresent()
        sheet = next
    }
}

// MARK: - The flow sheet (2.5 to 2.10)

@MainActor
final class AISongFlowModel: ObservableObject, Identifiable {
    enum Page: Equatable {
        case info(UUID), consent, plus, create, job(UUID)
    }

    let id = UUID()
    let draft: RecordingDraft
    let outputSeconds: Double
    @Published var page: Page
    @Published var alert: String?
    @Published var closeRequested = false
    /// The job `submit` returned, shown while the first `get` is on its way.
    var startedJob: AISongJob?
    let runner: AISongCreateRunner
    let center: AISongCenter
    /// False once the sheet has gone away: an attempt that ends later shows and asks nothing.
    private(set) var isPresented = true
    private var observers: [AnyCancellable] = []

    init(draft: RecordingDraft, outputSeconds: Double, page: Page, center: AISongCenter? = nil,
         runner: AISongCreateRunner? = nil) {
        self.draft = draft
        self.outputSeconds = outputSeconds
        self.page = page
        let center = center ?? AISongCenter.shared
        self.center = center
        // A fresh runner, so every presentation of the sheet starts with a new request id (4.11).
        self.runner = runner ?? AISongCreateRunner(AISongCreateRunner.Dependencies(
            export: { format in
                guard let drafts = center.drafts else { throw AISongSourceError.unreadable }
                // Lets a short export finish when the player switches apps (2.9).
                let background = UIApplication.shared.beginBackgroundTask(withName: "AI song audio")
                defer {
                    if background != .invalid { UIApplication.shared.endBackgroundTask(background) }
                }
                return try await AISongSourceAudio.export(draft: draft, drafts: drafts, format: format)
            },
            create: { request in
                guard let account = center.account?.id else { throw AISongError.signedOut }
                return try await center.service.create(request, accountID: account)
            },
            upload: { file, upload in try await center.service.upload(file: file, to: upload) },
            submit: { id in
                guard let account = center.account?.id else { throw AISongError.signedOut }
                return try await center.service.submit(id, accountID: account)
            },
            delete: { id in
                guard let account = center.account?.id else { throw AISongError.signedOut }
                try await center.service.delete(id, accountID: account)
            },
            refreshStatus: { await center.refresh() }))
        // The sheet reads the runner's phase (swipe-to-dismiss is blocked while it runs), so its
        // changes are this model's changes.
        observers.append(self.runner.objectWillChange.sink { [weak self] _ in
            self?.objectWillChange.send()
        })
        observers.append(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)
            .sink { [weak self] _ in self?.runner.noteBackgrounded() })
    }

    /// The sheet went away however it was closed: an export or upload in progress is cancelled
    /// like Cancel does (its reservation is deleted). A job that is already starting carries on
    /// and shows up under AI songs.
    func sheetDisappeared() {
        isPresented = false
        runner.cancel()
    }

    /// "Not now" on the consent page: close, sending nothing.
    func decline() {
        closeRequested = true
    }

    /// The agree button of the consent page (2.6).
    func acceptConsent(version: Int) async throws {
        guard let account = center.account?.id else { throw AISongError.signedOut }
        _ = try await center.service.acceptTerms(version: version, accountID: account)
    }

    /// After consent or the HandStrudel+ page: ask the coordinator again with a fresh status.
    func continueFlow() async {
        let fresh = await center.refresh()
        let step = AISongFlow.next(.init(draft: draft, hasAudio: true, outputSeconds: outputSeconds,
                                         signedInWithProfile: center.account?.ready == true,
                                         status: fresh, statusIsFresh: true, deviceHasPlus: center.deviceHasPlus))
        switch step {
        case .consent: page = .consent
        case .plus: page = .plus
        case .create: page = .create
        case .openJob(let id): page = .job(id)
        case .activeElsewhere(let id): page = .info(id)
        case .alert(let text): alert = text
        case .noAnswer: alert = AISongText.noAnswer
        case .signIn, .stop, .refreshStatus: closeRequested = true
        }
    }
}

struct AISongFlowSheet: View {
    @ObservedObject var model: AISongFlowModel
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.dismiss) private var dismiss
    @Environment(\.studioPalette) private var palette

    var body: some View {
        NavigationStack {
            page
                .navigationBarTitleDisplayMode(.inline)
        }
        .tint(palette.accent)
        // A job that was sent cannot be stopped, and an upload in progress has its own Cancel.
        // The model forwards the runner's changes, so this follows the phase.
        .interactiveDismissDisabled(model.runner.isRunning)
        .onDisappear { model.sheetDisappeared() }
        .alert(AISongText.alertTitle, isPresented: Binding(get: { model.alert != nil },
                                                           set: { if !$0 { model.alert = nil } })) {
            Button("OK", role: .cancel) { dismiss() }
        } message: {
            Text(model.alert ?? "")
        }
        .onChange(of: model.closeRequested) { close in
            if close { dismiss() }
        }
    }

    @ViewBuilder private var page: some View {
        // Pages change by cutting, never sliding (Reduce Motion or not).
        switch model.page {
        case .info(let jobID):
            AISongInfoPage(onSee: { model.page = .job(jobID) }, onClose: { dismiss() })
        case .consent:
            AISongConsentPage(accept: { version in try await model.acceptConsent(version: version) },
                              onAgreed: { Task { await model.continueFlow() } }, onDecline: { model.decline() })
        case .plus:
            AISongPlusPage(onContinue: { Task { await model.continueFlow() } }, onDecline: { dismiss() })
        case .create:
            AISongCreatePage(model: model, onClose: { dismiss() })
        case .job(let jobID):
            AISongJobView(jobID: jobID, initial: model.startedJob, closeTitle: "Done", onClose: { dismiss() })
        }
    }
}

struct AISongInfoPage: View {
    @Environment(\.studioPalette) private var palette
    let onSee: () -> Void
    let onClose: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text(AISongText.alreadyMaking)
                    .font(.body)
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                Button("See it", action: onSee)
                    .buttonStyle(StudioActionStyle())
                    .accessibilityIdentifier("ai-song-see-active")
                Button("Close", action: onClose)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle("AI songs")
    }
}

// MARK: - Consent (2.6)

struct AISongConsentPage: View {
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.studioPalette) private var palette
    /// Records the agreement to this disclosure version (`ai_song_accept_terms`).
    let accept: (Int) async throws -> Void
    let onAgreed: () -> Void
    let onDecline: () -> Void
    @State private var saving = false
    @State private var error: String?

    private var consent: AISongConsent? { center.status?.consent }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(consent?.displayTitle ?? AISongConsent.defaultTitle)
                    .font(.system(.title2, design: .serif).weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                ForEach(Array((consent?.body ?? []).enumerated()), id: \.offset) { _, paragraph in
                    Text(paragraph)
                        .font(.body)
                        .foregroundStyle(palette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                }
                AISongConsentLinks(links: consent?.links ?? [])
                if let error {
                    Text(error)
                        .font(.subheadline)
                        .foregroundStyle(palette.ink)
                        .accessibilityIdentifier("ai-song-consent-error")
                }
                Button(action: agree) {
                    HStack {
                        if saving { ProgressView() }
                        Text(consent?.displayAgree ?? AISongConsent.defaultAgree)
                            .multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .buttonStyle(StudioActionStyle())
                .disabled(saving || consent == nil)
                .accessibilityIdentifier("ai-song-consent-agree")
                Button("Not now", action: onDecline)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .disabled(saving)
                    .accessibilityIdentifier("ai-song-consent-decline")
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle("AI songs")
    }

    private func agree() {
        guard let consent, center.account != nil, !saving else { return }
        saving = true
        error = nil
        Task {
            defer { saving = false }
            do {
                try await accept(consent.version)
                onAgreed()
            } catch AISongError.server(let code, _, _) where code == AISongCode.consentVersion {
                // The text changed meanwhile: show the new one.
                await center.refresh()
            } catch {
                self.error = AISongText.consentSaveFailed
                AISongAnnounce.say(AISongText.consentSaveFailed)
            }
        }
    }
}

struct AISongConsentLinks: View {
    @Environment(\.studioPalette) private var palette
    let links: [AISongConsentLink]

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(links, id: \.self) { link in
                if let url = link.openableURL {
                    Link(destination: url) {
                        HStack {
                            Text(link.label)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 4)
                            Image(systemName: "arrow.up.right.square").accessibilityHidden(true)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isLink)
                    .accessibilityHint("Opens in your browser")
                }
            }
        }
    }
}

// MARK: - HandStrudel+ (2.7)

struct AISongPlusPage: View {
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.studioPalette) private var palette
    let onContinue: () -> Void
    let onDecline: () -> Void
    @State private var showStore = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(AISongText.plusPageTitle)
                    .font(.system(.title2, design: .serif).weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("ai-song-plus-title")
                Text(AISongText.plusFreeUsed(limit: AISongText.memberLimit(center.status?.allowance)))
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("ai-song-plus-free-used")
                Text(AISongText.plusNote(center.status?.copy ?? .fallback, limit: center.status?.allowance?.limit))
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("ai-song-plus-note")
                Button("See HandStrudel+") { showStore = true }
                    .buttonStyle(StudioActionStyle())
                    .disabled(center.storeManager == nil)
                    .accessibilityIdentifier("ai-song-plus-open")
                Button("Not now", action: onDecline)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle("AI songs")
        .sheet(isPresented: $showStore) {
            if let store = center.storeManager {
                AISongStoreSheet(store: store) {
                    showStore = false
                    onContinue()
                }
            }
        }
    }
}

/// The existing store, closed as soon as the device says the player has HandStrudel+.
struct AISongStoreSheet: View {
    @ObservedObject var store: StoreManager
    let onPlus: () -> Void

    var body: some View {
        StoreView(storeManager: store, highlight: .plus)
            .onChange(of: store.hasPlusFeatures) { hasPlus in
                if hasPlus { onPlus() }
            }
    }
}

// MARK: - Create (2.8, 2.9)

struct AISongCreatePage: View {
    @ObservedObject var model: AISongFlowModel
    let onClose: () -> Void
    @ObservedObject private var center = AISongCenter.shared
    @ObservedObject private var runner: AISongCreateRunner
    @Environment(\.studioPalette) private var palette
    @State private var preset: String?
    @State private var ownSelected = false
    @State private var ownText = ""
    @State private var vocals = false
    @State private var inlineError: String?
    @State private var plusLinkError = false
    @State private var showPrivacy = false
    @State private var showStore = false
    @State private var showSignIn = false
    @State private var retriedAfterSignIn = false

    init(model: AISongFlowModel, onClose: @escaping () -> Void) {
        self.model = model
        self.onClose = onClose
        _runner = ObservedObject(wrappedValue: model.runner)
    }

    private var status: AISongStatus? { center.status }
    private var copy: AISongCopy { status?.copy ?? .fallback }
    private var textMin: Int { status?.style?.textMin ?? 3 }
    private var textMax: Int { status?.style?.textMax ?? 120 }

    private var styleChoice: AISongStyleChoice? {
        if ownSelected {
            return AISongStyleRule.validated(ownText, min: textMin, max: textMax).map { .text($0) }
        }
        return preset.map { .preset($0) }
    }

    private var ownTextInvalid: Bool {
        ownSelected && !ownText.isEmpty && AISongStyleRule.validated(ownText, min: textMin, max: textMax) == nil
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                takeLine
                styleSection
                if status?.vocals == true { vocalsSection }
                Text(copy[.createNote])
                    .font(.footnote)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                // The allowance line, or while a free AI song is left, the free note (2.7, 15.12).
                if let line = AISongPlusOffer.decide(status, deviceHasPlus: center.deviceHasPlus)
                    .accountLine(status?.allowance) {
                    Text(line.text)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(palette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier(line.identifier)
                }
                if let inlineError {
                    Text(inlineError)
                        .font(.subheadline)
                        .foregroundStyle(palette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("ai-song-error")
                    if plusLinkError {
                        Button("Open HandStrudel+") { showStore = true }
                            .frame(minHeight: 44)
                    }
                }
                Text(copy[.sendNote])
                    .font(.footnote)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                actionArea
                footer
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle("Make an AI song")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") {
                    if runner.isRunning { runner.cancel() } else { onClose() }
                }
                .disabled(runner.isRunning && !runner.canCancel)
            }
        }
        .onChange(of: preset) { _ in runner.resetAttempt() }
        .onChange(of: ownSelected) { _ in runner.resetAttempt() }
        .onChange(of: vocals) { _ in runner.resetAttempt() }
        .onChange(of: runner.phase) { phase in
            switch phase {
            case .preparing: AISongAnnounce.say("Preparing audio")
            case .uploading: AISongAnnounce.say("Uploading")
            case .starting: AISongAnnounce.say("Starting")
            case .idle: break
            }
        }
        .sheet(isPresented: $showPrivacy) {
            NavigationStack { AISongPrivacyView(onClose: { showPrivacy = false }) }
        }
        .sheet(isPresented: $showStore) {
            if let store = center.storeManager {
                AISongStoreSheet(store: store) { showStore = false }
            }
        }
        .sheet(isPresented: $showSignIn, onDismiss: {
            guard let auth = center.auth, auth.isSignedIn, !auth.needsProfileSetup, !retriedAfterSignIn else { return }
            retriedAfterSignIn = true
            let previous = center.account?.id
            center.accountChanged(auth.userId, ready: true)
            Task {
                if previous != auth.userId {
                    // Another account: its status, consent and allowance are its own, so go
                    // through the flow again instead of sending (2.5).
                    runner.resetAttempt()
                    await model.continueFlow()
                    return
                }
                // 2.15: retry once, with a status answer to send with.
                if await center.refresh() != nil { submit() } else { show(AISongText.noAnswer) }
            }
        }) {
            if let auth = center.auth { SignInView(auth: auth, reason: "Sign in to make AI songs from your takes.") }
        }
    }

    private var takeLine: some View {
        HStack(alignment: .firstTextBaseline) {
            Image(systemName: "film").foregroundStyle(palette.muted).accessibilityHidden(true)
            Text(model.draft.displayTitle)
                .font(.headline)
                .foregroundStyle(palette.ink)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 8)
            Text(AISongText.minutesSeconds(model.outputSeconds))
                .font(.subheadline.monospacedDigit())
                .foregroundStyle(palette.muted)
        }
        .accessibilityElement(children: .combine)
    }

    private var styleSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            AISongSectionLabel(text: "Style")
            AISongChipLayout {
                ForEach(status?.style?.presets ?? []) { item in
                    AISongChip(title: item.label, selected: !ownSelected && preset == item.id) {
                        preset = item.id
                        ownSelected = false
                    }
                    .accessibilityIdentifier("ai-song-style-\(item.id)")
                }
                AISongChip(title: "Your own", selected: ownSelected) {
                    ownSelected = true
                }
                .accessibilityIdentifier("ai-song-style-custom")
            }
            if ownSelected {
                VStack(alignment: .leading, spacing: 6) {
                    TextField(AISongText.stylePlaceholder, text: $ownText)
                        .textFieldStyle(.roundedBorder)
                        .submitLabel(.done)
                        .accessibilityLabel("Describe the style")
                        .accessibilityIdentifier("ai-song-style-text")
                        .onChange(of: ownText) { text in
                            let limited = AISongStyleRule.limited(text, max: textMax)
                            if limited != text { ownText = limited }
                            runner.resetAttempt()
                        }
                    HStack(alignment: .firstTextBaseline) {
                        Text(ownTextInvalid ? AISongText.styleInvalidHint : AISongText.styleHint)
                            .font(.caption)
                            .foregroundStyle(palette.muted)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 8)
                        Text("\(AISongStyleRule.codePoints(ownText))/\(textMax)")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(palette.muted)
                            .accessibilityLabel("\(AISongStyleRule.codePoints(ownText)) of \(textMax) characters")
                    }
                }
            }
        }
        .disabled(runner.isRunning)
    }

    private var vocalsSection: some View {
        VStack(alignment: .leading, spacing: 6) {
            AISongSectionLabel(text: "Vocals")
            Toggle("Add vocals", isOn: $vocals)
                .frame(minHeight: 44)
                .accessibilityHint(copy[.vocalsNote])
                .accessibilityIdentifier("ai-song-vocals-toggle")
            Text(copy[.vocalsNote])
                .font(.caption)
                .foregroundStyle(palette.muted)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityHidden(true)
        }
        .disabled(runner.isRunning)
    }

    @ViewBuilder private var actionArea: some View {
        switch runner.phase {
        case .idle:
            Button("Make AI song", action: submit)
                .buttonStyle(StudioActionStyle())
                .disabled(styleChoice == nil || status?.available != true)
                .opacity(styleChoice == nil ? 0.55 : 1)
                .accessibilityIdentifier("ai-song-create")
        case .preparing:
            progressLine("Preparing audio…")
        case .uploading:
            progressLine("Uploading…")
        case .starting:
            progressLine("Starting…")
        }
    }

    private func progressLine(_ text: String) -> some View {
        HStack(spacing: 10) {
            ProgressView()
            Text(text).foregroundStyle(palette.ink)
        }
        .frame(maxWidth: .infinity, minHeight: 54)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("ai-song-progress")
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(copy[.buttonNote])
                .font(.caption)
                .foregroundStyle(palette.muted)
            Button("Privacy") { showPrivacy = true }
                .font(.caption.weight(.semibold))
                .frame(minWidth: 44, minHeight: 44, alignment: .leading)
                .accessibilityIdentifier("ai-song-privacy")
        }
    }

    private func submit() {
        guard let status, let style = styleChoice, !runner.isRunning else { return }
        inlineError = nil
        plusLinkError = false
        let request = AISongCreateRunner.Request(style: style, instrumental: !(status.vocals && vocals),
                                                 sourceID: model.draft.id, build: AISongClientInfo.build,
                                                 region: AISongClientInfo.region)
        Task {
            let outcome = await runner.run(request, status: status)
            switch outcome {
            case .started(let job):
                model.startedJob = job
                model.page = .job(job.id)
                center.changed()
                // Closed meanwhile (a dismissal while starting): no announcement and no prompt
                // over whatever screen is showing now.
                guard model.isPresented else { return }
                AISongAnnounce.say("Making your AI song")
                PushManager.shared.askAfterMilestone()
            case .failed(let job):
                show(AISongText.failure(job.failure, provider: job.provider))
                center.changed()
            case .error(let text, _):
                show(text)
            case .needsSignIn:
                if !retriedAfterSignIn { showSignIn = true } else { show(AISongText.generic) }
            case .needsConsent:
                model.page = .consent
            case .plusRequired:
                switch AISongPlusOffer.afterPlusRequired(deviceHasPlus: center.deviceHasPlus) {
                case .notLinked:
                    plusLinkError = true
                    show(AISongText.plusNotLinked)
                case .plusPage:
                    // The free AI song was used meanwhile (a stale status, another device):
                    // refresh, then the HandStrudel+ page (2.7). A new attempt after it.
                    runner.resetAttempt()
                    _ = await center.refresh()
                    guard model.isPresented else { return }
                    model.page = .plus
                    AISongAnnounce.say(AISongText.freeUsed)
                }
            case .cancelled:
                break
            }
        }
    }

    private func show(_ text: String) {
        inlineError = text
        AISongAnnounce.say(text)
    }
}

// MARK: - Playing, saving and sharing a version (2.11)

/// Result files live in Caches (never backed up) and can always be downloaded again.
enum AISongFiles {
    static var cacheRoot: URL {
        URL.cachesDirectory.appending(path: "AISongs", directoryHint: .isDirectory)
    }

    static func cacheFolder(jobID: UUID) -> URL {
        cacheRoot.appending(path: jobID.uuidString.lowercased(), directoryHint: .isDirectory)
    }

    static func cacheURL(jobID: UUID, version: AISongVersion) -> URL {
        let ext = version.ext.filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        return cacheFolder(jobID: jobID).appending(path: "v\(version.n).\(ext.isEmpty ? "bin" : ext)")
    }

    /// Removes this AI song's downloaded versions (after a delete, or when the server no longer
    /// knows it).
    static func removeCache(jobID: UUID) {
        try? FileManager.default.removeItem(at: cacheFolder(jobID: jobID))
    }

    /// The version's file on this device: downloaded through a fresh link from `get` unless it
    /// is already in the cache. Links are never stored.
    @MainActor
    static func file(jobID: UUID, version n: Int, center: AISongCenter) async throws -> URL {
        guard let account = center.account?.id else { throw AISongError.signedOut }
        let fresh = try await center.service.get(jobID, accountID: account)
        // Embed versions (15.10) have no file: Suno's player plays them.
        guard let version = fresh.versions.first(where: { $0.n == n }), !version.reported, version.hasFile else {
            throw AISongError.server(code: AISongCode.notFound, message: "", httpStatus: 404)
        }
        let destination = cacheURL(jobID: jobID, version: version)
        if FileManager.default.fileExists(atPath: destination.path) { return destination }
        guard let url = version.url else { throw AISongError.decoding }
        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(),
                                                withIntermediateDirectories: true)
        try await center.service.download(url, to: destination)
        return destination
    }

    /// A copy under the name of 2.1, for the exporter and the share sheet.
    static func namedCopy(of file: URL, name: String) throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appending(path: "AISongShare-\(UUID().uuidString)",
                                                                      directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let copy = folder.appending(path: name)
        try FileManager.default.copyItem(at: file, to: copy)
        return copy
    }

    static func removeCopy(_ url: URL) {
        try? FileManager.default.removeItem(at: url.deletingLastPathComponent())
    }
}

@MainActor
final class AISongPlayer: NSObject, ObservableObject, AVAudioPlayerDelegate {
    @Published private(set) var playing: Int?
    @Published private(set) var loaded: Int?
    @Published private(set) var current: Double = 0
    @Published private(set) var duration: Double = 0
    private var player: AVAudioPlayer?
    private var ticker: Task<Void, Never>?

    override init() {
        super.init()
        // One version plays at a time: a Suno player starting stops this one (and `play` below
        // pauses every Suno player). Posted on the main thread by `SunoEmbedModel`.
        NotificationCenter.default.addObserver(self, selector: #selector(embedStartedPlaying(_:)),
                                               name: .sunoEmbedStartedPlaying, object: nil)
    }

    @objc private func embedStartedPlaying(_ notification: Notification) {
        if playing != nil { pause() }
    }

    func isPlaying(_ n: Int) -> Bool { playing == n }

    func play(_ url: URL, version n: Int) throws {
        // One version plays at a time, Suno's players included.
        SunoEmbedModel.stopAll()
        if loaded == n, let player {
            restoreInstrumentAudio()
            if player.play() { playing = n; startTicker() }
            return
        }
        stop()
        restoreInstrumentAudio()
        let next = try AVAudioPlayer(contentsOf: url)
        next.delegate = self
        next.prepareToPlay()
        guard next.play() else { throw AISongSourceError.unreadable }
        player = next
        loaded = n
        playing = n
        duration = next.duration
        current = 0
        startTicker()
    }

    func pause() {
        player?.pause()
        playing = nil
        ticker?.cancel()
    }

    func stop() {
        player?.stop()
        player = nil
        loaded = nil
        playing = nil
        current = 0
        duration = 0
        ticker?.cancel()
        ticker = nil
    }

    func progress(_ n: Int) -> Double {
        guard loaded == n, duration > 0 else { return 0 }
        return min(1, max(0, current / duration))
    }

    private func startTicker() {
        ticker?.cancel()
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                self.current = self.player?.currentTime ?? 0
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
        }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor in
            self.playing = nil
            self.current = 0
            self.ticker?.cancel()
        }
    }
}

/// The Share button of one version, which a share popover points at in regular width.
struct AISongShareAnchor: Hashable {
    let version: Int
}

struct AISongShareItem: Identifiable {
    let id = UUID()
    let url: URL
    let text: String
    /// A named copy of a downloaded file, removed when the sheet closes; false for a web link.
    var isFileCopy = true
}

// MARK: - The job screen (2.10, 2.11)

struct AISongJobView: View {
    let jobID: UUID
    var initial: AISongJob?
    /// "Done" in the flow sheet; nil when the screen is pushed from the library.
    var closeTitle: String?
    var onClose: (() -> Void)?
    var onChanged: () -> Void = {}

    @ObservedObject private var center = AISongCenter.shared
    @ObservedObject private var push = PushManager.shared
    @StateObject private var player = AISongPlayer()
    @Environment(\.dismiss) private var dismiss
    @Environment(\.studioPalette) private var palette
    @State private var job: AISongJob?
    @State private var failures = 0
    @State private var notFound = false
    @State private var loading: Int?
    @State private var cardErrors: [Int: String] = [:]
    @State private var sharing: AISongShareItem?
    /// Regular width: the share popover of one version, pointing at that version's Share button.
    @State private var shareRequest: ShareRequest?
    @State private var sharedItem: AISongShareItem?
    @State private var sharedVersion: AISongShareAnchor?
    @Environment(\.layoutContext) private var layout
    @State private var exporting: AISongShareItem?
    @State private var reporting = false
    @State private var confirmDelete = false
    @State private var confirmRemove = false
    @State private var toast: String?
    @State private var actionError: String?
    @State private var working = false
    @State private var holdsInstrument = false

    private var shown: AISongJob? { job ?? initial }
    private var copy: AISongCopy { center.status?.copy ?? .fallback }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if notFound {
                    Text(AISongText.error(code: AISongCode.notFound, status: nil) ?? AISongText.generic)
                        .foregroundStyle(palette.ink)
                        .accessibilityIdentifier("ai-song-gone")
                } else if let job = shown {
                    switch job.status {
                    case .queued, .generating, .awaitingUpload:
                        waiting(job)
                    case .ready:
                        result(job)
                    case .failed:
                        failed(job)
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity, minHeight: 120)
                }
                if let actionError {
                    Text(actionError)
                        .font(.subheadline)
                        .foregroundStyle(palette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle(shown?.status == .ready ? "Your AI song" : "AI song")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                if shown?.status == .ready { menu }
            }
            ToolbarItem(placement: .confirmationAction) {
                if let closeTitle, let onClose { Button(closeTitle, action: onClose) }
            }
        }
        .aiSongToast($toast)
        .task(id: jobID) { await watch() }
        .onAppear {
            // Paired with onDisappear, wherever this screen is shown (flow sheet or library).
            if !holdsInstrument {
                holdsInstrument = true
                center.holdInstrument()
            }
        }
        .onDisappear {
            player.stop()
            restoreInstrumentAudio()
            if holdsInstrument {
                holdsInstrument = false
                center.releaseInstrument()
            }
        }
        .sheet(item: $sharing, onDismiss: nil) { item in
            ShareSheet(activityItems: [item.url, item.text])
                .onDisappear { if item.isFileCopy { AISongFiles.removeCopy(item.url) } }
        }
        .anchoredPresentation(to: sharedVersion) { source in
            source.sharePresenter($shareRequest)
        }
        .onChange(of: shareRequest?.id) { id in
            // The share popover closed: the named copy is no longer needed.
            if id == nil, let item = sharedItem {
                if item.isFileCopy { AISongFiles.removeCopy(item.url) }
                sharedItem = nil
                sharedVersion = nil
            }
        }
        .sheet(item: $exporting) { item in
            AISongExporter(url: item.url) { saved in
                exporting = nil
                AISongFiles.removeCopy(item.url)
                if saved { toast = AISongText.saved }
            }
        }
        .sheet(isPresented: $reporting) {
            if let job = shown {
                AISongReportView(job: job) {
                    reporting = false
                    toast = AISongText.reportThanks
                    Task { await reload() }
                }
            }
        }
    }

    private var menu: some View {
        Menu {
            Button { reporting = true } label: { Label("Report a problem", systemImage: "flag") }
                .accessibilityIdentifier("ai-song-report")
            Button(role: .destructive) { confirmDelete = true } label: { Label("Delete AI song", systemImage: "trash") }
                .accessibilityIdentifier("ai-song-delete")
        } label: {
            Image(systemName: "ellipsis.circle")
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .accessibilityLabel("More")
        .accessibilityIdentifier("ai-song-menu")
        // On the button that asks, so on iPad the dialog's popover points at it.
        .confirmationDialog("Delete this AI song?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete AI song", role: .destructive) { delete() }
        } message: {
            Text("Its versions are removed from HandStrudel. Copies you saved or shared stay where you put them. Deleting doesn't give back the AI song it used.")
        }
    }

    // MARK: Waiting

    private func waiting(_ job: AISongJob) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Making your AI song")
                .font(.system(.title2, design: .serif).weight(.semibold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)
            ProgressView()
                .frame(maxWidth: .infinity)
                .accessibilityLabel("Making your AI song")
            Text("\(job.style.display) · \(AISongText.vocalsLine(instrumental: job.instrumental))")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(palette.ink)
            TimelineView(.periodic(from: .now, by: 30)) { context in
                Text((job.createdAt.map { context.date.timeIntervalSince($0) > 300 } ?? false)
                     ? AISongText.longWait : copy[.waitingNote])
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Text(pushAllowed ? AISongText.closeWithPush : AISongText.closeWithoutPush)
                .font(.subheadline)
                .foregroundStyle(palette.muted)
                .fixedSize(horizontal: false, vertical: true)
            if failures >= 3 {
                Text(AISongText.cantCheck)
                    .font(.subheadline)
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let closeTitle, let onClose {
                Button(closeTitle, action: onClose)
                    .buttonStyle(StudioActionStyle())
            }
        }
        .accessibilityIdentifier("ai-song-waiting")
    }

    private var pushAllowed: Bool {
        switch push.authorization {
        case .authorized, .provisional, .ephemeral: return true
        default: return false
        }
    }

    // MARK: Result

    private func draftTitle(_ job: AISongJob) -> String? {
        guard let id = job.source.id else { return nil }
        return center.drafts?.drafts.first { $0.id == id }?.displayTitle
    }

    private func result(_ job: AISongJob) -> some View {
        let labels = AISongLabels(provider: job.provider, copy: copy)
        return VStack(alignment: .leading, spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                Text(labels.label)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .accessibilityIdentifier("ai-song-label")
                Text("\(job.style.label) · \(AISongText.vocalsLine(instrumental: job.instrumental))")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                Text(draftTitle(job).map { "Inspired by your take “\($0)”" } ?? "Inspired by one of your takes")
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            ForEach(job.versions) { version in
                versionCard(job, version, labels: labels)
            }
            Text(copy[.rightsNote])
                .font(.footnote)
                .foregroundStyle(palette.muted)
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    private func versionCard(_ job: AISongJob, _ version: AISongVersion, labels: AISongLabels) -> some View {
        let n = version.n
        return AISongCard {
            // A reported version shows only "Version n" (2.11): never its cover, title or style.
            if version.hasFile || version.reported {
                HStack(alignment: .firstTextBaseline) {
                    Text("Version \(n)")
                        .font(.headline)
                        .foregroundStyle(palette.ink)
                    Spacer(minLength: 8)
                    if let seconds = version.seconds {
                        Text(AISongText.minutesSeconds(seconds))
                            .font(.subheadline.monospacedDigit())
                            .foregroundStyle(palette.muted)
                    }
                }
            } else {
                sunoHeader(version)
            }
            Text(labels.label)
                .font(.caption)
                .foregroundStyle(palette.muted)
                .accessibilityIdentifier("ai-song-version-\(n)-label")
            if version.reported {
                Text(AISongText.reportedVersion)
                    .font(.subheadline)
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
            } else if !version.hasFile {
                sunoPlayer(version, labels: labels)
            } else {
                HStack(spacing: 12) {
                    playButton(job, version)
                    ProgressView(value: player.progress(n))
                        .tint(palette.accent)
                        .accessibilityHidden(true)
                }
                HStack(spacing: 12) {
                    if center.status?.save == true {
                        Button { save(job, version, labels: labels) } label: { Label("Save", systemImage: "square.and.arrow.down") }
                            .buttonStyle(.bordered)
                            .frame(minHeight: 44)
                            .disabled(loading != nil)
                            .accessibilityLabel("Save version \(n)")
                            .accessibilityIdentifier("ai-song-version-\(n)-save")
                    }
                    if center.status?.share == true {
                        Button { share(job, version, labels: labels) } label: { Label("Share", systemImage: "square.and.arrow.up") }
                            .buttonStyle(.bordered)
                            .frame(minHeight: 44)
                            .disabled(loading != nil)
                            .accessibilityLabel("Share version \(n)")
                            .accessibilityIdentifier("ai-song-version-\(n)-share")
                            .popoverAnchorSource(AISongShareAnchor(version: n))
                    }
                }
                if loading == n {
                    Text("Loading…").font(.caption).foregroundStyle(palette.muted)
                }
                if let error = cardErrors[n] {
                    Text(error).font(.subheadline).foregroundStyle(palette.ink)
                }
            }
        }
    }

    // MARK: Suno versions (15.10, 15.11)

    /// Cover art, title, style and length, drawn by the app around Suno's player.
    private func sunoHeader(_ version: AISongVersion) -> some View {
        let n = version.n
        let parts: [String?] = ["Version \(n)", version.seconds.map { AISongText.minutesSeconds($0) }]
        let meta = parts.compactMap { $0 }
        return HStack(alignment: .top, spacing: 12) {
            AISongCoverArt(url: version.coverImageURL, size: 64)
            VStack(alignment: .leading, spacing: 3) {
                Text(version.title ?? "Version \(n)")
                    .font(.headline)
                    .foregroundStyle(palette.ink)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("ai-song-version-\(n)-title")
                if let style = version.style {
                    Text(style)
                        .font(.subheadline)
                        .foregroundStyle(palette.muted)
                        .lineLimit(2)
                        .accessibilityIdentifier("ai-song-version-\(n)-style")
                }
                Text(meta.joined(separator: " · "))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(palette.muted)
            }
            Spacer(minLength: 0)
        }
    }

    /// Suno's player, or the "can't play" line when this build can't use the version. Nothing
    /// here needs a file: Save is not offered, and Share sends the song's page on suno.com.
    @ViewBuilder
    private func sunoPlayer(_ version: AISongVersion, labels: AISongLabels) -> some View {
        let n = version.n
        if let embed = version.playback.embedURL {
            SunoEmbedPlayer(embedURL: embed, title: version.title ?? "Version \(n)",
                            identifier: "ai-song-version-\(n)-embed")
                .id(embed)
            HStack(spacing: 12) {
                Text(AISongText.playsFromSuno)
                    .font(.caption)
                    .foregroundStyle(palette.muted)
                    .accessibilityIdentifier("ai-song-version-\(n)-plays-from-suno")
                Spacer(minLength: 8)
                if center.status?.share == true, let songURL = version.songURL {
                    Button {
                        present(AISongShareItem(url: songURL, text: labels.shareText, isFileCopy: false), version: n)
                    } label: {
                        Label("Share", systemImage: "square.and.arrow.up")
                    }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityLabel("Share version \(n)")
                    .accessibilityIdentifier("ai-song-version-\(n)-share")
                    .popoverAnchorSource(AISongShareAnchor(version: n))
                }
            }
        } else {
            Text(AISongText.cannotPlay)
                .font(.subheadline)
                .foregroundStyle(palette.ink)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("ai-song-version-\(n)-unavailable")
        }
    }

    private func playButton(_ job: AISongJob, _ version: AISongVersion) -> some View {
        let n = version.n
        let isPlaying = player.isPlaying(n)
        let total = player.loaded == n ? player.duration : (version.seconds ?? 0)
        return Button {
            if isPlaying { player.pause() } else { play(job, version) }
        } label: {
            ZStack {
                Circle().fill(palette.accent)
                if loading == n {
                    ProgressView().tint(palette.onAccent)
                } else {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(palette.onAccent)
                }
            }
            .frame(width: 44, height: 44)
        }
        .buttonStyle(.plain)
        .disabled(loading != nil && loading != n)
        .accessibilityLabel(isPlaying ? "Pause version \(n)" : "Play version \(n)")
        .accessibilityValue("\(AISongText.minutesSeconds(player.loaded == n ? player.current : 0)) of \(AISongText.minutesSeconds(total))")
        .accessibilityIdentifier("ai-song-version-\(n)-play")
    }

    private func localFile(_ job: AISongJob, _ version: AISongVersion) async -> URL? {
        let n = version.n
        loading = n
        cardErrors[n] = nil
        defer { loading = nil }
        do {
            return try await AISongFiles.file(jobID: job.id, version: n, center: center)
        } catch {
            cardErrors[n] = AISongText.downloadFailed
            AISongAnnounce.say(AISongText.downloadFailed)
            return nil
        }
    }

    private func play(_ job: AISongJob, _ version: AISongVersion) {
        guard loading == nil else { return }
        if player.loaded == version.n, (try? player.play(AISongFiles.cacheURL(jobID: job.id, version: version),
                                                          version: version.n)) != nil {
            return
        }
        Task {
            guard let file = await localFile(job, version) else { return }
            do { try player.play(file, version: version.n) } catch {
                cardErrors[version.n] = AISongText.downloadFailed
            }
        }
    }

    private func save(_ job: AISongJob, _ version: AISongVersion, labels: AISongLabels) {
        guard loading == nil else { return }
        Task {
            guard let file = await localFile(job, version) else { return }
            let name = labels.fileName(styleLabel: job.style.label, version: version.n, ext: version.ext)
            guard let copy = try? AISongFiles.namedCopy(of: file, name: name) else {
                cardErrors[version.n] = AISongText.downloadFailed
                return
            }
            exporting = AISongShareItem(url: copy, text: labels.shareText)
        }
    }

    private func share(_ job: AISongJob, _ version: AISongVersion, labels: AISongLabels) {
        guard loading == nil else { return }
        Task {
            guard let file = await localFile(job, version) else { return }
            let name = labels.fileName(styleLabel: job.style.label, version: version.n, ext: version.ext)
            guard let copy = try? AISongFiles.namedCopy(of: file, name: name) else {
                cardErrors[version.n] = AISongText.downloadFailed
                return
            }
            present(AISongShareItem(url: copy, text: labels.shareText), version: version.n)
        }
    }

    /// Compact: the share sheet. Regular: a popover pointing at that version's Share button.
    private func present(_ item: AISongShareItem, version n: Int) {
        if layout.isRegular {
            sharedItem = item
            sharedVersion = AISongShareAnchor(version: n)
            shareRequest = ShareRequest(items: [item.url, item.text])
        } else {
            sharing = item
        }
    }

    // MARK: Failed

    private func failed(_ job: AISongJob) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("This AI song didn't work")
                .font(.system(.title2, design: .serif).weight(.semibold))
                .foregroundStyle(palette.ink)
                .accessibilityAddTraits(.isHeader)
            Text(AISongText.failure(job.failure, provider: job.provider))
                .foregroundStyle(palette.ink)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("ai-song-failure")
            if center.status?.available == true,
               let line = AISongPlusOffer.decide(center.status, deviceHasPlus: center.deviceHasPlus)
                .accountLine(center.status?.allowance) {
                Text(line.text)
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier(line.identifier)
            }
            Button("Remove", role: .destructive) { confirmRemove = true }
                .frame(minHeight: 44)
                .disabled(working)
                .accessibilityIdentifier("ai-song-remove")
                .confirmationDialog("Remove this from your AI songs?", isPresented: $confirmRemove, titleVisibility: .visible) {
                    Button("Remove", role: .destructive) { delete() }
                }
        }
    }

    // MARK: Server

    private func reload() async {
        guard let account = center.account?.id else { return }
        if let fresh = try? await center.service.get(jobID, accountID: account) { job = fresh }
    }

    /// Calls `get` every `poll_seconds` while the job is being made; doubles the wait after a
    /// failed call (up to 30 s); stops when it's ready or failed, or the screen goes away.
    private func watch() async {
        guard let account = center.account?.id else { return }
        var wait = center.status?.pollInterval ?? 5
        while !Task.isCancelled {
            do {
                let before = shown?.status
                let fresh = try await center.service.get(jobID, accountID: account)
                job = fresh
                failures = 0
                if before != fresh.status {
                    if fresh.status == .ready && before != nil { AISongAnnounce.say("Your AI song is ready") }
                    if fresh.status == .failed && before != nil { AISongAnnounce.say("This AI song didn't work") }
                }
                if !fresh.status.isActive {
                    if before?.isActive == true {
                        center.changed()
                        onChanged()
                    }
                    return
                }
                wait = center.status?.pollInterval ?? 5
            } catch AISongError.server(let code, _, _) where code == AISongCode.notFound {
                notFound = true
                AISongFiles.removeCache(jobID: jobID)
                onChanged()
                return
            } catch is CancellationError {
                return
            } catch {
                failures += 1
                wait = min(30, wait * 2)
            }
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
        }
    }

    private func delete() {
        guard let account = center.account?.id, !working else { return }
        working = true
        actionError = nil
        Task {
            defer { working = false }
            do {
                try await center.service.delete(jobID, accountID: account)
                player.stop()
                // "Its versions are removed from HandStrudel": the downloaded copies too.
                AISongFiles.removeCache(jobID: jobID)
                center.changed()
                onChanged()
                if let onClose { onClose() } else { dismiss() }
            } catch AISongError.server(let code, let message, _) {
                actionError = AISongText.error(code: code, message: message, status: center.status) ?? AISongText.generic
            } catch {
                actionError = AISongText.generic
            }
            if let actionError { AISongAnnounce.say(actionError) }
        }
    }
}

// MARK: - Report (2.14)

struct AISongReportView: View {
    struct Reason: Identifiable {
        let value: String
        let text: String
        var id: String { value }
    }

    static let reasons: [Reason] = [
        Reason(value: "offensive", text: "It's offensive or inappropriate"),
        Reason(value: "copies_existing", text: "It sounds like an existing song"),
        Reason(value: "voice", text: "It uses someone's voice"),
        Reason(value: "other", text: "Something else"),
    ]

    /// The server's limit (4.6 `report`), counted the way it counts: in Unicode code points.
    static let noteMax = 300

    /// The note as it may be typed: at most `noteMax` code points and no U+0000, which the server
    /// refuses.
    static func limitedNote(_ text: String) -> String {
        var cleaned = text
        if cleaned.unicodeScalars.contains("\u{0}") {
            var view = String.UnicodeScalarView()
            view.append(contentsOf: cleaned.unicodeScalars.filter { $0 != "\u{0}" })
            cleaned = String(view)
        }
        return AISongStyleRule.limited(cleaned, max: noteMax)
    }

    let job: AISongJob
    let onSent: () -> Void
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.dismiss) private var dismiss
    @State private var version: Int
    @State private var reason: String?
    @State private var note = ""
    @State private var sending = false
    @State private var error: String?

    init(job: AISongJob, onSent: @escaping () -> Void) {
        self.job = job
        self.onSent = onSent
        _version = State(initialValue: job.versions.first?.n ?? 1)
    }

    var body: some View {
        NavigationStack {
            Form {
                if job.versions.count > 1 {
                    Section {
                        Picker("Version", selection: $version) {
                            ForEach(job.versions) { item in
                                Text("Version \(item.n)").tag(item.n)
                            }
                        }
                        .pickerStyle(.segmented)
                    }
                }
                Section("What's wrong?") {
                    ForEach(Self.reasons) { item in
                        Button {
                            reason = item.value
                        } label: {
                            HStack {
                                Text(item.text).foregroundStyle(.primary)
                                Spacer()
                                if reason == item.value {
                                    Image(systemName: "checkmark").accessibilityHidden(true)
                                }
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .accessibilityAddTraits(reason == item.value ? [.isSelected] : [])
                        .accessibilityIdentifier("ai-song-report-\(item.value)")
                    }
                }
                Section {
                    TextField("Add a note (optional)", text: $note, axis: .vertical)
                        .lineLimit(1...5)
                        .onChange(of: note) { text in
                            let limited = Self.limitedNote(text)
                            if limited != text { note = limited }
                        }
                } footer: {
                    Text("\(AISongStyleRule.codePoints(note))/\(Self.noteMax)")
                        .accessibilityLabel("\(AISongStyleRule.codePoints(note)) of \(Self.noteMax) characters")
                }
                if let error {
                    Section { Text(error) }
                }
                Section {
                    Button(action: send) {
                        HStack {
                            if sending { ProgressView() }
                            Text("Send report")
                        }
                        .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .disabled(reason == nil || sending)
                    .accessibilityIdentifier("ai-song-report-send")
                }
            }
            .navigationTitle("Report a problem")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
    }

    private func send() {
        guard let reason, let account = center.account?.id, !sending else { return }
        sending = true
        error = nil
        let trimmed = note.trimmingCharacters(in: .whitespacesAndNewlines)
        Task {
            defer { sending = false }
            do {
                try await center.service.report(job.id, version: version, reason: reason,
                                                note: trimmed.isEmpty ? nil : trimmed, accountID: account)
                onSent()
            } catch AISongError.server(let code, let message, _) {
                error = AISongText.error(code: code, message: message, status: center.status) ?? AISongText.generic
            } catch {
                self.error = AISongText.generic
            }
            if let error { AISongAnnounce.say(error) }
        }
    }
}

// MARK: - Privacy (2.13)

struct AISongPrivacyView: View {
    var onClose: (() -> Void)?
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.dismiss) private var dismiss
    @Environment(\.studioPalette) private var palette
    @State private var confirm = false
    @State private var working = false
    @State private var error: String?

    private var consent: AISongConsent? { center.status?.consent }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text(consent?.displayTitle ?? AISongConsent.defaultTitle)
                    .font(.system(.title3, design: .serif).weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .accessibilityAddTraits(.isHeader)
                ForEach(Array((consent?.body ?? []).enumerated()), id: \.offset) { _, paragraph in
                    Text(paragraph)
                        .foregroundStyle(palette.ink)
                        .fixedSize(horizontal: false, vertical: true)
                }
                AISongConsentLinks(links: consent?.links ?? [])
                if let consent, consent.accepted {
                    if let date = consent.acceptedAt {
                        Text("You agreed on \(AISongText.mediumDate(date)).")
                            .font(.subheadline)
                            .foregroundStyle(palette.muted)
                    }
                    Button("Withdraw permission", role: .destructive) { confirm = true }
                        .frame(minHeight: 44)
                        .disabled(working || center.account == nil)
                        .accessibilityIdentifier("ai-song-withdraw")
                        .confirmationDialog("Withdraw permission?", isPresented: $confirm, titleVisibility: .visible) {
                            Button("Withdraw permission", role: .destructive) { withdraw() }
                        } message: {
                            Text("You'll be asked again before your next AI song. An AI song that hasn't been sent yet is stopped. AI songs you already made stay in your library until you delete them. Audio already sent to Suno can't be recalled.")
                        }
                }
                if let error {
                    Text(error).font(.subheadline).foregroundStyle(palette.ink)
                }
            }
            .padding(20)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .background(palette.background.ignoresSafeArea())
        .navigationTitle("AI songs and privacy")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                if let onClose { Button("Done", action: onClose) }
            }
        }
    }

    private func withdraw() {
        guard let account = center.account?.id, !working else { return }
        working = true
        error = nil
        Task {
            defer { working = false }
            do {
                try await center.service.withdrawConsent(accountID: account)
                await center.refresh()
                if let onClose { onClose() } else { dismiss() }
            } catch {
                self.error = AISongText.generic
                AISongAnnounce.say(AISongText.generic)
            }
        }
    }
}

// MARK: - The library (2.12)

struct AISongLibraryView: View {
    @ObservedObject private var center = AISongCenter.shared
    @Environment(\.dismiss) private var dismiss
    @Environment(\.studioPalette) private var palette
    @State private var jobs: [AISongJob] = []
    @State private var next: String?
    @State private var loaded = false
    @State private var failed = false
    @State private var loadingMore = false
    @State private var holdsInstrument = false

    private var copy: AISongCopy { center.status?.copy ?? .fallback }
    private var activeKey: String {
        jobs.filter { $0.status.isActive }.map { $0.id.uuidString }.joined(separator: ",")
    }

    var body: some View {
        NavigationStack {
            List {
                if center.status?.available == true,
                   let line = AISongPlusOffer.decide(center.status, deviceHasPlus: center.deviceHasPlus)
                    .accountLine(center.status?.allowance) {
                    Section {
                        Text(line.text)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(palette.ink)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier(line.identifier)
                    }
                    .listRowBackground(palette.surface)
                }
                Section {
                    rows
                } header: {
                    AISongSectionLabel(text: "Your AI songs")
                }
                .listRowBackground(palette.surface)
                Section {
                    NavigationLink {
                        AISongPrivacyView()
                    } label: {
                        Text("Privacy").frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("ai-song-privacy")
                }
                .listRowBackground(palette.surface)
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(palette.background.ignoresSafeArea())
            .refreshable { await reload() }
            .navigationTitle("AI songs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .task { await reload() }
            .task(id: activeKey) { await pollActive() }
        }
        .tint(palette.accent)
        .onAppear {
            if !holdsInstrument {
                holdsInstrument = true
                center.holdInstrument()
            }
        }
        .onDisappear {
            if holdsInstrument {
                holdsInstrument = false
                center.releaseInstrument()
            }
        }
    }

    @ViewBuilder private var rows: some View {
        if !loaded {
            ProgressView()
                .frame(maxWidth: .infinity, minHeight: 60)
        } else if failed && jobs.isEmpty {
            Text(AISongText.libraryFailed)
                .foregroundStyle(palette.ink)
                .accessibilityIdentifier("ai-song-library-failed")
        } else if jobs.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                Text(AISongText.libraryEmpty).font(.headline).foregroundStyle(palette.ink)
                if center.status?.available == true {
                    Text(AISongText.libraryEmptyHint).font(.subheadline).foregroundStyle(palette.muted)
                }
            }
            .padding(.vertical, 6)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("ai-song-library-empty")
        } else {
            ForEach(jobs) { job in
                NavigationLink {
                    AISongJobView(jobID: job.id, initial: job, onChanged: { Task { await reload() } })
                } label: {
                    row(job)
                }
                .accessibilityIdentifier("ai-song-library-row-\(job.id.uuidString.lowercased())")
                .onAppear {
                    if job.id == jobs.last?.id { Task { await loadMore() } }
                }
            }
            if loadingMore {
                ProgressView().frame(maxWidth: .infinity)
            }
        }
    }

    private func row(_ job: AISongJob) -> some View {
        let draftTitle = job.source.id.flatMap { id in center.drafts?.drafts.first { $0.id == id }?.displayTitle }
        // A Suno song shows its cover (15.11); the 1.0.2 rows stay as they were.
        let cover = job.versions.first { !$0.reported && $0.coverImageURL != nil }?.coverImageURL
        let isSuno = job.versions.contains { !$0.hasFile }
        return HStack(alignment: isSuno ? .center : .firstTextBaseline, spacing: 10) {
            if isSuno {
                AISongCoverArt(url: cover, size: 44)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(job.style.display + (draftTitle.map { " · \($0)" } ?? ""))
                    .font(.headline)
                    .foregroundStyle(palette.ink)
                    .lineLimit(dynamicLines)
                Text(AISongText.rowSubtitle(job, copy: copy))
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("ai-song-library-row-\(job.id.uuidString.lowercased())-label")
            }
            Spacer(minLength: 6)
            if let createdAt = job.createdAt {
                Text(createdAt.formatted(date: .abbreviated, time: .omitted))
                    .font(.caption)
                    .foregroundStyle(palette.muted)
            }
        }
        .padding(.vertical, 4)
    }

    private var dynamicLines: Int? { 2 }

    /// No URLs are kept from `list` or polling.
    private func withoutLinks(_ job: AISongJob) -> AISongJob {
        var copy = job
        copy.versions = job.versions.map { version in
            var stripped = version
            stripped.url = nil
            stripped.urlExpiresAt = nil
            return stripped
        }
        return copy
    }

    private func reload() async {
        guard let account = center.account?.id else {
            failed = true
            loaded = true
            return
        }
        do {
            let page = try await center.service.list(before: nil, limit: 20, accountID: account)
            jobs = page.jobs.map(withoutLinks)
            next = page.next
            failed = false
        } catch {
            failed = true
        }
        loaded = true
    }

    private func loadMore() async {
        guard let cursor = next, !loadingMore, let account = center.account?.id else { return }
        loadingMore = true
        defer { loadingMore = false }
        guard let page = try? await center.service.list(before: cursor, limit: 20, accountID: account) else { return }
        let known = Set(jobs.map(\.id))
        jobs += page.jobs.filter { !known.contains($0.id) }.map(withoutLinks)
        next = page.next
    }

    /// While the library is open and a row is being made, check on it as the job screen does.
    private func pollActive() async {
        let ids = jobs.filter { $0.status.isActive }.map(\.id)
        guard !ids.isEmpty, let account = center.account?.id else { return }
        var wait = center.status?.pollInterval ?? 5
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            if Task.isCancelled { return }
            var anyFailed = false
            var finished = false
            for id in ids {
                do {
                    let fresh = try await center.service.get(id, accountID: account)
                    if let index = jobs.firstIndex(where: { $0.id == id }) {
                        jobs[index] = withoutLinks(fresh)
                        if !fresh.status.isActive { finished = true }
                    }
                } catch {
                    anyFailed = true
                }
            }
            if finished { center.changed() }
            wait = anyFailed ? min(30, wait * 2) : (center.status?.pollInterval ?? 5)
        }
    }
}
