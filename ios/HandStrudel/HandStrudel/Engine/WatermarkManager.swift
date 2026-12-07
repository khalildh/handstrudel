import UIKit
import CoreImage

final class WatermarkManager {
    static func generateQR(for urlString: String = "https://handstrudel.com", size: CGFloat = 60) -> UIImage? {
        guard let data = urlString.data(using: .utf8),
              let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }

        filter.setValue(data, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")

        guard let outputImage = filter.outputImage else { return nil }
        let scale = size / outputImage.extent.width
        let scaledImage = outputImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale))

        return UIImage(ciImage: scaledImage)
    }

    /// Create a watermark overlay — positioned in the safe zone that Instagram won't crop.
    /// `frame` is the take region in window coordinates (the window's bounds on iPhone). `scale` makes the
    /// mark the same share of the finished video as on an iPhone once the region is scaled to 720 px
    /// (`TakeFramer.watermarkScale`, docs/ipad-native.md section 2.7); it is exactly 1 on iPhone.
    static func createWatermarkView(frame: CGRect, credit: BackingCredit? = nil, scale: CGFloat = 1) -> UIView {
        // Position: right side, 30% from top — safe from Instagram's top/bottom crop
        let s = scale > 0 && scale.isFinite ? scale : 1
        let w: CGFloat = (credit == nil ? 140 : 178) * s
        let h: CGFloat = 50 * s
        let container = UIView(frame: CGRect(
            x: frame.maxX - w - 16 * s,
            y: frame.minY + frame.height * 0.30,
            width: w,
            height: h
        ))
        container.backgroundColor = UIColor.black.withAlphaComponent(0.5)
        container.layer.cornerRadius = 12 * s
        container.isUserInteractionEnabled = false
        #if DEBUG
        // Read by the iPad smoke tests (section 4.6); the mark itself stays out of VoiceOver.
        container.accessibilityIdentifier = "recording-watermark"
        #endif
        container.accessibilityElementsHidden = true

        // QR code
        let link = credit.map { "https://handstrudel.com/watch?v=\($0.videoId.uuidString.lowercased())" }
        if let qrImage = generateQR(for: link ?? "https://handstrudel.com", size: 34 * s) {
            let qrView = UIImageView(image: qrImage)
            qrView.frame = CGRect(x: 8 * s, y: 8 * s, width: 34 * s, height: 34 * s)
            qrView.backgroundColor = .white
            qrView.layer.cornerRadius = 4 * s
            container.addSubview(qrView)
        }

        // Text stack
        let label = UILabel()
        label.text = credit == nil ? "handstrudel" : "Inspired by"
        label.font = UIFont.monospacedSystemFont(ofSize: 11 * s, weight: .bold)
        label.textColor = UIColor(red: 0, green: 1, blue: 0.62, alpha: 1)
        label.frame = CGRect(x: 48 * s, y: 10 * s, width: w - 55 * s, height: 16 * s)
        container.addSubview(label)

        let sublabel = UILabel()
        sublabel.text = credit.map { "@\($0.username)" } ?? "scan to play 🎵"
        sublabel.font = UIFont.systemFont(ofSize: 9 * s, weight: .medium)
        sublabel.textColor = UIColor.white.withAlphaComponent(0.7)
        sublabel.frame = CGRect(x: 48 * s, y: 27 * s, width: w - 55 * s, height: 14 * s)
        container.addSubview(sublabel)

        return container
    }
}
