import AVFoundation
import CoreGraphics

// Owner: integrator. The clip writer behind `--uitest-fake-recorder` and the render test of TakeFramerTests
// (docs/ipad-native.md, section 4.6). The signature is fixed. The body is still to be written: the stage
// workstream writes it together with the fake recorder, which is the first code that calls it.

#if DEBUG
enum TakeFixture {
    enum WriteError: Error {
        /// The writer has not been written yet.
        case notImplemented
    }

    /// AVAssetWriter: H.264 video of `pixelSize` at 30 fps with one AAC audio track, `duration` seconds long.
    static func write(to url: URL, pixelSize: CGSize, duration: TimeInterval) async throws {
        throw WriteError.notImplemented
    }
}
#endif
