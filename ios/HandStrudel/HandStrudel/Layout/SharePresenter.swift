import SwiftUI
import UIKit

// Owner: integrator (frozen). docs/ipad-native.md, section 4.4.

/// One request to show the system share sheet.
struct ShareRequest: Identifiable {
    let id = UUID()
    var items: [Any]
    /// Called only when the share completed, as `ShareSheet` does.
    var onCompleted: (() -> Void)? = nil
}

extension View {
    /// Attach to the control the user taps, or to the clear view from `anchoredPresentation`.
    /// Compact: `.sheet(item:) { ShareSheet(activityItems:onCompleted:) }`, exactly the presentation the app
    /// had before. Regular: a `UIActivityViewController` presented from the view's window, with the view as
    /// the popover's source. A share keeps the style it opened with.
    func sharePresenter(_ request: Binding<ShareRequest?>) -> some View {
        modifier(SharePresenter(request: request))
    }
}

private struct SharePresenter: ViewModifier {
    @Binding var request: ShareRequest?
    @Environment(\.layoutContext) private var layout
    /// The style this share opened with; nil while none is open.
    @State private var openedAsPopover: Bool? = nil

    func body(content: Content) -> some View {
        let asPopover = openedAsPopover ?? layout.isRegular
        return content
            .background {
                SharePopoverSource(request: asPopover ? request : nil) { id in
                    if request?.id == id { request = nil }
                }
            }
            .sheet(item: Binding(
                get: { asPopover ? nil : request },
                set: { request = $0 })) { request in
                ShareSheet(activityItems: request.items, onCompleted: request.onCompleted)
            }
            .onChange(of: request?.id) { id in
                openedAsPopover = id == nil ? nil : (openedAsPopover ?? layout.isRegular)
            }
    }
}

/// A clear view the size of the control. While it holds a request it shows the share sheet as a popover
/// pointing at itself.
private struct SharePopoverSource: UIViewRepresentable {
    let request: ShareRequest?
    let onClosed: (UUID) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator()
    }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        view.isAccessibilityElement = false
        return view
    }

    func updateUIView(_ view: UIView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onClosed = onClosed
        guard let request else {
            coordinator.close()
            return
        }
        guard coordinator.requestID != request.id else { return }
        coordinator.close()
        coordinator.requestID = request.id
        // Presenting has to wait until SwiftUI has finished this update and the view is in a window.
        DispatchQueue.main.async { [weak view] in
            guard let view, coordinator.requestID == request.id else { return }
            coordinator.present(request, from: view)
        }
    }

    static func dismantleUIView(_ view: UIView, coordinator: Coordinator) {
        coordinator.close()
    }

    final class Coordinator {
        var requestID: UUID?
        var onClosed: ((UUID) -> Void)?
        private weak var controller: UIActivityViewController?

        func present(_ request: ShareRequest, from view: UIView) {
            guard let presenter = Self.presenter(for: view) else {
                finish(request.id)
                return
            }
            let controller = UIActivityViewController(activityItems: request.items, applicationActivities: nil)
            controller.popoverPresentationController?.sourceView = view
            controller.popoverPresentationController?.sourceRect = view.bounds
            controller.completionWithItemsHandler = { [weak self] _, completed, _, error in
                if completed, error == nil { request.onCompleted?() }
                self?.finish(request.id)
            }
            self.controller = controller
            presenter.present(controller, animated: true)
        }

        /// The request went away from outside: take the share sheet down with it.
        func close() {
            requestID = nil
            controller?.dismiss(animated: true)
            controller = nil
        }

        private func finish(_ id: UUID) {
            guard requestID == id else { return }
            requestID = nil
            controller = nil
            onClosed?(id)
        }

        /// The view controller that holds the view, or whatever it already presents.
        private static func presenter(for view: UIView) -> UIViewController? {
            var responder: UIResponder? = view
            var holder: UIViewController?
            while let next = responder?.next {
                if let found = next as? UIViewController {
                    holder = found
                    break
                }
                responder = next
            }
            guard var top = holder ?? view.window?.rootViewController else { return nil }
            while let presented = top.presentedViewController, !presented.isBeingDismissed {
                top = presented
            }
            return top
        }
    }
}
