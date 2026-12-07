import SwiftUI

/// Account settings → Listen (docs/listen.md 3.2): "Include my posts in Listen", on until the
/// creator turns it off (no `listen_preferences` row means included). Built like `NotificationSettingsView`.
struct ListenSettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var auth: AuthManager
    let service: ListenServicing

    var body: some View {
        NavigationStack {
            ListenSettingsForm(auth: auth, service: service)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
                }
        }
    }
}

struct ListenSettingsForm: View {
    @ObservedObject var auth: AuthManager
    let service: ListenServicing
    /// Called after the setting was saved.
    var onChange: ((Bool) -> Void)? = nil
    /// Included by default: a creator with no saved setting is in Listen.
    @State private var include = true
    @State private var loaded = false
    @State private var alert: String?
    @State private var saveTask: Task<Void, Never>?
    @State private var signIn = false

    var body: some View {
        Form {
            if auth.isSignedIn {
                Section {
                    Toggle(ListenText.settingsToggle, isOn: Binding(get: { include }, set: { save($0) }))
                        .disabled(!loaded)
                        .accessibilityIdentifier("listen-settings-toggle")
                } footer: {
                    Text(ListenText.settingsFooter)
                }
            } else {
                Section {
                    Text(ListenText.settingsSignedOut)
                    Button(ListenText.signIn) { signIn = true }
                }
            }
        }
        .navigationTitle(ListenText.settingsTitle)
        .navigationBarTitleDisplayMode(.inline)
        .alert(alert ?? ListenText.saveFailed, isPresented: Binding(get: { alert != nil }, set: { if !$0 { alert = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(ListenText.errorBody)
        }
        .task(id: auth.userId) { await load() }
        .sheet(isPresented: $signIn) { SignInView(auth: auth, reason: ListenText.settingsSignedOut) }
    }

    private func load() async {
        loaded = false
        guard let user = auth.userId else { return }
        do {
            include = try await service.includePosts(user: user)
            loaded = true
        } catch {
            if !Task.isCancelled { alert = "Couldn't load your Listen setting" }
        }
    }

    /// Upserts `listen_preferences` with `{include_posts}` only; a failure reverts the toggle.
    private func save(_ value: Bool) {
        let previous = include
        include = value
        saveTask?.cancel()
        saveTask = Task {
            do {
                try await service.setIncludePosts(value)
                onChange?(value)
            } catch {
                guard !Task.isCancelled else { return }
                include = previous
                alert = ListenText.saveFailed
            }
        }
    }
}
