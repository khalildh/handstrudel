import SwiftUI
import UIKit

// Owner: integrator (frozen). docs/ipad-native.md, section 4.4.

/// A zero-size view that reports the `UIWindow` it is in, and `nil` when it leaves one.
/// Put it in a `.background`. The report arrives on the next run-loop turn, never during a view update.
struct WindowReader: UIViewRepresentable {
    private let onChange: (UIWindow?) -> Void

    init(_ onChange: @escaping (UIWindow?) -> Void) {
        self.onChange = onChange
    }

    func makeUIView(context: Context) -> ProbeView {
        let view = ProbeView()
        view.onChange = onChange
        return view
    }

    func updateUIView(_ view: ProbeView, context: Context) {
        view.onChange = onChange
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: ProbeView, context: Context) -> CGSize? {
        .zero
    }

    final class ProbeView: UIView {
        var onChange: ((UIWindow?) -> Void)?

        override init(frame: CGRect) {
            super.init(frame: frame)
            isUserInteractionEnabled = false
            isAccessibilityElement = false
            backgroundColor = .clear
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) {
            fatalError("init(coder:) is not used")
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            let window = self.window
            DispatchQueue.main.async { [weak self] in
                self?.onChange?(window)
            }
        }
    }
}

extension UIApplication {
    /// The key window of the foreground-active window scene. The app has one window, but a sheet's own
    /// window or a scene that is still connecting must not be taken for it.
    var activeKeyWindow: UIWindow? {
        let scenes = connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive }
            ?? scenes.first { $0.activationState == .foregroundInactive }
            ?? scenes.first
        guard let scene else { return nil }
        return scene.keyWindow ?? scene.windows.first { $0.isKeyWindow } ?? scene.windows.first
    }
}
