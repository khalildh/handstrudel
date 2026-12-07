import SwiftUI
import UIKit

// Owner: integrator (frozen). docs/ipad-native.md, sections 4.3 and 4.6.

extension View {
    /// Applied once, to `ContentView` in `HandStrudelApp`. Measures the window with the software keyboard
    /// ignored, reads the size class, publishes `\.layoutContext`, asks for the 320 x 480 minimum window
    /// size, and in DEBUG honours `--uitest-window` and `--uitest-window-cycle`.
    func layoutRoot() -> some View {
        modifier(LayoutRootModifier())
    }
}

private struct WindowMeasure: Equatable {
    /// The whole window, safe areas included.
    var size: CGSize
    /// The window's safe area without the keyboard.
    var safeArea: EdgeInsets
}

private struct WindowMeasureKey: PreferenceKey {
    static let defaultValue: WindowMeasure? = nil

    static func reduce(value: inout WindowMeasure?, nextValue: () -> WindowMeasure?) {
        value = nextValue() ?? value
    }
}

private struct LayoutRootModifier: ViewModifier {
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var measure: WindowMeasure? = nil
    #if DEBUG
    @State private var testWindowIndex = 0
    private let testWindows = LayoutTestHooks.windowSizes
    #endif

    func body(content: Content) -> some View {
        #if DEBUG
        // The list comes from the launch arguments, so this branch never changes while the app runs.
        if testWindows.isEmpty {
            window(content)
        } else {
            testWindow(content, size: testWindows[testWindowIndex % testWindows.count])
        }
        #else
        window(content)
        #endif
    }

    private func window(_ content: Content) -> some View {
        // Until the first measurement arrives (before the first frame is shown) the screen stands in for the window.
        let size = measure?.size ?? UIScreen.main.bounds.size
        let context = LayoutContext(
            mode: LayoutContext.mode(width: size.width, horizontalSizeClass: sizeClass),
            size: size, safeArea: measure?.safeArea ?? EdgeInsets())
        return content
            .environment(\.layoutContext, context)
            .background { measuring }
            .onPreferenceChange(WindowMeasureKey.self) { measure = $0 }
            .background {
                WindowReader { window in
                    window?.windowScene?.sizeRestrictions?.minimumSize = LayoutMetrics.minimumWindowSize
                }
            }
            #if DEBUG
            .overlay(alignment: .topLeading) { LayoutTestHooks.probe(context) }
            #endif
    }

    /// Two readers, because neither gives both numbers. The inner one ignores every safe area and so has the
    /// size of the whole window whether or not the content itself ignores safe areas. The outer one ignores
    /// only the keyboard and so sees the window's own insets. Neither moves when the keyboard appears.
    private var measuring: some View {
        GeometryReader { withInsets in
            GeometryReader { wholeWindow in
                Color.clear.preference(
                    key: WindowMeasureKey.self,
                    value: WindowMeasure(size: wholeWindow.size, safeArea: withInsets.safeAreaInsets))
            }
            .ignoresSafeArea()
        }
        .ignoresSafeArea(.keyboard)
    }

    #if DEBUG
    /// The app in a centred frame of the given size on black, with the layout context of a window of that size.
    /// Stands in for Split View, Slide Over and Stage Manager, which UI tests cannot drive.
    /// Sheets and popovers still use the real window.
    private func testWindow(_ content: Content, size: CGSize) -> some View {
        let narrow = size.width < LayoutContext.regularMinimumWidth
        let testSizeClass: UserInterfaceSizeClass? = narrow ? .compact : sizeClass
        let context = LayoutContext(
            mode: LayoutContext.mode(width: size.width, horizontalSizeClass: testSizeClass),
            size: size, safeArea: measure?.safeArea ?? EdgeInsets())
        return ZStack {
            Color.black
            content
                .environment(\.layoutContext, context)
                .environment(\.horizontalSizeClass, testSizeClass)
                .background { measuring }
                .onPreferenceChange(WindowMeasureKey.self) { measure = $0 }
                .overlay(alignment: .topLeading) { LayoutTestHooks.probe(context) }
                .frame(width: size.width, height: size.height)
                .clipped()
        }
        .ignoresSafeArea()
        .overlay(alignment: .bottomLeading) {
            // Moves to the next size of --uitest-window-cycle without a relaunch.
            Color.clear
                .frame(width: 30, height: 30)
                .contentShape(Rectangle())
                .onTapGesture { testWindowIndex += 1 }
                .accessibilityElement()
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel("Next test window size")
                .accessibilityIdentifier("uitest-resize")
        }
    }
    #endif
}

#if DEBUG
/// Test hooks of the layout root. DEBUG only.
enum LayoutTestHooks {
    static let isUITesting = ProcessInfo.processInfo.arguments.contains("--uitesting")

    /// The sizes of `--uitest-window-cycle=<w>x<h>,<w>x<h>,...`, or the one size of `--uitest-window=<w>x<h>`.
    /// Empty without either argument.
    static let windowSizes: [CGSize] = {
        let arguments = ProcessInfo.processInfo.arguments
        func sizes(after prefix: String) -> [CGSize]? {
            guard let argument = arguments.first(where: { $0.hasPrefix(prefix) }) else { return nil }
            return parse(String(argument.dropFirst(prefix.count)))
        }
        if let cycle = sizes(after: "--uitest-window-cycle=") { return cycle }
        if let single = sizes(after: "--uitest-window=") { return Array(single.prefix(1)) }
        return []
    }()

    static func parse(_ list: String) -> [CGSize] {
        list.split(separator: ",").compactMap { item -> CGSize? in
            let parts = item.split(separator: "x").compactMap { Double($0) }
            guard parts.count == 2, parts[0] >= 1, parts[1] >= 1 else { return nil }
            return CGSize(width: parts[0], height: parts[1])
        }
    }

    /// The value of `layout-mode-probe`: `<compact|regular|wide>;<w>x<h>`.
    static func probeValue(_ context: LayoutContext) -> String {
        let mode: String
        switch context.mode {
        case .compact: mode = "compact"
        case .regular: mode = "regular"
        case .wide: mode = "wide"
        }
        return "\(mode);\(Int(context.size.width.rounded()))x\(Int(context.size.height.rounded()))"
    }

    /// An invisible accessibility element that tells a UI test which layout the app is using.
    @ViewBuilder
    static func probe(_ context: LayoutContext) -> some View {
        if isUITesting {
            Color.clear
                .frame(width: 1, height: 1)
                .allowsHitTesting(false)
                .accessibilityElement()
                .accessibilityLabel("Layout mode")
                .accessibilityValue(probeValue(context))
                .accessibilityIdentifier("layout-mode-probe")
        }
    }
}
#endif
