import SwiftUI

// Owner: social. Spare file. The project file is frozen, so a new social type that fits no existing file goes here.
// Small helpers the social screens share in regular width (docs/ipad-native.md, sections 1.6 and 3).

extension View {
    /// Inside sheet content: a form sheet (540 pt) in regular width. Compact is left exactly as it was.
    func socialFormSheet() -> some View {
        modifier(SocialSheetSizing(size: .form))
    }

    /// Inside sheet content: a page sheet in regular width. Compact is left exactly as it was.
    func socialPageSheet() -> some View {
        modifier(SocialSheetSizing(size: .page))
    }

    /// Lays the view out in `rect` (in the coordinates of the overlay it is placed in, with `.topLeading`
    /// alignment), aligned inside it by `alignment`.
    func placed(in rect: CGRect, alignment: Alignment) -> some View {
        frame(width: max(0, rect.width), height: max(0, rect.height), alignment: alignment)
            .offset(x: rect.minX, y: rect.minY)
    }
}

private struct SocialSheetSizing: ViewModifier {
    let size: AdaptiveSheetSize
    @Environment(\.layoutContext) private var layout

    @ViewBuilder
    func body(content: Content) -> some View {
        if layout.isRegular {
            content.adaptiveSheetSizing(size)
        } else {
            content
        }
    }
}

/// The grid of clip tiles on Account and on a creator's profile.
enum ClipGrid {
    /// Compact: today's fixed count (3, or 2 at accessibility sizes). Regular width, when asked for: adaptive
    /// tiles 150 to 220 pt wide, so the count follows the container (docs/ipad-native.md, 1.10 feed question 6).
    static func columns(adaptive: Bool, accessibilitySize: Bool, spacing: CGFloat = 5) -> [GridItem] {
        if adaptive { return [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: spacing)] }
        return Array(repeating: GridItem(.flexible(), spacing: spacing), count: accessibilitySize ? 2 : 3)
    }
}
