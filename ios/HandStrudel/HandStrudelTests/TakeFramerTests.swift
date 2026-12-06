import CoreGraphics
import XCTest
@testable import HandStrudel

// Owner: stage (written by the foundation). docs/ipad-native.md, sections 2.7 and 6.1.
// Still to be added by stage, with the code they test: a draft JSON without the new fields decodes with
// `pendingReframe == nil`, and the render test of `TakeFramer.reframe`.

final class TakeFramerTests: XCTestCase {
    private func rect(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
        CGRect(x: x, y: y, width: w, height: h)
    }

    private func letterbox(_ y: CGFloat, _ h: CGFloat) -> TakeFramer.Plan {
        .letterbox(output: CGSize(width: 720, height: 1560), inset: rect(0, y, 720, h))
    }

    func testTakeRegion() {
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(0, 0, 390, 844), surface: .wheel), rect(0, 0, 390, 844))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(96, 0, 1002, 834), surface: .wheel), rect(180, 0, 834, 834))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(96, 0, 1002, 834), surface: .full), rect(96, 0, 1002, 834))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(0, 0, 834, 1194), surface: .wheel), rect(0, 0, 834, 1194))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(0, 170, 320, 761), surface: .wheel), rect(0, 170, 320, 761))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(0, 64, 700, 546), surface: .wheel), rect(77, 64, 546, 546))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(0, 64, 320, 306), surface: .wheel), rect(7, 64, 306, 306))
        XCTAssertEqual(TakeFramer.takeRegion(canvas: rect(96, 0, 1174, 1024), surface: .wheel), rect(171, 0, 1024, 1024))
    }

    func testPhoneTakesAreLeftAlone() {
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 390, 844), window: CGSize(width: 390, height: 844)), .none)
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 375, 667), window: CGSize(width: 375, height: 667)), .none)
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 320, 568), window: CGSize(width: 320, height: 568)), .none)
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 440, 956), window: CGSize(width: 440, height: 956)), .none)
    }

    func testPlans() {
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 834, 1194), window: CGSize(width: 834, height: 1194)), letterbox(265, 1030))
        XCTAssertEqual(TakeFramer.plan(region: rect(180, 0, 834, 834), window: CGSize(width: 1194, height: 834)), letterbox(420, 720))
        XCTAssertEqual(TakeFramer.plan(region: rect(96, 0, 1002, 834), window: CGSize(width: 1194, height: 834)), letterbox(480, 600))
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 170, 320, 761), window: CGSize(width: 320, height: 1100)),
                       .crop(output: CGSize(width: 720, height: 1712)))
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 0, 590, 834), window: CGSize(width: 590, height: 834)), letterbox(271, 1018))
        XCTAssertEqual(TakeFramer.plan(region: rect(0, 88, 590, 616), window: CGSize(width: 590, height: 834)), letterbox(404, 752))
    }

    func testOutputHeightsAreEven() {
        for width in stride(from: CGFloat(300), through: 1400, by: 37) {
            for height in stride(from: CGFloat(300), through: 1400, by: 41) {
                let window = CGSize(width: 1400, height: 1400)
                switch TakeFramer.plan(region: rect(1, 1, width, height), window: window) {
                case .none:
                    XCTFail("a region smaller than the window is never left alone")
                case .crop(let output):
                    XCTAssertEqual(output.width, 720)
                    XCTAssertEqual(output.height.truncatingRemainder(dividingBy: 2), 0)
                    XCTAssertLessThanOrEqual(width / height, TakeFramer.widestPlainAspect)
                case .letterbox(let output, let inset):
                    XCTAssertEqual(output, TakeFramer.phoneOutput)
                    XCTAssertEqual(inset.height.truncatingRemainder(dividingBy: 2), 0)
                    XCTAssertEqual(inset.midY, 780, accuracy: 1e-9)
                    XCTAssertGreaterThanOrEqual(inset.minY, 0)
                }
            }
        }
    }

    func testWatermarkScale() {
        XCTAssertEqual(TakeFramer.watermarkScale(plan: .none, region: rect(0, 0, 390, 844)), 1)
        XCTAssertEqual(TakeFramer.watermarkScale(plan: .none, region: rect(0, 0, 430, 932)), 1)
        XCTAssertEqual(TakeFramer.watermarkScale(plan: letterbox(265, 1030), region: rect(0, 0, 834, 1194)), 2.138, accuracy: 1e-3)
        XCTAssertEqual(TakeFramer.watermarkScale(plan: letterbox(480, 600), region: rect(96, 0, 1002, 834)), 2.569, accuracy: 1e-3)
        XCTAssertEqual(TakeFramer.watermarkScale(plan: .crop(output: CGSize(width: 720, height: 1712)), region: rect(0, 170, 320, 761)),
                       0.821, accuracy: 1e-3)
    }

    func testCaptureOfAFullScreenWindow() {
        let pending = PendingReframe(region: rect(180, 0, 834, 834), windowSize: CGSize(width: 1194, height: 834),
                                     windowFrameInScreen: rect(0, 0, 1194, 834), screenSize: CGSize(width: 1194, height: 834),
                                     displayScale: 2)
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 2388, height: 1668)),
                       .window(crop: rect(360, 0, 1668, 1668)))
    }

    func testCaptureOfASmallerWindow() {
        let pending = PendingReframe(region: rect(77, 64, 546, 546), windowSize: CGSize(width: 700, height: 720),
                                     windowFrameInScreen: rect(247, 57, 700, 720), screenSize: CGSize(width: 1194, height: 834),
                                     displayScale: 2)
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 1400, height: 1440)),
                       .window(crop: rect(154, 128, 1092, 1092)))
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 2388, height: 1668)),
                       .screen(crop: rect(648, 242, 1092, 1092)))
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 1000, height: 1000)), .unknown)
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: .zero), .unknown)
    }

    func testCaptureOfAWindowWithTheScreensShape() {
        let pending = PendingReframe(region: rect(0, 0, 597, 417), windowSize: CGSize(width: 597, height: 417),
                                     windowFrameInScreen: rect(100, 100, 597, 417), screenSize: CGSize(width: 1194, height: 834),
                                     displayScale: 2)
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 1194, height: 834)),
                       .window(crop: rect(0, 0, 1194, 834)))
        XCTAssertEqual(TakeFramer.capture(pending, videoSize: CGSize(width: 2388, height: 1668)),
                       .screen(crop: rect(200, 200, 1194, 834)))
    }

    func testFallbackPlan() {
        XCTAssertEqual(TakeFramer.fallbackPlan(videoSize: CGSize(width: 2388, height: 1668)), letterbox(529, 502))
        XCTAssertEqual(TakeFramer.fallbackPlan(videoSize: CGSize(width: 720, height: 1560)), .none)
        XCTAssertEqual(TakeFramer.fallbackPlan(videoSize: .zero), .none)
    }

    func testShouldEndTake() {
        let size = CGSize(width: 1194, height: 834)
        XCTAssertFalse(TakeFramer.shouldEndTake(sizeAtStart: size, sizeNow: size))
        XCTAssertFalse(TakeFramer.shouldEndTake(sizeAtStart: size, sizeNow: CGSize(width: 1194.5, height: 834)))
        XCTAssertTrue(TakeFramer.shouldEndTake(sizeAtStart: size, sizeNow: CGSize(width: 834, height: 1194)))
        XCTAssertTrue(TakeFramer.shouldEndTake(sizeAtStart: size, sizeNow: CGSize(width: 1194, height: 800)))
    }

    func testPendingReframeSurvivesCoding() throws {
        let pending = PendingReframe(region: rect(77, 64, 546, 546), windowSize: CGSize(width: 700, height: 720),
                                     windowFrameInScreen: rect(247, 57, 700, 720), screenSize: CGSize(width: 1194, height: 834),
                                     displayScale: 2, attempts: 1)
        let decoded = try JSONDecoder().decode(PendingReframe.self, from: JSONEncoder().encode(pending))
        XCTAssertEqual(decoded, pending)
    }
}
