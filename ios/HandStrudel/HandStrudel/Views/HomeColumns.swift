import SwiftUI

// Owner: home. The two-column layout of Music home in regular width (section 3.1).

/// How Music home arranges itself in the width it gets. A pure function of the content width (the window
/// minus the navigation rail) and the layout mode, so it can be unit-tested.
///
/// - compact: today's single column (520 pt cap), nothing here changes it.
/// - regular: one centred column, `min(640, width - 48)` wide, with the sound settings and the library under
///   the carousel (a deviation from section 3.1, which kept the phone's sheet and text links: a portrait iPad
///   had half its height empty).
/// - wide: a leading column (title, carousel, Start) that fills up to 640 pt and a 400 pt trailing column
///   (daily sound, the sound settings, the library), 24 pt apart, with 32 pt gutters.
struct HomeColumns: Equatable {
    /// Space between the two columns.
    static let gap: CGFloat = 24
    /// Outer padding of the two-column layout (the `wide` gutter).
    static let wideGutter: CGFloat = 32
    /// Outer padding of the one-column regular layout, per side.
    static let regularGutter: CGFloat = 24
    /// The narrowest content that still takes two columns: a 1000 pt window minus the 88 pt rail.
    static let twoColumnMinimum: CGFloat = 912

    /// Width of the main column. nil in compact, where the column keeps today's 520 pt cap.
    var leading: CGFloat?
    /// Width of the second column. nil when there is one column.
    var trailing: CGFloat?

    /// Height of the instrument carousel: 225 on a phone; in regular width 300 (one column) or 340 (two),
    /// less in a short window so the card's footer stays above the pinned Start button, never under 225.
    var heroHeight: CGFloat = 225

    var isCompact: Bool { leading == nil }
    var isTwoColumns: Bool { trailing != nil }

    /// How much the sound artwork is enlarged so its drawing keeps the proportions it has on a phone.
    var artworkScale: CGFloat { min(heroHeight / 225, 1.5) }

    /// `contentHeight`: the height of the window; infinite when only the width matters.
    static func make(contentWidth: CGFloat, mode: LayoutMode, contentHeight: CGFloat = .infinity) -> HomeColumns {
        switch mode {
        case .compact:
            return HomeColumns(leading: nil, trailing: nil, heroHeight: 225)
        case .wide where contentWidth >= twoColumnMinimum:
            let trailing = LayoutMetrics.homeTrailingColumn
            let leading = min(LayoutMetrics.readableWidth, contentWidth - 2 * wideGutter - gap - trailing)
            return HomeColumns(leading: leading.rounded(.down), trailing: trailing,
                               heroHeight: carouselHeight(340, share: 0.42, of: contentHeight))
        case .regular, .wide:
            let single = min(LayoutMetrics.readableWidth, contentWidth - 2 * regularGutter)
            return HomeColumns(leading: max(0, single).rounded(.down), trailing: nil,
                               heroHeight: carouselHeight(300, share: 0.4, of: contentHeight))
        }
    }

    /// The carousel takes at most `share` of the window's height, between 225 pt and `full`.
    private static func carouselHeight(_ full: CGFloat, share: CGFloat, of height: CGFloat) -> CGFloat {
        guard height.isFinite else { return full }
        return min(full, max(225, (height * share).rounded(.down)))
    }

    /// How many library tiles share a row in a column this wide: four, two or one, so the four tiles never
    /// leave a row of three and one. Larger accessibility text sizes need twice the width per tile.
    static func libraryTilesPerRow(columnWidth: CGFloat, accessibilityText: Bool) -> Int {
        let minimum: CGFloat = accessibilityText ? 260 : 130
        let spacing: CGFloat = 10
        let fit = Int((columnWidth + spacing) / (minimum + spacing))
        if fit >= 4 { return 4 }
        return fit >= 2 ? 2 : 1
    }

    // TODO(social): call this from `DailySoundCard` (it still shows `prefix(4)`) with the card's measured width,
    // as section 3.1 and the seam of section 5.2 ask; home cannot edit `Social/`.
    /// The thumbnails "Today's sound" shows. Compact keeps today's four; a wider card shows up to six.
    static func dailyThumbnailCount(cardWidth: CGFloat, mode: LayoutMode) -> Int {
        guard mode != .compact, cardWidth.isFinite else { return 4 }
        return min(6, max(4, Int((cardWidth - 32) / 66)))
    }
}
