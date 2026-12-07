import AVFoundation
import CoreGraphics
import CoreImage
import Foundation

// Owner: stage (the pure parts are written by the foundation; stage implements `reframe` and the reframe
// task in `RecordingDrafts`). docs/ipad-native.md, section 2.7.

/// Decides which part of the window is the take and how it becomes a portrait video.
/// A take made on an iPhone is never touched: its plan is `.none`.
enum TakeFramer {
    enum Plan: Equatable {
        /// Leave the file alone.
        case none
        /// Plain crop, then scale.
        case crop(output: CGSize)
        /// The region fitted at `inset` over a blurred fill.
        case letterbox(output: CGSize, inset: CGRect)
    }

    /// What ReplayKit turned out to have recorded.
    enum Capture: Equatable {
        /// The app's window; `crop` is in video pixels.
        case window(crop: CGRect)
        /// The whole screen; `crop` is in video pixels.
        case screen(crop: CGRect)
        /// Neither shape matches.
        case unknown
    }

    enum ReframeError: Error {
        /// A plan of `.none` leaves the file alone, so there is nothing to render.
        case nothingToDo
        /// The source has no video track, or the crop misses the picture.
        case unreadable
        /// The export did not complete.
        case exportFailed
        /// DEBUG: `--uitest-reframe=fail`.
        case failedForTesting
    }

    /// 9:19.5, the shape of an iPhone take.
    static let phoneOutput = CGSize(width: 720, height: 1560)
    /// 9:16 with room for whole points. A region no wider than this is only cropped. Exactly 9:16 is 0.5625,
    /// but the 320 x 568 pt screen of an iPhone in Display Zoom is 0.5634, and its takes must stay untouched.
    static let widestPlainAspect: CGFloat = 0.565
    static let frameRate: Int32 = 30
    /// The canvas width at which the watermark has its iPhone size.
    static let watermarkReferenceWidth: CGFloat = 390
    /// How far the recorded video's aspect may be from the window's or the screen's and still match it.
    static let captureAspectTolerance: CGFloat = 0.02

    /// The part of the canvas that is recorded, in window coordinates.
    static func takeRegion(canvas: CGRect, surface: StageLayout.Surface) -> CGRect {
        guard canvas.width > 0, canvas.height > 0 else { return canvas }
        if canvas.width / canvas.height <= widestPlainAspect { return canvas }
        if surface == .wheel, canvas.width > canvas.height {
            // The wheel is a circle in the middle of the canvas: take the centred square around it.
            return CGRect(x: canvas.minX + (canvas.width - canvas.height) / 2, y: canvas.minY,
                          width: canvas.height, height: canvas.height)
        }
        return canvas
    }

    static func plan(region: CGRect, window: CGSize) -> Plan {
        guard region.width > 0, region.height > 0 else { return .none }
        let aspect = region.width / region.height
        let wholeWindow = abs(region.minX) <= 0.5 && abs(region.minY) <= 0.5
            && abs(region.maxX - window.width) <= 0.5 && abs(region.maxY - window.height) <= 0.5
        if wholeWindow, aspect <= widestPlainAspect { return .none }
        return scaledPlan(aspect: aspect)
    }

    /// 1 for `.none`; otherwise the factor that makes the mark the same share of the finished video as on an iPhone.
    static func watermarkScale(plan: Plan, region: CGRect) -> CGFloat {
        plan == .none ? 1 : region.width / watermarkReferenceWidth
    }

