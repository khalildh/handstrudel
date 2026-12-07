import SwiftUI

// Owner: integrator (frozen). docs/ipad-native.md, sections 1.4 and 4.3.

/// How much room the window gives the app. Chosen by `LayoutContext.mode(width:horizontalSizeClass:)` and nowhere else.
enum LayoutMode: Equatable, Sendable {
    /// Every iPhone, and an iPad window narrower than 640 pt.
    case compact
    /// Regular size class and 640 pt up to 1000 pt wide.
    case regular
    /// Regular size class and at least 1000 pt wide.
    case wide
}

/// The window as layout code sees it. Read it with `@Environment(\.layoutContext)`.
struct LayoutContext: Equatable {
    static let regularMinimumWidth: CGFloat = 640
    static let wideMinimumWidth: CGFloat = 1000

    var mode: LayoutMode
    /// The window's content size, safe areas included, software keyboard ignored.
    var size: CGSize
    /// The window's safe area, without the keyboard.
    var safeArea: EdgeInsets

    var isCompact: Bool { mode == .compact }
    /// Regular or wide.
    var isRegular: Bool { mode != .compact }
    var isWide: Bool { mode == .wide }

    /// Outer horizontal padding.
    var gutter: CGFloat {
        switch mode {
        case .compact: return 16
        case .regular: return 24
        case .wide: return 32
        }
    }

    /// The only place the mode is decided.
    static func mode(width: CGFloat, horizontalSizeClass: UserInterfaceSizeClass?) -> LayoutMode {
        guard horizontalSizeClass == .regular, width >= regularMinimumWidth else { return .compact }
        return width >= wideMinimumWidth ? .wide : .regular
    }

    /// What a view that is not under `layoutRoot()` sees: an iPhone.
    static let phone = LayoutContext(mode: .compact, size: CGSize(width: 390, height: 844), safeArea: EdgeInsets())
}

private struct LayoutContextKey: EnvironmentKey {
    static let defaultValue = LayoutContext.phone
}

extension EnvironmentValues {
    /// Published by `layoutRoot()`. Sheets and popovers inherit the window's value.
    var layoutContext: LayoutContext {
        get { self[LayoutContextKey.self] }
        set { self[LayoutContextKey.self] = newValue }
    }
}
