import CoreGraphics
import XCTest
@testable import HandStrudel

// Owner: stage (written by the foundation). docs/ipad-native.md, sections 2.3 and 6.1.

final class StageProjectionTests: XCTestCase {
    private let pairs: [(video: CGFloat, stage: CGFloat)] = [
        (0.75, 390.0 / 844.0), (0.75, 834.0 / 1194.0), (4.0 / 3.0, 1002.0 / 834.0), (4.0 / 3.0, 622.0 / 834.0),
        (0.75, 1.0), (4.0 / 3.0, 4.0 / 3.0),
    ]

    func testPhonePictureIsCroppedLeftAndRight() {
        let projection = StageProjection(videoAspect: 0.75, stageAspect: 390.0 / 844.0)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.1919, y: 0.3)).x, 0, accuracy: 1e-3)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.8081, y: 0.3)).x, 1, accuracy: 1e-3)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.2, y: 0.3)).y, 0.3, accuracy: 1e-12)
        XCTAssertEqual(projection.visibleHeight, 1)
    }

    func testVisibleWidths() {
        XCTAssertEqual(StageProjection(videoAspect: 0.75, stageAspect: 834.0 / 1194.0).visibleWidth, 0.9313, accuracy: 1e-4)
        XCTAssertEqual(StageProjection(videoAspect: 4.0 / 3.0, stageAspect: 622.0 / 834.0).visibleWidth, 0.5594, accuracy: 1e-4)
        let landscape = StageProjection(videoAspect: 4.0 / 3.0, stageAspect: 1002.0 / 834.0)
        XCTAssertEqual(landscape.stage(fromCamera: CGPoint(x: 0.0495, y: 0.5)).x, 0, accuracy: 1e-3)
    }

    func testPortraitPictureOnASquareStageIsCroppedTopAndBottom() {
        let projection = StageProjection(videoAspect: 0.75, stageAspect: 1)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.4, y: 0.125)).y, 0, accuracy: 1e-12)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.4, y: 0.875)).y, 1, accuracy: 1e-12)
        XCTAssertEqual(projection.stage(fromCamera: CGPoint(x: 0.4, y: 0.5)).x, 0.4, accuracy: 1e-12)
        XCTAssertEqual(projection.visibleWidth, 1)
    }

    func testEqualAspectsChangeNothing() {
        let point = CGPoint(x: 0.13, y: 0.87)
        let results = [
            StageProjection(videoAspect: 0.75, stageAspect: 0.75).stage(fromCamera: point),
            StageProjection.identity.stage(fromCamera: point),
            StageProjection.identity.camera(fromStage: point),
        ]
        for result in results {
            XCTAssertEqual(result.x, point.x, accuracy: 1e-12)
            XCTAssertEqual(result.y, point.y, accuracy: 1e-12)
        }
    }

    func testCentreStaysCentreAndTheInverseInverts() {
        for pair in pairs {
            let projection = StageProjection(videoAspect: pair.video, stageAspect: pair.stage)
            let centre = projection.stage(fromCamera: CGPoint(x: 0.5, y: 0.5))
            XCTAssertEqual(centre.x, 0.5, accuracy: 1e-12)
            XCTAssertEqual(centre.y, 0.5, accuracy: 1e-12)
            for column in 0...10 {
                for row in 0...10 {
                    let point = CGPoint(x: CGFloat(column) / 10, y: CGFloat(row) / 10)
                    let back = projection.camera(fromStage: projection.stage(fromCamera: point))
                    XCTAssertEqual(back.x, point.x, accuracy: 1e-9)
                    XCTAssertEqual(back.y, point.y, accuracy: 1e-9)
                }
            }
        }
    }

    func testPointsAreTheNormalisedResultTimesTheSize() {
        let size = CGSize(width: 1002, height: 834)
        let projection = StageProjection(videoSize: CGSize(width: 480, height: 360), canvasSize: size)
        XCTAssertEqual(projection.videoAspect, 4.0 / 3.0, accuracy: 1e-12)
        XCTAssertEqual(projection.stageAspect, 1002.0 / 834.0, accuracy: 1e-12)
        let camera = CGPoint(x: 0.3, y: 0.7)
        let normalised = projection.stage(fromCamera: camera)
        let point = projection.point(fromCamera: camera, in: size)
        XCTAssertEqual(point.x, normalised.x * 1002, accuracy: 1e-9)
        XCTAssertEqual(point.y, normalised.y * 834, accuracy: 1e-9)
    }

    func testSizesWithAZeroSideCountAsSquare() {
        XCTAssertEqual(StageProjection(videoSize: .zero, canvasSize: .zero), .identity)
        XCTAssertEqual(StageProjection(videoAspect: 0, stageAspect: -1), .identity)
    }
}
