import SwiftUI

/// What the owner's post sheet shows (docs/listen.md 3.2).
enum ListenPostSheetState: Equatable {
    case loading
    case failed
    /// Nobody is signed in, so there is no owner to load the post for.
    case signedOut
    /// Play-alongs carry another creator's backing and are never tracks.
    case playAlong
    /// The creator turned the account setting off, so none of their posts is in Listen.
    case accountOff
    /// On means `listen_excluded = false`.
    case toggle(included: Bool)

    /// `includePosts` is the account setting; a creator who never changed it is included (true).
    static func resolve(post: ListenPostState, includePosts: Bool = true) -> ListenPostSheetState {
        if post.isPlayAlong { return .playAlong }
        if !includePosts { return .accountOff }
        return .toggle(included: !post.excluded)
    }
}

/// "Listen" from the owner's post menu: include or leave out this one post. It loads its own
/// state when it opens.
struct ListenPostSheet: View {
    @Environment(\.dismiss) private var dismiss
    let video: Video
    @ObservedObject var auth: AuthManager
    let service: ListenServicing
    @State private var state: ListenPostSheetState = .loading
    @State private var saving = false
    @State private var saveFailed = false

    var body: some View {
        NavigationStack {
            Form {
                switch state {
                case .loading:
                    Section {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Loading")
                        }
                    }
                case .failed:
                    Section {
                        Text(ListenText.errorBody)
                        Button(ListenText.tryAgain) { Task { await load() } }
                    }
                case .signedOut:
                    Section {
                        Text(ListenText.settingsSignedOut)
                    }
                case .playAlong:
                    Section {
                        Text(ListenText.postPlayAlong)
                    }
                case .accountOff:
                    Section {
                        Text(ListenText.postAccountOff)
                        NavigationLink(ListenText.openSettings) {
                            ListenSettingsForm(auth: auth, service: service) { _ in
                                Task { await load() }
                            }
                        }
                    }
                case .toggle(let included):
                    Section {
                        Toggle(ListenText.postToggle, isOn: Binding(get: { included }, set: { change($0) }))
                            .disabled(saving)
                            .accessibilityIdentifier("listen-post-toggle")
                    }
                }
            }
            .navigationTitle(ListenText.postMenuItem)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .alert(ListenText.saveFailed, isPresented: $saveFailed) {
                Button("OK", role: .cancel) {}
            }
            .task { await load() }
        }
        .presentationDetents([.medium, .large])
    }

    private func load() async {
        guard let user = auth.userId else {
            state = .signedOut
            return
        }
        do {
            let post = try await service.postState(video: video.id)
            let include = try await service.includePosts(user: user)
            state = ListenPostSheetState.resolve(post: post, includePosts: include)
        } catch {
            if !Task.isCancelled { state = .failed }
        }
    }

    /// PATCHes `listen_excluded`; a failure (or 0 rows changed) shows "Couldn't save" and reverts.
    private func change(_ included: Bool) {
        guard case .toggle(let previous) = state, !saving, previous != included else { return }
        state = .toggle(included: included)
        saving = true
        Task {
            defer { saving = false }
            do {
                try await service.setPostIncluded(included, video: video.id)
            } catch {
                state = .toggle(included: previous)
                saveFailed = true
            }
        }
    }
}
