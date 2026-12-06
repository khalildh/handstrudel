import SwiftUI

// Owner: social. The feed inspector column and its state: FeedInspectorKind, FeedInspectorState, FeedCoveredKey (section 3.3).

/// What the inspector beside the playing clip can show. Nothing else goes in it: source detail, search,
/// saved, activity, challenge takes, remixes, sign in, the composer and sharing stay sheets or popovers.
enum FeedInspectorKind: Equatable {
    case comments, creator, sound, instrument
}

/// The open inspector. `FeedView` holds it; nil means closed.
struct FeedInspectorState: Equatable {
    var kind: FeedInspectorKind
    /// The clip the content belongs to.
    var clipID: Video.ID
    /// Decided when it opens; never changes while it is open.
    var presentedInline: Bool

    /// What the state becomes when the feed pages to another clip. nil means closed.
    /// Comments follow the new clip unless the composer holds unsent text; creator, sound and instrument
    /// belong to the clip they were opened from, so they give way to the wide default (comments on the new
    /// clip) or close.
    func afterPageChange(to clip: Video.ID, composerHasText: Bool, wideDefault: Bool) -> FeedInspectorState? {
        guard clip != clipID else { return self }
        switch kind {
        case .comments:
            if composerHasText { return self }
            var next = self
            next.clipID = clip
            return next
        case .creator, .sound, .instrument:
            guard wideDefault else { return nil }
            return FeedInspectorState(kind: .comments, clipID: clip, presentedInline: presentedInline)
        }
    }

    /// Whether the feed may turn to the next clip by itself when the playing clip ends (otherwise it loops).
    /// `afterPageChange` is for pages the user turns: an inline column must not be taken away by a clip ending.
    /// Creator, sound and instrument content stays until the user moves on; comments stay while the user is
    /// reading or writing them (`commentsEngaged`: the composer has focus or text, the thread is scrolled,
    /// or the pointer is over the column). A sheet pauses the feed, so only an inline inspector counts.
    static func allowsAutoAdvance(_ inspector: FeedInspectorState?, commentsEngaged: Bool) -> Bool {
        guard let inspector, inspector.presentedInline else { return true }
        switch inspector.kind {
        case .comments: return !commentsEngaged
        case .creator, .sound, .instrument: return false
        }
    }
}

/// Set to true by a screen shown in the inspector while it shows something of its own over the feed
/// (a full-screen clip, a sheet, a dialog). The feed counts that as covered and pauses.
struct FeedCoveredKey: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

/// The 380 pt column on the trailing edge of the feed: a 56 pt header naming the clip, then the hosted screen.
struct FeedInspectorColumn<Content: View>: View {
    @Environment(\.studioPalette) private var palette
    let title: String
    let subtitle: String?
    /// The inspector still shows the previous clip because its composer holds unsent text.
    let showsPreviousClip: Bool
    let showCurrent: () -> Void
    let collapse: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(spacing: 0) {
            header
            if showsPreviousClip { previousClipBar }
            Divider()
            content()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(maxHeight: .infinity)
        .background(palette.background.ignoresSafeArea())
        .overlay(alignment: .leading) {
            Rectangle().fill(palette.border).frame(width: 1).ignoresSafeArea()
        }
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("feed-inspector")
    }

    private var header: some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: title).font(.subheadline.weight(.semibold)).lineLimit(1)
                if let subtitle {
                    Text(verbatim: subtitle).font(.caption).foregroundStyle(palette.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            Button(action: collapse) {
                Image(systemName: "sidebar.trailing")
                    .font(.system(size: 16, weight: .semibold))
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .hoverHighlight()
            .accessibilityLabel("Hide comments column")
            .accessibilityIdentifier("feed-inspector-toggle")
        }
        .padding(.leading, 18)
        .padding(.trailing, 8)
        .frame(height: 56)
    }

    private var previousClipBar: some View {
        HStack(spacing: 8) {
            Text("Comments on the previous clip").font(.caption.weight(.semibold)).foregroundStyle(palette.muted)
            Spacer(minLength: 8)
            Button("Show current", action: showCurrent)
                .font(.caption.weight(.semibold))
                .frame(minHeight: 44)
                .hoverHighlight()
                .accessibilityIdentifier("feed-inspector-show-current")
        }
        .padding(.horizontal, 18)
        .background(palette.surface)
    }
}