    static func capture(_ pending: PendingReframe, videoSize: CGSize) -> Capture {
        guard videoSize.width > 0, videoSize.height > 0 else { return .unknown }
        let videoAspect = videoSize.width / videoSize.height
        func matches(_ size: CGSize) -> Bool {
            guard size.width > 0, size.height > 0 else { return false }
            let aspect = size.width / size.height
            return abs(videoAspect - aspect) / aspect <= captureAspectTolerance
        }
        func scaled(_ rect: CGRect, by factor: CGFloat) -> CGRect {
            CGRect(x: rect.minX * factor, y: rect.minY * factor, width: rect.width * factor, height: rect.height * factor)
        }
        let window = Capture.window(crop: scaled(pending.region, by: videoSize.width / max(pending.windowSize.width, 1)))
        let inScreen = pending.region.offsetBy(dx: pending.windowFrameInScreen.minX, dy: pending.windowFrameInScreen.minY)
        let screen = Capture.screen(crop: scaled(inScreen, by: videoSize.width / max(pending.screenSize.width, 1)))
        switch (matches(pending.windowSize), matches(pending.screenSize)) {
        case (true, false): return window
        case (false, true): return screen
        case (false, false): return .unknown
        case (true, true):
            // A full-screen window (the two crops are then equal) or a smaller window with the screen's
            // shape: the pixel width tells them apart.
            let windowError = abs(pending.windowSize.width * pending.displayScale - videoSize.width)
            let screenError = abs(pending.screenSize.width * pending.displayScale - videoSize.width)
            return windowError <= screenError ? window : screen
        }
    }

    /// The whole frame, used when the capture is `.unknown`: letterboxed when it is wider than `widestPlainAspect`, left alone otherwise.
    static func fallbackPlan(videoSize: CGSize) -> Plan {
        guard videoSize.width > 0, videoSize.height > 0 else { return .none }
        let aspect = videoSize.width / videoSize.height
        return aspect <= widestPlainAspect ? .none : scaledPlan(aspect: aspect)
    }

    /// True when the stage changed size during a take by more than a point either way.
    static func shouldEndTake(sizeAtStart: CGSize, sizeNow: CGSize) -> Bool {
        abs(sizeAtStart.width - sizeNow.width) > 1 || abs(sizeAtStart.height - sizeNow.height) > 1
    }

    /// Writes the cropped (and, for `.letterbox`, fitted over blur) take to `output` (section 2.7, item 6).
    /// `crop` is in video pixels with a top-left origin. Audio is passed through untouched. `progress`
    /// reports 0...1 on the main queue. Cancelling the calling task cancels the export.
    static func reframe(source: URL, crop: CGRect, plan: Plan, to output: URL,
                        progress: @escaping (Double) -> Void) async throws {
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--uitest-reframe=fail") { throw ReframeError.failedForTesting }
        #endif
        let renderSize: CGSize
        let inset: CGRect?
        switch plan {
        case .none: throw ReframeError.nothingToDo
        case .crop(let size): renderSize = size; inset = nil
        case .letterbox(let size, let place): renderSize = size; inset = place
        }
        guard crop.width >= 1, crop.height >= 1, renderSize.width >= 2, renderSize.height >= 2 else {
            throw ReframeError.unreadable
        }
        let asset = AVURLAsset(url: source)
        let tracks = try await asset.loadTracks(withMediaType: .video)
        guard !tracks.isEmpty else { throw ReframeError.unreadable }

        let composition = AVMutableVideoComposition(asset: asset) { request in
            let frame = TakeFramer.render(request.sourceImage, crop: crop, renderSize: renderSize, inset: inset)
            request.finish(with: frame, context: nil)
        }
        composition.renderSize = renderSize
        composition.frameDuration = CMTime(value: 1, timescale: frameRate)

        try? FileManager.default.removeItem(at: output)
        guard let exporter = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality) else {
            throw ReframeError.exportFailed
        }
        exporter.videoComposition = composition
        exporter.outputURL = output
        exporter.outputFileType = .mp4
        exporter.shouldOptimizeForNetworkUse = true

