import CoreGraphics

// Owner: social (written by the foundation). docs/ipad-native.md, sections 3.3 and 5.3.

/// The geometry of the feed in regular width, as one pure function of the content rectangle
/// (the window minus the navigation rail; the whole window in theater mode).
enum FeedLayout {
    /// 9:19.5, the shape of a phone clip.
    static let stageAspect: CGFloat = 9.0 / 19.5
    /// The inspector is a column from this content width; in narrower content the same screens are form sheets.
    static let inspectorMinContentWidth: CGFloat = 700
    /// The action rail sits outside the stage when at least this much is free on each side of it.
    static let railOutsideMinSide: CGFloat = 84

    struct Result: Equatable {
        /// The video stage, in content coordinates.
        var stage: CGRect
        /// The action rail is outside the stage, 16 pt to its right. Otherwise it is inside, as on iPhone.
        var railOutside: Bool
        /// Whether an inspector would be a column at this size.
        var inspectorInline: Bool
        /// `.zero` unless open and inline.
        var inspector: CGRect
    }

    /// In compact mode the stage is the whole content, the rail is inside and nothing is inline.
    static func make(content: CGSize, mode: LayoutMode, inspectorOpen: Bool) -> Result {
        guard mode != .compact, content.width > 0, content.height > 0 else {
            return Result(stage: CGRect(origin: .zero, size: content), railOutside: false,
                          inspectorInline: false, inspector: .zero)
        }
        let inline = content.width >= inspectorMinContentWidth
        let inspectorWidth = inspectorOpen && inline ? LayoutMetrics.sidePanelWidth : 0
        let available = CGSize(width: content.width - inspectorWidth, height: content.height)

        // The largest 9:19.5 rectangle that fits in what is left, centred there.
        var stage = CGSize.zero
        if available.width / available.height >= stageAspect {
            stage.height = content.height
            stage.width = (stage.height * 9 / 19.5).rounded(.down)
        } else {
            stage.width = available.width
            stage.height = (stage.width * 19.5 / 9).rounded(.down)
        }
        let side = (available.width - stage.width) / 2
        let origin = CGPoint(x: roundHalfUp(side), y: roundHalfUp((available.height - stage.height) / 2))
        return Result(
            stage: CGRect(origin: origin, size: stage),
            railOutside: side >= railOutsideMinSide,
            inspectorInline: inline,
            inspector: inspectorWidth > 0
                ? CGRect(x: content.width - inspectorWidth, y: 0, width: inspectorWidth, height: content.height)
                : .zero)
    }

    enum Gravity: Equatable { case fill, fit, fitOverBlur }

    /// How far a clip's aspect may be from the viewport's and still be cropped to fill it.
    static let fillRange: ClosedRange<CGFloat> = 0.80...1.25

    /// `requestedFit`: the caller asks for plain fit on black (the detail player, theater mode). Then always `.fit`.
    /// Otherwise `.fill` when `clipAspect` is nil or within 0.80...1.25 of the viewport's, else `.fitOverBlur`.
    static func gravity(clipAspect: CGFloat?, viewportAspect: CGFloat, requestedFit: Bool) -> Gravity {
        if requestedFit { return .fit }
        guard let clipAspect, clipAspect > 0, viewportAspect > 0 else { return .fill }
        return fillRange.contains(clipAspect / viewportAspect) ? .fill : .fitOverBlur
    }

    private static func roundHalfUp(_ value: CGFloat) -> CGFloat { (value + 0.5).rounded(.down) }
}
