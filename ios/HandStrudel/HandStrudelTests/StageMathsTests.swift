import XCTest
@testable import HandStrudel

// Owner: stage. Wheels, lanes, hand data and the instrument play rectangle against StageProjection and StageLayout (section 6.1).
// Registered in the project by the iPad foundation and empty until its owner fills it: docs/ipad-native.md.

final class StageMathsTests: XCTestCase {
    private func hand(x: Double, y: Double, pinch: Double = 1) -> HandData {
        HandData(x: x, y: y, spread: 0.5, pinch: pinch, pinchX: x, pinchY: y,
                 fist: 0, rotation: 0.5, thumbCurl: 0.5, indexCurl: 0.5, middleCurl: 0.5,
                 ringCurl: 0.5, pinkyCurl: 0.5, landmarks: [])
    }

    // MARK: Lanes

    /// On every iPhone the picture is only cropped left and right, so lanes read the raw y as before.
    func testPhoneLanesAreUnchanged() {
        let grid = GridModeManager()
        let drums = DrumModeManager()
        for step in 0...20 {
            let y = Double(step) / 20
            // Today's formula, written out.
            let normalized = 1 - max(0, min(1, (y - 0.15) / 0.65))
            XCTAssertEqual(grid.yToNoteIndex(y: y, noteCount: 7), max(0, min(6, Int(normalized * 7))), "y \(y)")
            let down = max(0, min(1, (y - 0.15) / 0.65))
            XCTAssertEqual(drums.yToDrumIndex(y: y), max(0, min(DrumModeManager.allDrums.count - 1,
                                                                  Int(down * Double(DrumModeManager.allDrums.count)))))
        }
    }

    /// In a landscape canvas the picture is cropped top and bottom; a hand at the canvas's top lane edge is
    /// at the projected camera y, and the lane padding comes from the layout.
    func testLandscapeLanesFollowTheProjection() {
        let grid = GridModeManager()
        grid.projection = StageProjection(videoAspect: 4.0 / 3.0, stageAspect: 4.0 / 3.0 * 1.2)
        grid.lanePadding = (0.10, 0.16)
        let projection = grid.projection
        // The middle of the top lane, in canvas units, back to the camera.
        let usable = 1 - 0.10 - 0.16
        let canvasY = 0.10 + usable / 14
        let cameraY = Double(projection.camera(fromStage: CGPoint(x: 0.5, y: canvasY)).y)
        XCTAssertEqual(grid.yToNoteIndex(y: cameraY, noteCount: 7), 6, "the top lane is the highest note")
        let bottomY = Double(projection.camera(fromStage: CGPoint(x: 0.5, y: 1 - 0.16 - usable / 14)).y)
        XCTAssertEqual(grid.yToNoteIndex(y: bottomY, noteCount: 7), 0)
    }

    func testLearnLanesTakeThePadding() {
        let lane = LearnLaneLayout.cameraLane(y: 0.12, noteCount: 7, videoAspect: 1, viewportAspect: 1, top: 0.10, bottom: 0.16)
        XCTAssertEqual(lane, 6)
        XCTAssertNil(LearnLaneLayout.cameraLane(y: 0.12, noteCount: 7, videoAspect: 1, viewportAspect: 1))
    }

    // MARK: Wheels (1.12 item 1)

    /// The Split and Scale wheels take air hands out to `geometry.radius`; the radial wheel keeps 0.92.
    func testSplitWheelRimIsTheGeometryRadius() {
        let manager = ChordMelodyModeManager()
        manager.videoAspect = 1
        manager.screenAspect = 1
        // 0.47 of the canvas out from the centre, up and to the left (the chord half): outside a 0.92 rim
        // (0.46), inside the 1.0 rim (0.5).
        let angle = 300.0 * Double.pi / 180
        let reach = hand(x: 0.5 + 0.47 * sin(angle), y: 0.5 - 0.47 * cos(angle))
        manager.layout = .split
        manager.geometry = .standard
        let split = manager.currentZones(hands: HandsState(left: reach, right: nil))
        XCTAssertNotNil(split.chordDegree, "the split wheel's rim is at 1.0")
    }

    // MARK: Hand data

    func testHandDataIsUnchangedForThePortraitBuffer() {
        let landmarks = (0..<21).map { i in HandLandmark(x: 0.3 + Double(i % 5) * 0.03, y: 0.5 - Double(i / 5) * 0.04, z: 0) }
        let a = HandTrackingManager.makeHandData(landmarks: landmarks)
        let b = HandTrackingManager.makeHandData(landmarks: landmarks, videoAspect: 0.75)
        XCTAssertEqual(a.spread, b.spread)
        XCTAssertEqual(a.pinch, b.pinch)
        XCTAssertEqual(a.rotation, b.rotation)
        XCTAssertEqual(a.indexCurl, b.indexCurl)
    }

    func testHandDataScalesDifferencesInALandscapeBuffer() {
        // A horizontal thumb-to-pinky span of 0.1 of a 4:3 buffer reads 0.1333 after scaling.
        var landmarks = (0..<21).map { _ in HandLandmark(x: 0.5, y: 0.5, z: 0) }
        landmarks[20] = HandLandmark(x: 0.6, y: 0.5, z: 0)
        let data = HandTrackingManager.makeHandData(landmarks: landmarks, videoAspect: 4.0 / 3.0)
        XCTAssertEqual(data.spread, min(1, 0.1 * 4.0 / 3.0 * 2.8), accuracy: 1e-9)
    }

    // MARK: Instrument play rectangle (section 2.4)

    func testPlayRectOnPhoneMatchesTodaysInsets() {
        let rect = InstrumentSurfaceGeometry.playRect(canvas: CGSize(width: 393, height: 852), safeTop: 59, safeBottom: 34,
                                                      barsOverCanvas: true)
        XCTAssertEqual(rect, CGRect(x: 14, y: 59 + 96, width: 393 - 28, height: 852 - 59 - 96 - 34 - 140))
    }

    func testPlayRectBesideTheBarsKeepsAPlayableAspect() {
        let wide = InstrumentSurfaceGeometry.playRect(canvas: CGSize(width: 1000, height: 400), safeTop: 0, safeBottom: 0,
                                                      barsOverCanvas: false, regular: true)
        XCTAssertEqual(wide.height, 368)
        XCTAssertLessThanOrEqual(wide.width / wide.height, 1.5 + 1e-9)
        XCTAssertEqual(wide.midX, 500, accuracy: 1)
        let tall = InstrumentSurfaceGeometry.playRect(canvas: CGSize(width: 400, height: 1000), safeTop: 0, safeBottom: 0,
                                                      barsOverCanvas: false, regular: true)
        XCTAssertGreaterThanOrEqual(tall.width / tall.height, 0.6 - 1e-9)
        XCTAssertEqual(tall.midY, 500, accuracy: 1)
    }

    // MARK: Projection of the instrument surface

    @MainActor
    func testInstrumentScreenPointMatchesTheProjection() {
        let point = InstrumentSurfaceModeController.screenPoint(x: 0.5, y: 0.25, screen: CGSize(width: 1000, height: 750),
                                                                 videoAspect: 0.75)
        // Video narrower than the canvas: cropped top and bottom, x passes through.
        XCTAssertEqual(point.x, 500, accuracy: 1e-6)
        let visible = 0.75 / (1000.0 / 750.0)
        XCTAssertEqual(point.y, ((0.25 - 0.5) / visible + 0.5) * 750, accuracy: 1e-6)
    }
}