        let reporter = Task {
            while !Task.isCancelled {
                let value = Double(exporter.progress)
                DispatchQueue.main.async { progress(value) }
                try? await Task.sleep(nanoseconds: 200_000_000)
            }
        }
        await withTaskCancellationHandler {
            await exporter.export()
        } onCancel: {
            exporter.cancelExport()
        }
        reporter.cancel()
        try Task.checkCancellation()
        guard exporter.status == .completed else { throw exporter.error ?? ReframeError.exportFailed }
        DispatchQueue.main.async { progress(1) }
    }

    /// One frame: the crop, scaled to the output (`.crop`), or fitted at `inset` over a blurred, darkened
    /// fill of the same crop (`.letterbox`). Core Image has a bottom-left origin; `crop` and `inset` are
    /// top-left.
    static func render(_ source: CIImage, crop: CGRect, renderSize: CGSize, inset: CGRect?) -> CIImage {
        let extent = source.extent
        let flipped = CGRect(x: crop.minX, y: extent.maxY - crop.maxY, width: crop.width, height: crop.height)
            .intersection(extent)
        guard !flipped.isNull, flipped.width >= 1, flipped.height >= 1 else { return source }
        let cropped = source.cropped(to: flipped)
            .transformed(by: CGAffineTransform(translationX: -flipped.minX, y: -flipped.minY))
        let output = CGRect(origin: .zero, size: renderSize)
        guard let inset else {
            return cropped
                .transformed(by: CGAffineTransform(scaleX: renderSize.width / flipped.width,
                                                   y: renderSize.height / flipped.height))
                .cropped(to: output)
        }
        // Foreground: the crop scaled to the inset's width, placed at the inset.
        let scale = inset.width / flipped.width
        let foreground = cropped
            .transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            .transformed(by: CGAffineTransform(translationX: inset.minX, y: renderSize.height - inset.maxY))
        // Background: the crop filling a quarter-size frame, blurred, scaled back up and darkened by 35%.
        let quarter = CGRect(x: 0, y: 0, width: renderSize.width / 4, height: renderSize.height / 4)
        let fill = max(quarter.width / flipped.width, quarter.height / flipped.height)
        let small = cropped
            .transformed(by: CGAffineTransform(scaleX: fill, y: fill))
        let centred = small
            .transformed(by: CGAffineTransform(translationX: (quarter.width - small.extent.width) / 2,
                                               y: (quarter.height - small.extent.height) / 2))
            .cropped(to: quarter)
        let background = centred
            .clampedToExtent()
            .applyingGaussianBlur(sigma: 9)
            .cropped(to: quarter)
            .transformed(by: CGAffineTransform(scaleX: 4, y: 4))
            .applyingFilter("CIColorMatrix", parameters: [
                "inputRVector": CIVector(x: 0.65, y: 0, z: 0, w: 0),
                "inputGVector": CIVector(x: 0, y: 0.65, z: 0, w: 0),
                "inputBVector": CIVector(x: 0, y: 0, z: 0.65, w: 0),
            ])
        return foreground.composited(over: background).cropped(to: output)
    }

    /// 720 wide and `720 / aspect` high, rounded to the nearest even number; cropped when the region is
    /// no wider than `widestPlainAspect`, fitted into the phone shape otherwise.
    private static func scaledPlan(aspect: CGFloat) -> Plan {
        let height = 2 * (phoneOutput.width / aspect / 2).rounded()
        if aspect <= widestPlainAspect {
            return .crop(output: CGSize(width: phoneOutput.width, height: height))
        }
        return .letterbox(
            output: phoneOutput,
            inset: CGRect(x: 0, y: (phoneOutput.height - height) / 2, width: phoneOutput.width, height: height))
    }
}

/// Everything needed to reframe a take later. Stored in the draft before capture starts.
struct PendingReframe: Codable, Equatable {
    /// The take region, in window points.
    var region: CGRect
    /// In points.
    var windowSize: CGSize
    /// In points, in the screen's coordinate space.
    var windowFrameInScreen: CGRect
    /// In points.
    var screenSize: CGSize
    var displayScale: CGFloat
    var attempts: Int = 0
}
