import Combine
import SwiftUI
import UIKit

// Owner: home (written by the foundation). The signatures are fixed by docs/ipad-native.md, section 4.4,
// because stage and social call them; home changes what is behind them.

extension View {
    /// A highlight under the pointer, in the given shape. It sets only the hover shape and never a plain
    /// `.contentShape`, which would change hit testing.
    func hoverHighlight<S: Shape>(_ shape: S = RoundedRectangle(cornerRadius: 10)) -> some View {
        contentShape(.hoverEffect, shape).hoverEffect(HoverEffect.highlight)
    }

    /// The control lifts towards the pointer.
    func hoverLift() -> some View {
        hoverEffect(HoverEffect.lift)
    }

    /// Adds the context menu only in regular width.
    func regularContextMenu<M: View>(@ViewBuilder _ menu: @escaping () -> M) -> some View {
        modifier(RegularContextMenu(menu: menu))
    }

    /// A hidden button with an unmodified-key shortcut that follows the plain-key rule (section 1.8): it is
    /// off when `enabled` is false, when a text field has focus, or when the focus system has a focused item.
    @MainActor
    func plainKey(_ key: KeyEquivalent, enabled: Bool, perform: @escaping () -> Void) -> some View {
        modifier(PlainKey(key: key, enabled: enabled, perform: perform, focus: .shared))
    }
}

/// Feeds `plainKey`. `textInputActive` follows the begin and end editing notifications of `UITextField` and
/// `UITextView`; `focusSystemActive` follows `UIFocusSystem.didUpdateNotification` (a focused item in the key
/// window), which is how the app notices Full Keyboard Access and Tab-key focus.
@MainActor
final class KeyboardFocusMonitor: ObservableObject {
    static let shared = KeyboardFocusMonitor()

    @Published private(set) var textInputActive = false
    @Published private(set) var focusSystemActive = false

    private var subscriptions: Set<AnyCancellable> = []

    private init() {
        // UIKit posts all of these on the main thread, and a sink runs where the notification is posted.
        let center = NotificationCenter.default
        let began = [UITextField.textDidBeginEditingNotification, UITextView.textDidBeginEditingNotification]
        let ended = [UITextField.textDidEndEditingNotification, UITextView.textDidEndEditingNotification]
        for name in began {
            center.publisher(for: name)
                .sink { [weak self] _ in self?.textInputActive = true }
                .store(in: &subscriptions)
        }
        for name in ended {
            center.publisher(for: name)
                .sink { [weak self] _ in self?.textInputActive = false }
                .store(in: &subscriptions)
        }
        center.publisher(for: UIFocusSystem.didUpdateNotification)
            .sink { [weak self] _ in self?.refreshFocus() }
            .store(in: &subscriptions)
    }

    private func refreshFocus() {
        guard let window = UIApplication.shared.activeKeyWindow else {
            focusSystemActive = false
            return
        }
        focusSystemActive = UIFocusSystem.focusSystem(for: window)?.focusedItem != nil
    }
}

/// The name of the device in sentences shown to the user. One of the two allowed idiom checks (section 1.2);
/// it never changes a layout.
enum DeviceCopy {
    static var name: String {
        if ProcessInfo.processInfo.isiOSAppOnMac { return "Mac" }
        return UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
    }
}

// MARK: - Behind the modifiers

private struct RegularContextMenu<M: View>: ViewModifier {
    let menu: () -> M
    @Environment(\.layoutContext) private var layout

    func body(content: Content) -> some View {
        // An empty menu is no menu, so the view is the same in every width.
        content.contextMenu {
            if layout.isRegular { menu() }
        }
    }
}

private struct PlainKey: ViewModifier {
    let key: KeyEquivalent
    let enabled: Bool
    let perform: () -> Void
    @ObservedObject var focus: KeyboardFocusMonitor

    func body(content: Content) -> some View {
        content.background {
            Button("", action: perform)
                .keyboardShortcut(key, modifiers: [])
                .disabled(!enabled || focus.textInputActive || focus.focusSystemActive)
                .frame(width: 0, height: 0)
                .opacity(0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }
}
