import SwiftUI

// Owner: integrator (frozen). docs/ipad-native.md, sections 1.6 and 4.4.

enum AdaptiveSheetSize {
    /// 540 pt wide on iOS 18 and later.
    case form
    /// The system page sheet.
    case page
}

extension View {
    /// iOS 18 and later: `presentationSizing(.form)` or `(.page)`. Earlier: nothing. Apply inside sheet content.
    @ViewBuilder
    func adaptiveSheetSizing(_ size: AdaptiveSheetSize) -> some View {
        if #available(iOS 18.0, *) {
            switch size {
            case .form: self.presentationSizing(.form)
            case .page: self.presentationSizing(.page)
            }
        } else {
            self
        }
    }

    /// Compact: `.sheet` with the content exactly as given (callers keep their own detents inside it).
    /// Regular: `.popover` anchored to the view this is attached to, with the content framed to
    /// `size.width` x `min(size.height, window height - 80)`. The content must scroll.
    /// A presentation keeps the style it opened with; a popover closes when the window becomes compact.
    func adaptivePopover<Content: View>(
        isPresented: Binding<Bool>, size: CGSize, arrowEdge: Edge = .top,
        @ViewBuilder content: @escaping () -> Content
    ) -> some View {
        modifier(AdaptivePopover(isPresented: isPresented, size: size, arrowEdge: arrowEdge, popoverContent: content))
    }

    /// The same for an optional item.
    func adaptivePopover<Item: Identifiable, Content: View>(
        item: Binding<Item?>, size: CGSize, arrowEdge: Edge = .top,
        @ViewBuilder content: @escaping (Item) -> Content
    ) -> some View {
        modifier(AdaptiveItemPopover(item: item, size: size, arrowEdge: arrowEdge, popoverContent: content))
    }

    /// Regular: centred, at most `max` wide. Compact: unchanged.
    func readableWidth(_ max: CGFloat = LayoutMetrics.readableWidth) -> some View {
        modifier(ReadableWidth(maxWidth: max))
    }

    /// Marks a control as something a presentation can point at. Put it on the control the user taps: a
    /// button, a row's button, or the label of a `Menu`. It publishes the control's bounds upward as an anchor
    /// preference under `id`. Nothing visible changes in any width.
    func popoverAnchorSource<ID: Hashable>(_ id: ID) -> some View {
        anchorPreference(key: PopoverAnchorKey.self, value: .bounds) { [AnyHashable(id): $0] }
    }

    /// Put it on the view that owns the presentation state, above every source it may point at. It lays one
    /// clear, non-hit-testing view exactly over the source whose id is `id` (when `id` is nil or not found: a
    /// 1 x 1 pt view at the centre) and applies `attach` to that view. Whatever `attach` adds
    /// (`confirmationDialog`, `sharePresenter`, `adaptivePopover`) is therefore anchored to the control.
    /// The clear view is always in the tree and only its frame changes, so a presentation is never torn down.
    func anchoredPresentation<ID: Hashable, V: View>(
        to id: ID?, @ViewBuilder attach: @escaping (Color) -> V
    ) -> some View {
        overlayPreferenceValue(PopoverAnchorKey.self) { anchors in
            GeometryReader { proxy in
                let rect = PopoverAnchorKey.rect(for: id.map { AnyHashable($0) }, in: anchors, proxy: proxy)
                attach(Color.clear)
                    .frame(width: rect.width, height: rect.height)
                    .position(x: rect.midX, y: rect.midY)
            }
            .allowsHitTesting(false)
        }
    }
}

/// Main content with an optional fixed-width column on the trailing edge. Used by the feed inspector.
/// The main view keeps its identity whether the panel is open or closed.
struct TrailingPanelLayout<Main: View, Panel: View>: View {
    private let isOpen: Bool
    private let width: CGFloat
    private let main: Main
    private let panel: Panel

    init(isOpen: Bool, width: CGFloat = LayoutMetrics.sidePanelWidth,
         @ViewBuilder main: () -> Main, @ViewBuilder panel: () -> Panel) {
        self.isOpen = isOpen
        self.width = width
        self.main = main()
        self.panel = panel()
    }

