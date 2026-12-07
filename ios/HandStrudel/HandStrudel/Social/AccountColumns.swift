import SwiftUI

// Owner: social. The columns of the Account tab and its settings list in regular width (section 3.1).
// Registered in the project by the iPad foundation and empty until its owner fills it: docs/ipad-native.md.

/// One entry of Account settings. The same array is drawn as the gear menu in compact width and as the
/// settings list in regular width, so an item cannot exist in one and be missing from the other.
struct AccountSettingsItem: Identifiable {
    enum Action {
        case perform(() -> Void)
        case open(URL)
    }

    /// The row's accessibility identifier.
    let id: String
    let title: String
    let systemImage: String?
    var destructive = false
    /// Drawn in the menu's trailing section (review, help).
    var trailingSection = false
    let action: Action
}

enum AccountSettings {
    /// What each item does; the screen that shows the items supplies them.
    struct Handlers {
        var appearance: () -> Void = {}
        var analytics: () -> Void = {}
        var notifications: () -> Void = {}
        var store: () -> Void = {}
        var blocked: () -> Void = {}
        var signOut: () -> Void = {}
        var delete: () -> Void = {}
        var moderation: () -> Void = {}
        var listen: () -> Void = {}
    }

    static let signOutID = "account-sign-out"
    static let deleteID = "account-delete"
    /// Kept from the Listen settings row (`ListenSettingsRow`), which UI tests look for.
    static let listenID = "listen-settings-row"

    /// The items, in today's gear-menu order. `regular` adds Store after Notifications (compact reaches the
    /// Store as it does today) and moves Sign out and Delete account to the end, in that order. `listen` adds the
    /// Listen settings row after Notifications, where the gear menu has it (`ListenHooks.showsSettingsRow`).
    static func items(signedIn: Bool, moderator: Bool, regular: Bool, listen: Bool = false,
                      handlers: Handlers) -> [AccountSettingsItem] {
        var items: [AccountSettingsItem] = [
            .init(id: "account-appearance", title: "Appearance", systemImage: "paintpalette",
                  action: .perform(handlers.appearance)),
            .init(id: "account-analytics", title: "Usage Analytics", systemImage: "chart.bar",
                  action: .perform(handlers.analytics)),
            .init(id: "account-notifications", title: "Notifications", systemImage: "bell",
                  action: .perform(handlers.notifications)),
        ]
        if listen {
            items.append(.init(id: listenID, title: ListenText.settingsRow, systemImage: "headphones",
                               action: .perform(handlers.listen)))
        }
        if regular {
            items.append(.init(id: "account-store", title: "Store", systemImage: "bag", action: .perform(handlers.store)))
        }
        if signedIn {
            items += [
                .init(id: "account-blocked", title: "Blocked users", systemImage: nil, action: .perform(handlers.blocked)),
                .init(id: signOutID, title: "Sign out", systemImage: nil, action: .perform(handlers.signOut)),
                .init(id: deleteID, title: "Delete account…", systemImage: nil, destructive: true,
                      action: .perform(handlers.delete)),
            ]
        }
        if signedIn && moderator {
            items.append(.init(id: "profile-moderation", title: "Moderation", systemImage: "shield.lefthalf.filled",
                               action: .perform(handlers.moderation)))
        }
        items += [
            .init(id: "account-guidelines", title: "Community Guidelines", systemImage: nil,
                  action: .open(SocialConfig.guidelinesURL)),
            .init(id: "account-terms", title: "Terms of Use", systemImage: nil, action: .open(SocialConfig.termsURL)),
            .init(id: "account-review", title: "Write an App Store review", systemImage: "star", trailingSection: true,
                  action: .open(SocialConfig.reviewURL)),
            .init(id: "account-help", title: "Get help", systemImage: "questionmark.circle", trailingSection: true,
                  action: .open(SocialConfig.supportURL)),
        ]
        return regular ? listOrder(items) : items
    }

    /// The list's order: the menu's, except that Sign out and then Delete account come last.
    static func listOrder(_ items: [AccountSettingsItem]) -> [AccountSettingsItem] {
        let last = [signOutID, deleteID]
        return items.filter { !last.contains($0.id) }
            + last.compactMap { id in items.first { $0.id == id } }
    }
}

/// Compact: the items as today's gear menu, in the same sections and order.
struct AccountSettingsMenuItems: View {
    let items: [AccountSettingsItem]

    var body: some View {
        ForEach(items.filter { !$0.trailingSection }) { entry($0) }
        Section {
            ForEach(items.filter(\.trailingSection)) { entry($0) }
        }
    }

    @ViewBuilder
    private func entry(_ item: AccountSettingsItem) -> some View {
        switch item.action {
        case .perform(let perform):
            if let image = item.systemImage {
                Button(item.title, systemImage: image, role: item.destructive ? .destructive : nil, action: perform)
                    .accessibilityIdentifier(item.id)
            } else {
                Button(item.title, role: item.destructive ? .destructive : nil, action: perform)
                    .accessibilityIdentifier(item.id)
            }
        case .open(let url):
            if let image = item.systemImage {
                Link(destination: url) { Label(item.title, systemImage: image) }
            } else {
                Link(item.title, destination: url)
            }
        }
    }
}

/// Regular width: the same items as rows under the heading "Account settings".
struct AccountSettingsList: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.openURL) private var openURL
    let items: [AccountSettingsItem]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Account settings")
                .font(.headline)
                .accessibilityAddTraits(.isHeader)
            VStack(spacing: 0) {
                ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                    if index > 0 { Divider().padding(.leading, 50) }
                    row(item)
                }
            }
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(palette.border).allowsHitTesting(false) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("account-settings-list")
    }

    private func row(_ item: AccountSettingsItem) -> some View {
        Button {
            switch item.action {
            case .perform(let perform): perform()
            case .open(let url): openURL(url)
            }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: item.systemImage ?? fallbackImage(item))
                    .font(.body.weight(.medium))
                    .frame(width: 24)
                    .foregroundStyle(item.destructive ? Color.red : palette.accent)
                    .accessibilityHidden(true)
                Text(item.title)
                    .foregroundStyle(item.destructive ? Color.red : palette.ink)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: isLink(item) ? "arrow.up.right" : "chevron.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(palette.muted)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .hoverHighlight()
        .accessibilityLabel(item.title)
        .accessibilityIdentifier(item.id)
        .popoverAnchorSource(item.id)
    }

    private func isLink(_ item: AccountSettingsItem) -> Bool {
        if case .open = item.action { return true }
        return false
    }

    /// The menu has no icons for these; the list gives every row one so the titles line up.
    private func fallbackImage(_ item: AccountSettingsItem) -> String {
        switch item.id {
        case "account-blocked": return "hand.raised"
        case AccountSettings.signOutID: return "rectangle.portrait.and.arrow.right"
        case AccountSettings.deleteID: return "trash"
        case "account-guidelines": return "person.2"
        case "account-terms": return "doc.text"
        default: return "circle"
        }
    }
}
