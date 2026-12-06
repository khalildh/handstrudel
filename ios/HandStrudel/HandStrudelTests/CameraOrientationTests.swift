import AVFoundation
import UIKit
import XCTest
@testable import HandStrudel

// Owner: stage (written by the foundation). docs/ipad-native.md, section 2.2.

final class CameraOrientationTests: XCTestCase {
    func testInterfaceOrientationsMapNameForName() {
        XCTAssertEqual(CameraOrientation.videoOrientation(for: .portrait), .portrait)
        XCTAssertEqual(CameraOrientation.videoOrientation(for: .portraitUpsideDown), .portraitUpsideDown)
        XCTAssertEqual(CameraOrientation.videoOrientation(for: .landscapeLeft), .landscapeLeft)
        XCTAssertEqual(CameraOrientation.videoOrientation(for: .landscapeRight), .landscapeRight)
    }

    func testUnknownIsPortrait() {
        XCTAssertEqual(CameraOrientation.videoOrientation(for: .unknown), .portrait)
    }
}
