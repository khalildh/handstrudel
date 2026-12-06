import SwiftUI

// Owner: stage. The leading and trailing rails of the stage in rails chrome (section 2.5).
// The buttons themselves are built in `App/ContentView+StageHUD.swift`, where their state lives;
// these are the shared pieces: the rail's surface and the look of a rail button.

/// One 96 pt rail, full height, on a material over black. Its content keeps its own spacing and alignment.
struct StageRail<Content: View>: View {
    enum Edge { case leading, trailing }

    let edge: Edge
    let content: Content

    init(edge: Edge, @ViewBuilder content: () -> Content) {
        self.edge = edge
        self.content = content()
    }

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background {
                ZStack {
                    Color.black
                    Rectangle().fill(.ultraThinMaterial).opacity(0.55)
                }
                .overlay(alignment: edge == .leading ? .trailing : .leading) {
                    Rectangle().fill(Color.white.opacity(0.08)).frame(width: 1)
                }
                .ignoresSafeArea()
            }
            .accessibilityElement(children: .contain)
    }
}

/// The face of a rail button: a symbol in a 56 pt circle.
struct StageRailIcon: View {
    let systemName: String
    var tint: Color = .white
    var fill: Color = .white.opacity(0.1)
    var size: CGFloat = StageRailMetrics.button

    var body: some View {
        Image(systemName: systemName)
            .font(.system(size: 21, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(fill, in: Circle())
            .contentShape(Circle())
    }
}

enum StageRailMetrics {
    /// Every rail button.
    static let button: CGFloat = 56
    /// The record button, the largest control on the trailing rail.
    static let record: CGFloat = 62
    static let leadingSpacing: CGFloat = 8
    static let trailingSpacing: CGFloat = 12

    /// Height of the leading rail's buttons, from the first to the last, for `count` buttons.
    static func leadingHeight(buttons count: Int) -> CGFloat {
        guard count > 0 else { return 0 }
        return CGFloat(count) * button + CGFloat(count - 1) * leadingSpacing
    }
}