    var body: some View {
        main
            .padding(.trailing, isOpen ? width : 0)
            .overlay(alignment: .trailing) {
                if isOpen {
                    panel
                        .frame(width: width)
                        .frame(maxHeight: .infinity)
                        .transition(.move(edge: .trailing))
                }
            }
    }
}

// MARK: - Behind the modifiers

private struct PopoverAnchorKey: PreferenceKey {
    static let defaultValue: [AnyHashable: Anchor<CGRect>] = [:]

    static func reduce(value: inout [AnyHashable: Anchor<CGRect>], nextValue: () -> [AnyHashable: Anchor<CGRect>]) {
        value.merge(nextValue()) { _, new in new }
    }

    static func rect(for id: AnyHashable?, in anchors: [AnyHashable: Anchor<CGRect>], proxy: GeometryProxy) -> CGRect {
        if let id, let anchor = anchors[id] {
            let rect = proxy[anchor]
            return CGRect(x: rect.minX, y: rect.minY, width: max(rect.width, 1), height: max(rect.height, 1))
        }
        return CGRect(x: proxy.size.width / 2, y: proxy.size.height / 2, width: 1, height: 1)
    }
}

/// The height a popover's content may take in a window of the given height.
private func popoverHeight(_ wanted: CGFloat, windowHeight: CGFloat) -> CGFloat {
    min(wanted, max(200, windowHeight - 80))
}

private struct AdaptivePopover<PopoverContent: View>: ViewModifier {
    @Binding var isPresented: Bool
    let size: CGSize
    let arrowEdge: Edge
    let popoverContent: () -> PopoverContent
    @Environment(\.layoutContext) private var layout
    /// The style this presentation opened with; nil while it is closed.
    @State private var openedAsPopover: Bool? = nil

    func body(content: Content) -> some View {
        let asPopover = openedAsPopover ?? layout.isRegular
        return content
            .sheet(isPresented: Binding(
                get: { isPresented && !asPopover },
                set: { isPresented = $0 })) {
                popoverContent()
            }
            .popover(isPresented: Binding(
                get: { isPresented && asPopover },
                set: { isPresented = $0 }), arrowEdge: arrowEdge) {
                popoverContent()
                    .frame(width: size.width, height: popoverHeight(size.height, windowHeight: layout.size.height))
            }
            .onChange(of: isPresented) { presented in
                openedAsPopover = presented ? (openedAsPopover ?? layout.isRegular) : nil
            }
            .onChange(of: layout.isCompact) { compact in
                if compact, isPresented, asPopover { isPresented = false }
            }
    }
}

private struct AdaptiveItemPopover<Item: Identifiable, PopoverContent: View>: ViewModifier {
    @Binding var item: Item?
    let size: CGSize
    let arrowEdge: Edge
    let popoverContent: (Item) -> PopoverContent
    @Environment(\.layoutContext) private var layout
    /// The style this presentation opened with; nil while it is closed.
    @State private var openedAsPopover: Bool? = nil

    func body(content: Content) -> some View {
        let asPopover = openedAsPopover ?? layout.isRegular
        return content
            .sheet(item: Binding(
                get: { asPopover ? nil : item },
                set: { item = $0 })) { item in
                popoverContent(item)
            }
            .popover(item: Binding(
                get: { asPopover ? item : nil },
                set: { item = $0 }), arrowEdge: arrowEdge) { item in
                popoverContent(item)
                    .frame(width: size.width, height: popoverHeight(size.height, windowHeight: layout.size.height))
            }
            .onChange(of: item != nil) { presented in
                openedAsPopover = presented ? (openedAsPopover ?? layout.isRegular) : nil
            }
            .onChange(of: layout.isCompact) { compact in
                if compact, item != nil, asPopover { item = nil }
            }
    }
}

private struct ReadableWidth: ViewModifier {
    let maxWidth: CGFloat
    @Environment(\.layoutContext) private var layout

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: layout.isRegular ? maxWidth : nil)
            .frame(maxWidth: layout.isRegular ? .infinity : nil)
    }
}
