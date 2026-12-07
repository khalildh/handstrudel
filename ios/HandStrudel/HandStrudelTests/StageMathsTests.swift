import XCTest
import SwiftUI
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

    // MARK: - The table of section 6.1

    /// (video aspect, canvas aspect): iPhone, iPad portrait, iPad landscape, iPad landscape with the panel,
    /// a square canvas and equal aspects.
    private static let pairs: [(video: CGFloat, stage: CGFloat)] = [
        (0.75, 0.4621), (0.75, 0.6985), (4.0 / 3.0, 1.2014), (4.0 / 3.0, 0.7458), (0.75, 1.0), (4.0 / 3.0, 4.0 / 3.0),
    ]
    private static let paddings: [(top: Double, bottom: Double)] = [(0.15, 0.20), (0.10, 0.16)]

    /// The camera point of a point on the drawn wheel: `angle` in degrees clockwise from 12 o'clock and
    /// `radius` in drawn wheel radii. The overlay draws the wheel at `min(w, h) / 2 * fraction` around the
    /// canvas centre.
    private func cameraPoint(angle: Double, radius: Double, fraction: Double,
                             _ pair: (video: CGFloat, stage: CGFloat)) -> CGPoint {
        let aspect = Double(pair.stage)
        let r = radius * min(0.5 * aspect, 0.5) * fraction
        let a = angle * .pi / 180
        let stage = CGPoint(x: 0.5 + r * sin(a) / aspect, y: 0.5 - r * cos(a))
        return StageProjection(videoAspect: pair.video, stageAspect: pair.stage).camera(fromStage: stage)
    }

    private func wheel(_ layout: ChordMelodyModeManager.Layout,
                       _ pair: (video: CGFloat, stage: CGFloat)) -> ChordMelodyModeManager {
        let manager = ChordMelodyModeManager()
        manager.layout = layout
        manager.geometry = .standard
        manager.videoAspect = pair.video
        manager.screenAspect = pair.stage
        return manager
    }

    private func fraction(_ layout: ChordMelodyModeManager.Layout) -> Double {
        layout == .radial ? ChordMelodyModeManager.radialRadiusFraction : WheelGeometry.standard.radius
    }

    /// The centre of every drawn wedge, at 70% of the wheel radius, picks that wedge, for every pair.
    func testEveryWedgeCentreReadsItsWedge() {
        for pair in Self.pairs {
            for layout in [ChordMelodyModeManager.Layout.radial, .split, .scale] {
                let manager = wheel(layout, pair)
                let chords = manager.zoneCount
                let melody = 9  // the melody wedge count before the first tick
                for zone in 0..<chords {
                    let angle = layout == .radial
                        ? Double(zone) * 360 / Double(chords)
                        : 360 - (Double(zone) + 0.5) / Double(chords) * 180
                    let p = cameraPoint(angle: angle, radius: 0.7, fraction: fraction(layout), pair)
                    let zones = manager.currentZones(hands: HandsState(left: hand(x: Double(p.x), y: Double(p.y)), right: nil))
                    // `currentZones` reports the chord wedge (zone) index.
                    XCTAssertEqual(zones.chordDegree, zone,
                                   "\(layout) chord wedge \(zone), video \(pair.video), canvas \(pair.stage)")
                    XCTAssertFalse(manager.chordResting)
                }
                for wedge in 0..<melody {
                    let angle = layout == .radial
                        ? Double(wedge) * 360 / Double(melody)
                        : (Double(wedge) + 0.5) / Double(melody) * 180
                    let expected = layout == .radial ? wedge : melody - 1 - wedge
                    let p = cameraPoint(angle: angle, radius: 0.7, fraction: fraction(layout), pair)
                    let zones = manager.currentZones(hands: HandsState(left: nil, right: hand(x: Double(p.x), y: Double(p.y))))
                    XCTAssertEqual(zones.melodyLane, expected,
                                   "\(layout) melody wedge \(wedge), video \(pair.video), canvas \(pair.stage)")
                    XCTAssertFalse(manager.melodyResting)
                }
            }
        }
    }

    /// The engine's rim is the drawn rim: 99% of the drawn radius is inside the wheel and 101% outside;
    /// the canvas centre is the rest zone.
    func testTheWheelRimAndRestZoneAreWhereTheyAreDrawn() {
        for pair in Self.pairs {
            for layout in [ChordMelodyModeManager.Layout.radial, .split, .scale] {
                let manager = wheel(layout, pair)
                for angle in stride(from: 0.0, to: 360, by: 45) {
                    let inside = cameraPoint(angle: angle, radius: 0.99, fraction: fraction(layout), pair)
                    let outside = cameraPoint(angle: angle, radius: 1.01, fraction: fraction(layout), pair)
                    let context = "\(layout) at \(angle) degrees, video \(pair.video), canvas \(pair.stage)"
                    XCTAssertLessThan(manager.radialVector(x: Double(inside.x), y: Double(inside.y)).radius, 1, context)
                    XCTAssertGreaterThan(manager.radialVector(x: Double(outside.x), y: Double(outside.y)).radius, 1, context)
                }
                let centre = hand(x: 0.5, y: 0.5)
                _ = manager.currentZones(hands: HandsState(left: centre, right: centre))
                XCTAssertTrue(manager.chordResting, "\(layout): the canvas centre rests the chord hand")
                XCTAssertTrue(manager.melodyResting, "\(layout): the canvas centre rests the melody hand")
            }
        }
    }

    /// Grid, drums, Learn and the chord-melody lanes: the centre of every drawn lane, taken back to the camera,
    /// is that lane for the engine and for the view, for every pair and both paddings. This ties the drawn
    /// lanes (`StageLanes`, with the layout's padding) to the lane managers.
    func testLanesAreDrawnWhereTheEngineMapsThem() {
        for pair in Self.pairs {
            let projection = StageProjection(videoAspect: pair.video, stageAspect: pair.stage)
            for padding in Self.paddings {
                let top = CGFloat(padding.top), bottom = CGFloat(padding.bottom)
                let grid = GridModeManager()
                grid.projection = projection
                grid.lanePadding = padding
                let drums = DrumModeManager()
                drums.projection = projection
                drums.lanePadding = padding
                let halves = ChordMelodyModeManager()
                halves.videoAspect = pair.video
                halves.screenAspect = pair.stage
                halves.lanePadding = padding
                let context = "video \(pair.video), canvas \(pair.stage), padding \(padding)"
                for count in [7, 10, 15] {
                    for row in 0..<count {
                        let rect = StageLanes.rowRect(row, count: count, top: top, bottom: bottom)
                        let camera = projection.camera(fromStage: CGPoint(x: 0.5, y: rect.midY))
                        let drawn = StageLanes.row(stageY: projection.stage(fromCamera: camera).y, count: count,
                                                   top: top, bottom: bottom)
                        XCTAssertEqual(drawn, row, "view lane \(row) of \(count), \(context)")
                        XCTAssertEqual(grid.yToNoteIndex(y: Double(camera.y), noteCount: count), count - 1 - row,
                                       "grid lane \(row) of \(count), \(context)")
                        XCTAssertEqual(halves.yToMelodyLane(Double(camera.y), noteCount: count), count - 1 - row,
                                       "melody lane \(row) of \(count), \(context)")
                        XCTAssertEqual(LearnLaneLayout.cameraLane(y: Double(camera.y), noteCount: count,
                                                                  videoAspect: Double(pair.video),
                                                                  viewportAspect: Double(pair.stage),
                                                                  top: padding.top, bottom: padding.bottom),
                                       count - 1 - row, "Learn lane \(row) of \(count), \(context)")
                    }
                }
                let drumCount = DrumModeManager.allDrums.count
                for row in 0..<drumCount {
                    let rect = StageLanes.rowRect(row, count: drumCount, top: top, bottom: bottom)
                    let camera = projection.camera(fromStage: CGPoint(x: 0.5, y: rect.midY))
                    XCTAssertEqual(drums.yToDrumIndex(y: Double(camera.y)), row, "drum lane \(row), \(context)")
                }
            }
        }
    }

    /// The padding the views draw with (`StageLayout.laneTop` / `laneBottom`) is the padding the engine copies
    /// into every lane manager, with the bars over the canvas, beside it and in rails chrome.
    @MainActor
    func testTheEngineMapsLanesWithTheLayoutsPadding() {
        let engine = EngineController()
        let windows: [(CGSize, LayoutMode, Double, Double)] = [
            (CGSize(width: 390, height: 844), .compact, 0.15, 0.20),
            (CGSize(width: 834, height: 1194), .regular, 0.15, 0.20),
            (CGSize(width: 1194, height: 834), .wide, 0.10, 0.16),
            (CGSize(width: 700, height: 720), .regular, 0.10, 0.16),
        ]
        for (size, mode, top, bottom) in windows {
            let layout = StageLayout.make(container: size, safeArea: EdgeInsets(), mode: mode, panelOpen: false)
            XCTAssertEqual(Double(layout.laneTop), top, accuracy: 1e-9, "\(size)")
            XCTAssertEqual(Double(layout.laneBottom), bottom, accuracy: 1e-9, "\(size)")
            engine.updateStageLayout(layout)
            for padding in [engine.gridModeManager.lanePadding, engine.drumModeManager.lanePadding,
                            engine.chordMelodyModeManager.lanePadding] {
                XCTAssertEqual(padding.top, Double(layout.laneTop), accuracy: 1e-9, "\(size)")
                XCTAssertEqual(padding.bottom, Double(layout.laneBottom), accuracy: 1e-9, "\(size)")
            }
        }
    }

    /// The same physical hand seen in a portrait (360 x 480) and a landscape (480 x 360) buffer gives the same
    /// gestures and rotation, tilted 0, 30 and 90 degrees.
    func testHandDataIsTheSameInPortraitAndLandscapeBuffers() {
        // A hand in buffer pixels around its wrist: four rows of five landmarks, about 60 px across.
        // Kept in plain Doubles with one operation per line: the type checker gives up on the mixed expressions.
        var shape: [(x: Double, y: Double)] = []
        for i in 0..<21 {
            let x: Double = Double(i % 5) * 9 - 18
            let y: Double = Double(i / 5) * -14
            shape.append((x: x, y: y))
        }
        for degrees in [0.0, 30.0, 90.0] {
            let a: Double = degrees * Double.pi / 180
            let c: Double = cos(a)
            let sn: Double = sin(a)
            var portrait: [HandLandmark] = []
            var landscape: [HandLandmark] = []
            for point in shape {
                let tx: Double = point.x * c - point.y * sn
                let ty: Double = point.x * sn + point.y * c
                portrait.append(HandLandmark(x: (180 + tx) / 360, y: (260 + ty) / 480, z: 0))
                landscape.append(HandLandmark(x: (240 + tx) / 480, y: (200 + ty) / 360, z: 0))
            }
            let p = HandTrackingManager.makeHandData(landmarks: portrait, videoAspect: 0.75)
            let l = HandTrackingManager.makeHandData(landmarks: landscape, videoAspect: 4.0 / 3.0)
            let context = "tilted \(degrees) degrees"
            XCTAssertEqual(p.spread, l.spread, accuracy: 0.01, context)
            XCTAssertEqual(p.pinch, l.pinch, accuracy: 0.01, context)
            XCTAssertEqual(p.fist, l.fist, accuracy: 0.01, context)
            XCTAssertEqual(p.thumbCurl, l.thumbCurl, accuracy: 0.01, context)
            XCTAssertEqual(p.indexCurl, l.indexCurl, accuracy: 0.01, context)
            XCTAssertEqual(p.middleCurl, l.middleCurl, accuracy: 0.01, context)
            XCTAssertEqual(p.ringCurl, l.ringCurl, accuracy: 0.01, context)
            XCTAssertEqual(p.pinkyCurl, l.pinkyCurl, accuracy: 0.01, context)
            let portraitTurn: Double = p.rotation * 2 * Double.pi
            let landscapeTurn: Double = l.rotation * 2 * Double.pi
            XCTAssertEqual(portraitTurn, landscapeTurn, accuracy: 0.01, context)
            XCTAssertGreaterThan(p.spread, 0.05, "the fixture is not degenerate")
            XCTAssertLessThan(p.spread, 1, "the fixture is not clamped")
        }
    }
}
