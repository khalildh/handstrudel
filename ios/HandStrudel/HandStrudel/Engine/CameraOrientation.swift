import AVFoundation
import UIKit

// Owner: stage (written by the foundation). docs/ipad-native.md, section 2.2.

/// The capture connections follow the interface orientation of the window, not gravity.
enum CameraOrientation {
    /// Name for name: portrait to `.portrait`, portraitUpsideDown to `.portraitUpsideDown`,
    /// landscapeLeft to `.landscapeLeft`, landscapeRight to `.landscapeRight`, unknown to `.portrait`.
    static func videoOrientation(for interface: UIInterfaceOrientation) -> AVCaptureVideoOrientation {
        switch interface {
        case .portrait: return .portrait
        case .portraitUpsideDown: return .portraitUpsideDown
        case .landscapeLeft: return .landscapeLeft
        case .landscapeRight: return .landscapeRight
        case .unknown: return .portrait
        @unknown default: return .portrait
        }
    }
}
