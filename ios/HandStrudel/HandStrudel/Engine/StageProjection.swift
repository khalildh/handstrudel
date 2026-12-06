import CoreGraphics

// Owner: stage (written by the foundation). docs/ipad-native.md, section 2.3.

/// The one place that undoes the aspect-fill crop of the camera picture on the stage canvas.
struct StageProjection: Equatable, Sendable {
    /// The upright camera buffer, width / height.
    var videoAspect: CGFloat
    /// The canvas, width / height.
    var stageAspect: CGFloat

    init(videoAspect: CGFloat, stageAspect: CGFloat) {
        self.videoAspect = videoAspect > 0 && videoAspect.isFinite ? videoAspect : 1
        self.stageAspect = stageAspect > 0 && stageAspect.isFinite ? stageAspect : 1
    }

    /// A size with a zero side counts as square.
    init(videoSize: CGSize, canvasSize: CGSize) {
        self.init(
            videoAspect: videoSize.height > 0 ? videoSize.width / videoSize.height : 1,
            stageAspect: canvasSize.height > 0 ? canvasSize.width / canvasSize.height : 1)
    }

    static let identity = StageProjection(videoAspect: 1, stageAspect: 1)

    /// The share of the picture's width that is on the canvas (1 when it is cropped top and bottom instead).
    var visibleWidth: CGFloat { videoAspect >= stageAspect ? stageAspect / videoAspect : 1 }
    /// The share of the picture's height that is on the canvas (1 when it is cropped left and right instead).
    var visibleHeight: CGFloat { videoAspect >= stageAspect ? 1 : videoAspect / stageAspect }

    /// Camera-normalised point (0...1, top-left origin, already mirrored) to canvas-normalised point.
    /// Results outside 0...1 are off the canvas.
    func stage(fromCamera p: CGPoint) -> CGPoint {
        CGPoint(x: (p.x - 0.5) / visibleWidth + 0.5, y: (p.y - 0.5) / visibleHeight + 0.5)
    }

    /// The inverse of `stage(fromCamera:)`.
    func camera(fromStage p: CGPoint) -> CGPoint {
        CGPoint(x: (p.x - 0.5) * visibleWidth + 0.5, y: (p.y - 0.5) * visibleHeight + 0.5)
    }

    /// The same as `stage(fromCamera:)`, in points inside a canvas of the given size.
    func point(fromCamera p: CGPoint, in canvasSize: CGSize) -> CGPoint {
        let normalised = stage(fromCamera: p)
        return CGPoint(x: normalised.x * canvasSize.width, y: normalised.y * canvasSize.height)
    }
}
