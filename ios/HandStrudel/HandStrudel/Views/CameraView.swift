import SwiftUI
import AVFoundation

struct CameraView: UIViewRepresentable {
    /// Observed so the view re-evaluates when `isRunning` flips on after the
    /// user grants camera permission. Without this the first-launch flow leaves
    /// the screen black: the preview layer is created *after* `makeUIView`
    /// runs, and SwiftUI never re-invokes `updateUIView` unless something it's
    /// tracking on the view changes.
    @ObservedObject var handTracker: HandTrackingManager

    func makeUIView(context: Context) -> CameraPreviewView {
        let view = CameraPreviewView()
        view.tracker = handTracker
        view.backgroundColor = .black
        attachPreviewLayer(to: view)
        return view
    }

    func updateUIView(_ uiView: CameraPreviewView, context: Context) {
        // First-launch: the preview layer wasn't available when `makeUIView`
        // ran (permission dialog hadn't resolved yet). Now that the camera
        // session is up, attach it.
        if uiView.previewLayer == nil {
            attachPreviewLayer(to: uiView)
        }
        uiView.tracker = handTracker
        uiView.rotation = handTracker.cameraRotation
        uiView.layoutPreview()
    }

    private func attachPreviewLayer(to view: CameraPreviewView) {
        guard let previewLayer = handTracker.previewLayer else { return }
        view.previewLayer = previewLayer
        previewLayer.videoGravity = .resizeAspectFill
        view.layer.addSublayer(previewLayer)
    }
}

class CameraPreviewView: UIView {
    var previewLayer: AVCaptureVideoPreviewLayer?
    var rotation: CameraImageRotation = .upright
    weak var tracker: HandTrackingManager?

    /// The device-orientation observer while the preview is in a window (iPad only).
    private var orientationObserver: NSObjectProtocol?

    override func layoutSubviews() {
        super.layoutSubviews()
        // A rotation or a new window size lays the preview out again: the capture follows the window (iPad).
        // Mid-rotation the scene may still report the old orientation, so it is read again afterwards.
        followWindowOrientation()
        followWindowOrientationAfterRotation()
        layoutPreview()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        if window != nil { startObservingDeviceOrientation() } else { stopObservingDeviceOrientation() }
        followWindowOrientation()
    }

    /// A 180 degree turn changes neither the window size nor the size class, so no layout pass is guaranteed.
    /// The device-orientation notification is only a trigger: the window scene's interface orientation is
    /// what the capture follows (docs/ipad-native.md, section 2.2, item 1).
    private func startObservingDeviceOrientation() {
        guard orientationObserver == nil, UIDevice.current.userInterfaceIdiom == .pad,
              !ProcessInfo.processInfo.isiOSAppOnMac else { return }
        UIDevice.current.beginGeneratingDeviceOrientationNotifications()
        orientationObserver = NotificationCenter.default.addObserver(
            forName: UIDevice.orientationDidChangeNotification, object: nil, queue: .main
        ) { [weak self] _ in
            self?.followWindowOrientationAfterRotation()
        }
    }

    private func stopObservingDeviceOrientation() {
        guard let orientationObserver else { return }
        NotificationCenter.default.removeObserver(orientationObserver)
        self.orientationObserver = nil
        UIDevice.current.endGeneratingDeviceOrientationNotifications()
    }

    private func followWindowOrientation() {
        if let orientation = window?.windowScene?.interfaceOrientation {
            tracker?.followInterfaceOrientation(orientation)
        }
    }

    /// Reads the interface orientation on the next run-loop turn and once more 0.6 s later, after the
    /// rotation animation.
    private func followWindowOrientationAfterRotation() {
        guard UIDevice.current.userInterfaceIdiom == .pad else { return }
        DispatchQueue.main.async { [weak self] in self?.followWindowOrientation() }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in self?.followWindowOrientation() }
    }

    func layoutPreview() {
        guard let previewLayer else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        // Aspect-fill the visible rectangle after the layer is rotated.
        previewLayer.bounds = CGRect(origin: .zero, size: rotation.orientedSize(bounds.size))
        previewLayer.position = CGPoint(x: bounds.midX, y: bounds.midY)
        previewLayer.setAffineTransform(rotation.transform)
        CATransaction.commit()
    }
}
