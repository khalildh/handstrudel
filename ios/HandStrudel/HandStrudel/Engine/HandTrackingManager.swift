import AVFoundation
import os
import OSLog
import Vision
import UIKit

struct HandLandmark {
    let x: Double
    let y: Double
    let z: Double
}

struct HandData {
    let x: Double
    let y: Double
    let spread: Double
    let pinch: Double
    let pinchX: Double  // midpoint of thumb tip + index tip
    let pinchY: Double
    let fist: Double
    let rotation: Double
    let thumbCurl: Double
    let indexCurl: Double
    let middleCurl: Double
    let ringCurl: Double
    let pinkyCurl: Double
    let landmarks: [HandLandmark]

    /// Count of extended fingers (curl > 0.6 = up)
    var fingersUp: Int {
        let threshold = 0.6
        var count = 0
        if thumbCurl > threshold { count += 1 }
        if indexCurl > threshold { count += 1 }
        if middleCurl > threshold { count += 1 }
        if ringCurl > threshold { count += 1 }
        if pinkyCurl > threshold { count += 1 }
        return count
    }

    func value(for axisKey: String) -> Double? {
        switch axisKey {
        case "x": return x
        case "y": return y
        case "spread": return spread
        case "pinch": return pinch
        case "fist": return fist
        case "rotation": return rotation
        case "thumbCurl": return thumbCurl
        case "indexCurl": return indexCurl
        case "middleCurl": return middleCurl
        case "ringCurl": return ringCurl
        case "pinkyCurl": return pinkyCurl
        default: return nil
        }
    }
}

struct HandsState {
    var left: HandData?
    var right: HandData?
}

enum CameraImageRotation: Int, CaseIterable {
    case upright, clockwise, inverted, counterclockwise

    var visionOrientation: CGImagePropertyOrientation {
        switch self {
        case .upright: return .up
        case .clockwise: return .right
        case .inverted: return .down
        case .counterclockwise: return .left
        }
    }

    var transform: CGAffineTransform {
        CGAffineTransform(rotationAngle: CGFloat(rawValue) * .pi / 2)
    }

    func orientedSize(_ size: CGSize) -> CGSize {
        rawValue.isMultiple(of: 2) ? size : CGSize(width: size.height, height: size.width)
    }

    var next: Self {
        Self(rawValue: (rawValue + 1) % Self.allCases.count) ?? .upright
    }
}

final class HandTrackingManager: NSObject, ObservableObject {
    enum CameraIssue {
        case permissionDenied, restricted, unavailable, interrupted
        /// iPad: the camera stops while another app shares the screen (docs/ipad-native.md 1.12 item 4).
        case multitasking

        var message: String {
            switch self {
            case .permissionDenied: return "Camera access is off. You can still play by touch."
            case .restricted: return "Camera use is restricted. You can still play by touch."
            case .unavailable: return "Camera unavailable. You can still play by touch."
            case .interrupted: return "Camera in use. You can still play by touch."
            case .multitasking:
                return "The camera pauses while another app is on screen. You can still play by touch."
            }
        }
    }

    private let captureSession = AVCaptureSession()
    private let videoOutput = AVCaptureVideoDataOutput()
    private let handPoseRequest = VNDetectHumanHandPoseRequest()
    private let processingQueue = DispatchQueue(label: "hand-tracking", qos: .userInteractive)
    private let logger = Logger(subsystem: "com.handstrudel.app", category: "HandTracking")
    private var reportedVisionError = false
    private let frameRotation = OSAllocatedUnfairLock(initialState: CameraImageRotation.upright)
    private var rotationPreferenceKey: String?

    var previewLayer: AVCaptureVideoPreviewLayer?
    var onHandsUpdate: ((HandsState) -> Void)?
    var onCameraAccessBlocked: (() -> Void)?
    @Published private(set) var cameraIssue: CameraIssue?
    @Published private(set) var cameraRotation: CameraImageRotation = .upright
    private var requestingCamera = false
    private var wantsCamera = false
    private var captureGeneration = 0
    private let captureQueue = DispatchQueue(label: "hand-tracking.capture", qos: .userInitiated)

    @Published var isRunning = false
    var videoWidth: CGFloat = 480
    var videoHeight: CGFloat = 640
    /// The window's interface orientation, which the capture connections follow on iPad (section 2.2).
    /// iPhone is portrait only, so it stays `.portrait` there.
    private(set) var interfaceOrientation: UIInterfaceOrientation = .portrait
    /// iOS 17 and later on iPad: the `AVCaptureDevice.RotationCoordinator` the capture follows, and the
    /// observation of its preview angle (section 2.2). nil on iPhone, on the Mac and on iOS 16.
    private var rotationCoordinator: AnyObject?
    private var rotationObservation: NSKeyValueObservation?
    private var appliedRotationAngle: CGFloat?

    override init() {
        super.init()
        handPoseRequest.maximumHandCount = 2
        NotificationCenter.default.addObserver(self, selector: #selector(captureInterrupted),
                                               name: AVCaptureSession.wasInterruptedNotification, object: captureSession)
        NotificationCenter.default.addObserver(self, selector: #selector(captureRecovered),
                                               name: AVCaptureSession.interruptionEndedNotification, object: captureSession)
    }

    func startSession() {
        wantsCamera = true
        guard !isRunning, !requestingCamera else { return }
        cameraIssue = nil

        #if DEBUG
        // Promo-video mode: scripted hands instead of the camera.
        // startSession is always called from the main actor (EngineController).
        let usedDemo: Bool = MainActor.assumeIsolated {
            guard let demo = DemoDirector.shared else { return false }
            demo.startHands(tracker: self)
            return true
        }
        if usedDemo {
            isRunning = true
            return
        }
        #endif

        // Request camera permission first
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .notDetermined:
            requestingCamera = true
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    guard let self else { return }
                    self.requestingCamera = false
                    guard self.wantsCamera else { return }
                    if granted { self.setupAndStart() }
                    else { self.reportBlockedCameraAccess(.permissionDenied) }
                }
            }
            return
        case .authorized:
            setupAndStart()
        case .denied:
            reportBlockedCameraAccess(.permissionDenied)
        case .restricted:
            reportBlockedCameraAccess(.restricted)
        @unknown default:
            cameraIssue = .unavailable
            return
        }
    }

    private func reportBlockedCameraAccess(_ issue: CameraIssue) {
        wantsCamera = false
        cameraIssue = issue
        onCameraAccessBlocked?()
    }

    private func setupAndStart() {
        guard !isRunning else { return }

        if previewLayer != nil { runCapture(); return }
        let runsOnMac = ProcessInfo.processInfo.isiOSAppOnMac
        // Mac cameras need not advertise a front-facing iPhone camera type.
        let device = runsOnMac
            ? AVCaptureDevice.default(for: .video)
            : AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front)
        guard let device,
              let input = try? AVCaptureDeviceInput(device: device) else {
            cameraIssue = .unavailable
            return
        }
        if !runsOnMac, device.activeFormat.isCenterStageSupported {
            // Center Stage would crop and pan the picture under the player's hands.
            AVCaptureDevice.centerStageControlMode = .app
            AVCaptureDevice.isCenterStageEnabled = false
        }
        if runsOnMac {
            let key = "mac.camera.rotation.\(device.uniqueID)"
            rotationPreferenceKey = key
            let fallback: CameraImageRotation = device.deviceType == .builtInWideAngleCamera ? .counterclockwise : .upright
            let stored = (UserDefaults.standard.object(forKey: key) as? Int).flatMap(CameraImageRotation.init(rawValue:))
            applyRotation(stored ?? fallback)
        }

        captureSession.beginConfiguration()
        captureSession.sessionPreset = .medium
        if captureSession.isMultitaskingCameraAccessSupported {
            captureSession.isMultitaskingCameraAccessEnabled = true
        }

        guard captureSession.canAddInput(input) else {
            captureSession.commitConfiguration()
            cameraIssue = .unavailable
            return
        }
        captureSession.addInput(input)

        videoOutput.alwaysDiscardsLateVideoFrames = true
        guard captureSession.canAddOutput(videoOutput) else {
            captureSession.removeInput(input)
            captureSession.commitConfiguration()
            cameraIssue = .unavailable
            return
        }
        captureSession.addOutput(videoOutput)

        guard let outputConnection = videoOutput.connection(with: .video) else {
            captureSession.removeOutput(videoOutput)
            captureSession.removeInput(input)
            captureSession.commitConfiguration()
            cameraIssue = .unavailable
            return
        }
        videoOutput.setSampleBufferDelegate(self, queue: processingQueue)

        var horizonAngle: CGFloat?
        if runsOnMac, #available(iOS 17.0, *) {
            let rotation = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: nil)
            horizonAngle = rotation.videoRotationAngleForHorizonLevelCapture
        }
        configureVideoConnection(outputConnection, runsOnMac: runsOnMac, horizonAngle: horizonAngle, mirrored: true)
        captureSession.commitConfiguration()

        let layer = AVCaptureVideoPreviewLayer(session: captureSession)
        layer.videoGravity = .resizeAspectFill
        if let connection = layer.connection {
            configureVideoConnection(connection, runsOnMac: runsOnMac, horizonAngle: horizonAngle,
                                     mirrored: outputConnection.isVideoMirrored)
        }
        self.previewLayer = layer
        if !runsOnMac, UIDevice.current.userInterfaceIdiom == .pad, #available(iOS 17.0, *) {
            followRotationCoordinator(device: device, previewLayer: layer)
        }

        runCapture()
    }

    private func configureVideoConnection(
        _ connection: AVCaptureConnection, runsOnMac: Bool, horizonAngle: CGFloat?, mirrored: Bool
    ) {
        // The iOS compatibility layer can apply a phone-oriented default even
        // to a Mac webcam. Make the same upright orientation explicit for
        // both captured pixels and the preview rather than inheriting it.
        if let horizonAngle, #available(iOS 17.0, *), connection.isVideoRotationAngleSupported(horizonAngle) {
            connection.videoRotationAngle = horizonAngle
        } else if connection.isVideoOrientationSupported {
            connection.videoOrientation = runsOnMac
                ? .landscapeRight : CameraOrientation.videoOrientation(for: interfaceOrientation)
        }
        if connection.isVideoMirroringSupported {
            connection.automaticallyAdjustsVideoMirroring = false
            connection.isVideoMirrored = mirrored
        }
    }

    /// iOS 17 and later, iPad: the preview and the data output both take the rotation coordinator's preview
    /// angle, so the Vision buffers are upright exactly as the picture on screen is. The coordinator follows
    /// every turn, including a 180 degree one, which changes neither the window size nor the size class.
    @available(iOS 17.0, *)
    private func followRotationCoordinator(device: AVCaptureDevice, previewLayer: AVCaptureVideoPreviewLayer) {
        let coordinator = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: previewLayer)
        rotationCoordinator = coordinator
        rotationObservation = coordinator.observe(\.videoRotationAngleForHorizonLevelPreview,
                                                  options: [.initial, .new]) { [weak self] coordinator, _ in
            let angle = coordinator.videoRotationAngleForHorizonLevelPreview
            DispatchQueue.main.async { self?.applyVideoRotationAngle(angle) }
        }
    }

    @available(iOS 17.0, *)
    private func applyVideoRotationAngle(_ angle: CGFloat) {
        guard angle != appliedRotationAngle else { return }
        appliedRotationAngle = angle
        let preview = previewLayer?.connection
        // Both connections in one block on the capture queue, so the preview and the buffers never disagree.
        captureQueue.async { [weak self] in
            guard let self else { return }
            for connection in [preview, self.videoOutput.connection(with: .video)].compactMap({ $0 })
            where connection.isVideoRotationAngleSupported(angle) {
                connection.videoRotationAngle = angle
            }
        }
        // Landmarks from the old orientation no longer line up with the picture.
        onHandsUpdate?(HandsState())
    }

    /// Turn the captured picture and the preview with the window (iPad, iOS 16). The preview view calls it on
    /// layout, when it joins a window, and on every device-orientation notification (on the next run-loop turn
    /// and again 0.6 s later). It does nothing on iPhone, on the Mac, under the iOS 17 rotation coordinator,
    /// or when the orientation has not changed.
    func followInterfaceOrientation(_ orientation: UIInterfaceOrientation) {
        guard UIDevice.current.userInterfaceIdiom == .pad, !ProcessInfo.processInfo.isiOSAppOnMac,
              orientation != .unknown, orientation != interfaceOrientation else { return }
        interfaceOrientation = orientation
        guard rotationCoordinator == nil else { return }
        let video = CameraOrientation.videoOrientation(for: orientation)
        let preview = previewLayer?.connection
        // Both connections in one block on the capture queue, so the preview and the buffers never disagree.
        captureQueue.async { [weak self] in
            guard let self else { return }
            for connection in [preview, self.videoOutput.connection(with: .video)].compactMap({ $0 })
            where connection.isVideoOrientationSupported {
                connection.videoOrientation = video
            }
        }
        // Landmarks from the old orientation no longer line up with the picture.
        onHandsUpdate?(HandsState())
    }

    func rotateMacCamera() {
        guard isRunning, let key = rotationPreferenceKey else { return }
        let next = cameraRotation.next
        UserDefaults.standard.set(next.rawValue, forKey: key)
        applyRotation(next)
    }

    private func applyRotation(_ rotation: CameraImageRotation) {
        frameRotation.withLock { $0 = rotation }
        cameraRotation = rotation
        onHandsUpdate?(HandsState())
    }

    private func runCapture() {
        requestingCamera = true
        captureGeneration += 1
        let generation = captureGeneration
        captureQueue.async { [weak self] in
            guard let self else { return }
            self.captureSession.startRunning()
            let running = self.captureSession.isRunning
            DispatchQueue.main.async {
                guard self.captureGeneration == generation else { return }
                self.requestingCamera = false
                guard self.wantsCamera else { return }
                self.isRunning = running
                self.cameraIssue = running ? nil : .unavailable
            }
        }
    }

    func stopSession() {
        wantsCamera = false
        cameraIssue = nil
        captureGeneration += 1
        if AVCaptureDevice.authorizationStatus(for: .video) != .notDetermined {
            requestingCamera = false
        }
        captureQueue.async { [weak self] in self?.captureSession.stopRunning() }
        isRunning = false
    }

    @objc private func captureInterrupted(_ notification: Notification) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.wantsCamera else { return }
            let raw = notification.userInfo?[AVCaptureSessionInterruptionReasonKey] as? Int
            let reason = raw.flatMap(AVCaptureSession.InterruptionReason.init(rawValue:))
            self.cameraIssue = reason == .videoDeviceNotAvailableWithMultipleForegroundApps ? .multitasking : .interrupted
            self.onHandsUpdate?(HandsState())
        }
    }

    #if DEBUG
    func simulatePermissionDeniedForUITest() { reportBlockedCameraAccess(.permissionDenied) }
    #endif

    @objc private func captureRecovered(_ notification: Notification) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.wantsCamera else { return }
            self.cameraIssue = nil
        }
    }

    private func dist(_ a: HandLandmark, _ b: HandLandmark) -> Double {
        return sqrt(pow(a.x - b.x, 2) + pow(a.y - b.y, 2) + pow(a.z - b.z, 2))
    }

    private func processObservation(_ observation: VNHumanHandPoseObservation) -> HandData? {
        guard let allPoints = try? observation.recognizedPoints(.all) else { return nil }

        // Map Vision joint names to landmark array (21 points)
        let jointOrder: [VNHumanHandPoseObservation.JointName] = [
            .wrist,
            .thumbCMC, .thumbMP, .thumbIP, .thumbTip,
            .indexMCP, .indexPIP, .indexDIP, .indexTip,
            .middleMCP, .middlePIP, .middleDIP, .middleTip,
            .ringMCP, .ringPIP, .ringDIP, .ringTip,
            .littleMCP, .littlePIP, .littleDIP, .littleTip,
        ]

        var landmarks = [HandLandmark]()
        for joint in jointOrder {
            guard let point = allPoints[joint], point.confidence > 0.1 else {
                return nil
            }
            // Vision: origin bottom-left, y up. Flip y so top=0.
            // x stays as-is: the output and preview share the same mirroring.
            landmarks.append(HandLandmark(x: point.location.x, y: 1 - point.location.y, z: 0))
        }

        return HandTrackingManager.makeHandData(landmarks: landmarks,
                                                videoAspect: videoWidth / max(1, videoHeight))
    }

    /// Derive every gesture axis from 21 normalized landmarks (top-left origin).
    /// Shared by Vision tracking and the DEBUG demo driver so both feed the
    /// engine identical data. Differences between landmarks are scaled by the
    /// buffer's aspect (section 2.3) so a landscape buffer reads the same hand
    /// the same way; with the portrait 0.75 buffer both factors are 1.
    static func makeHandData(landmarks: [HandLandmark], videoAspect: CGFloat = 0.75) -> HandData {
        let aspect = videoAspect > 0 && videoAspect.isFinite ? Double(videoAspect) : 0.75
        let kx = max(1, aspect)
        let ky = min(1, 1 / aspect)
        func dist(_ a: HandLandmark, _ b: HandLandmark) -> Double {
            sqrt(pow((a.x - b.x) * kx, 2) + pow((a.y - b.y) * ky, 2) + pow(a.z - b.z, 2))
        }
        let wristX = landmarks[0].x
        let wristY = landmarks[0].y

        // Spread: thumb tip to pinky tip distance
        let sp = sqrt(pow((landmarks[4].x - landmarks[20].x) * kx, 2) + pow((landmarks[4].y - landmarks[20].y) * ky, 2))
        let spread = min(1, sp * 2.8)

        // Finger curls (1 = extended)
        let thumbCurl  = min(1, dist(landmarks[4],  landmarks[2])  * 4)
        let indexCurl  = min(1, dist(landmarks[8],  landmarks[5])  * 4)
        let middleCurl = min(1, dist(landmarks[12], landmarks[9])  * 4)
        let ringCurl   = min(1, dist(landmarks[16], landmarks[13]) * 4)
        let pinkyCurl  = min(1, dist(landmarks[20], landmarks[17]) * 4)

        // Pinch: thumb tip close to index tip
        let pinch = max(0, min(1, 1 - dist(landmarks[4], landmarks[8]) * 5))

        // Fist: average of inverted curls (clamped 0-1)
        let fist = max(0, min(1, 1 - (thumbCurl + indexCurl + middleCurl + ringCurl + pinkyCurl) / 5))

        // Rotation: atan2 from wrist to middle MCP
        let dx = (landmarks[9].x - landmarks[0].x) * kx
        let dy = (landmarks[9].y - landmarks[0].y) * ky
        let rotation = (atan2(dy, dx) / .pi + 1) / 2

        // Pinch point: midpoint of thumb tip (4) and index tip (8)
        let pinchPointX = (landmarks[4].x + landmarks[8].x) / 2
        let pinchPointY = (landmarks[4].y + landmarks[8].y) / 2

        return HandData(
            x: wristX, y: wristY, spread: spread,
            pinch: pinch, pinchX: pinchPointX, pinchY: pinchPointY,
            fist: fist, rotation: rotation,
            thumbCurl: thumbCurl, indexCurl: indexCurl, middleCurl: middleCurl,
            ringCurl: ringCurl, pinkyCurl: pinkyCurl,
            landmarks: landmarks
        )
    }
}

extension HandTrackingManager: AVCaptureVideoDataOutputSampleBufferDelegate {
    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }

        let rotation = frameRotation.withLock { $0 }
        let size = rotation.orientedSize(CGSize(width: CVPixelBufferGetWidth(pixelBuffer),
                                               height: CVPixelBufferGetHeight(pixelBuffer)))
        if size.width > 0 && size.height > 0 {
            videoWidth = size.width
            videoHeight = size.height
        }

        // Apply the same correction as the preview without copying the pixels.
        let handler = VNImageRequestHandler(cvPixelBuffer: pixelBuffer, orientation: rotation.visionOrientation)
        do {
            try handler.perform([handPoseRequest])
            reportedVisionError = false
        } catch {
            if !reportedVisionError {
                logger.error("Hand pose request failed: \(error.localizedDescription, privacy: .public)")
                reportedVisionError = true
            }
            onHandsUpdate?(HandsState())
            return
        }

        var state = HandsState()

        guard let results = handPoseRequest.results else {
            onHandsUpdate?(state)
            return
        }

        for observation in results {
            guard let handData = processObservation(observation) else { continue }

            // Some Mac cameras do not support mirroring at the connection.
            switch observation.chirality {
            case .left:
                if connection.isVideoMirrored { state.right = handData }
                else { state.left = handData }
            case .right:
                if connection.isVideoMirrored { state.left = handData }
                else { state.right = handData }
            case .unknown:
                break
            @unknown default:
                break
            }
        }

        onHandsUpdate?(state)
    }
}

// MARK: - Promo-video demo driver (DEBUG only)

#if DEBUG
/// Drives the real app with scripted hands so promo videos can be produced
/// without a camera (e.g. in the iOS Simulator).
///
/// Activated by the `HANDSTRUDEL_DEMO_SCRIPT` environment variable (pass it via
/// `SIMCTL_CHILD_HANDSTRUDEL_DEMO_SCRIPT=… xcrun simctl launch …`). The value
/// is a JSON file path — absolute, or relative to the app's Documents folder.
/// Produced by `promo/` in the repo root; see `promo/README.md`.
///
/// Script keyframes are in **screen space** (0…1, top-left origin) and give
/// the *pinch point* (midpoint of thumb + index tips) — exactly what the
/// chord/melody wheel reads. The driver converts to camera space (undoing the
/// aspect-fill crop) and synthesizes a 21-point hand around that point.
///
/// While running it also records the SoundFont engine's output to
/// `Documents/demo_out/audio.caf` and writes `meta.json` with the wall-clock
/// time the script started, so the pipeline can sync audio to screen video.
@MainActor
final class DemoDirector {
    struct Keyframe: Decodable {
        let t: Double
        let x: Double
        let y: Double
        let pinch: Double
        let visible: Bool?
    }

    struct Script: Decodable {
        let name: String?
        let duration: Double
        let startDelay: Double?
        let instrument: String?
        let key: String?
        let scale: String?
        /// Chord progression id; defaults to "free" (all 7 diatonic chords,
        /// zone index == scale degree), which the promo composer assumes.
        let progression: String?
        /// Tempo for the take; recorded in the exported sound setup.
        let bpm: Double?
        let left: [Keyframe]
        let right: [Keyframe]
    }

    static let shared: DemoDirector? = DemoDirector.load()

    let script: Script
    let outputDir: URL
    private weak var tracker: HandTrackingManager?
    private var displayLink: CADisplayLink?
    private var startHost: CFTimeInterval = 0
    private var finished = false

    /// The stage canvas in points, set by the engine with every stage layout (section 2.3). Scripted
    /// positions are canvas fractions; until the first layout the screen stands in for the canvas.
    var canvasSize: CGSize?

    /// Set by ContentView so the director can reach the audio engine.
    var onBeginCapture: ((URL) -> Void)?
    var onEndCapture: (() -> Void)?

    private init(script: Script, outputDir: URL) {
        self.script = script
        self.outputDir = outputDir
    }

    private static func load() -> DemoDirector? {
        guard let raw = ProcessInfo.processInfo.environment["HANDSTRUDEL_DEMO_SCRIPT"],
              !raw.isEmpty else { return nil }
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let url = raw.hasPrefix("/") ? URL(fileURLWithPath: raw) : docs.appendingPathComponent(raw)
        do {
            let data = try Data(contentsOf: url)
            let script = try JSONDecoder().decode(Script.self, from: data)
            let out = docs.appendingPathComponent("demo_out", isDirectory: true)
            try? FileManager.default.removeItem(at: out)
            try FileManager.default.createDirectory(at: out, withIntermediateDirectories: true)
            print("[demo] loaded script '\(script.name ?? url.lastPathComponent)' duration=\(script.duration)s")
            return DemoDirector(script: script, outputDir: out)
        } catch {
            print("[demo] failed to load \(url.path): \(error)")
            return nil
        }
    }

    func startHands(tracker: HandTrackingManager) {
        self.tracker = tracker
        let delay = script.startDelay ?? 2.0
        // Empty hands until the script starts so the engine settles.
        tracker.onHandsUpdate?(HandsState())
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            self?.begin()
        }
    }

    private func begin() {
        let audioURL = outputDir.appendingPathComponent("audio.caf")
        onBeginCapture?(audioURL)
        startHost = CACurrentMediaTime()
        let meta: [String: Any] = [
            "startEpoch": Date().timeIntervalSince1970,
            "duration": script.duration,
            "name": script.name ?? "",
        ]
        if let data = try? JSONSerialization.data(withJSONObject: meta, options: .prettyPrinted) {
            try? data.write(to: outputDir.appendingPathComponent("meta.json"))
        }
        let link = CADisplayLink(target: DemoLinkTarget { [weak self] in self?.tick() },
                                 selector: #selector(DemoLinkTarget.fire))
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 60, preferred: 60)
        link.add(to: .main, forMode: .common)
        displayLink = link
        print("[demo] started")
    }

    private func tick() {
        guard let tracker, !finished else { return }
        let t = CACurrentMediaTime() - startHost
        if t >= script.duration {
            finished = true
            displayLink?.invalidate()
            displayLink = nil
            tracker.onHandsUpdate?(HandsState())
            // Let release tails ring out before closing the file.
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
                self?.onEndCapture?()
                if let dir = self?.outputDir {
                    try? Data("done".utf8).write(to: dir.appendingPathComponent("done"))
                }
                print("[demo] finished")
            }
            return
        }
        let canvas = canvasSize.flatMap { $0.width > 0 && $0.height > 0 ? $0 : nil } ?? UIScreen.main.bounds.size
        let projection = StageProjection(videoSize: CGSize(width: tracker.videoWidth, height: tracker.videoHeight),
                                         canvasSize: canvas)
        var state = HandsState()
        state.left = hand(at: t, frames: script.left, isLeft: true, projection: projection)
        state.right = hand(at: t, frames: script.right, isLeft: false, projection: projection)
        tracker.onHandsUpdate?(state)
    }

    // MARK: Interpolation

    private struct Pose { var x: Double; var y: Double; var pinch: Double; var visible: Bool }

    private func pose(at t: Double, frames: [Keyframe]) -> Pose? {
        guard let first = frames.first else { return nil }
        if t <= first.t {
            return Pose(x: first.x, y: first.y, pinch: first.pinch, visible: first.visible ?? true)
        }
        for i in 0..<(frames.count - 1) {
            let a = frames[i], b = frames[i + 1]
            if t >= a.t && t < b.t {
                let u = (t - a.t) / max(1e-6, b.t - a.t)
                let s = u * u * (3 - 2 * u) // smoothstep
                return Pose(x: a.x + (b.x - a.x) * s,
                            y: a.y + (b.y - a.y) * s,
                            pinch: a.pinch + (b.pinch - a.pinch) * s,
                            visible: a.visible ?? true)
            }
        }
        let last = frames[frames.count - 1]
        return Pose(x: last.x, y: last.y, pinch: last.pinch, visible: last.visible ?? true)
    }

    // MARK: Synthetic hand

    /// Open-hand model, palm facing camera, fingers up, in camera-normalized
    /// units relative to the wrist. Thumb on +x (as a mirrored LEFT hand
    /// appears on screen); mirrored for the right hand.
    private static let model: [(Double, Double)] = [
        (0, 0),                                                          // wrist
        (0.035, -0.025), (0.065, -0.045), (0.088, -0.060), (0.100, -0.070), // thumb
        (0.025, -0.090), (0.028, -0.125), (0.030, -0.148), (0.031, -0.168), // index
        (0.000, -0.095), (0.000, -0.135), (0.000, -0.160), (0.000, -0.182), // middle
        (-0.022, -0.090), (-0.024, -0.125), (-0.026, -0.148), (-0.027, -0.165), // ring
        (-0.040, -0.078), (-0.047, -0.105), (-0.052, -0.122), (-0.055, -0.137), // pinky
    ]

    private func hand(at t: Double, frames: [Keyframe], isLeft: Bool, projection: StageProjection) -> HandData? {
        guard let p = pose(at: t, frames: frames), p.visible else { return nil }

        // Canvas to camera, undoing the aspect-fill crop in x (every iPhone) or y (a landscape iPad canvas).
        let camera = projection.camera(fromStage: CGPoint(x: p.x, y: p.y))
        let camX = Double(camera.x)
        let camY = Double(camera.y)

        let side: Double = isLeft ? 1 : -1
        let scale = 0.95
        let pinch = max(0, min(1, p.pinch))
        // Gentle idle motion so the skeleton feels alive.
        let wobble = 0.004
        let phase = isLeft ? 0.0 : 1.7
        let wx = sin(t * 2.1 + phase) * wobble
        let wy = cos(t * 1.7 + phase) * wobble

        var pts = Self.model.map { ($0.0 * side * scale, $0.1 * scale) }
        // Pinch: bring thumb tip and index tip together around their midpoint.
        let thumbOpen = pts[4], indexOpen = pts[8]
        let mid = ((thumbOpen.0 + indexOpen.0) / 2, (thumbOpen.1 + indexOpen.1) / 2)
        let k = 1 - pinch
        pts[4] = (mid.0 + (thumbOpen.0 - mid.0) * k, mid.1 + (thumbOpen.1 - mid.1) * k)
        pts[8] = (mid.0 + (indexOpen.0 - mid.0) * k, mid.1 + (indexOpen.1 - mid.1) * k)
        // Drag the joints behind the tips partway so the fingers curl.
        for (j, tip, amt) in [(3, 4, 0.55), (7, 8, 0.6), (6, 8, 0.3)] {
            let open = Self.model[j]
            let o = (open.0 * side * scale, open.1 * scale)
            let target = pts[tip]
            pts[j] = (o.0 + (target.0 - o.0) * amt * pinch * 0.5,
                      o.1 + (target.1 - o.1) * amt * pinch * 0.5)
        }
        // Anchor so the pinch point (thumb/index midpoint) lands on the target.
        let anchor = ((pts[4].0 + pts[8].0) / 2, (pts[4].1 + pts[8].1) / 2)
        let landmarks = pts.map {
            HandLandmark(x: camX + $0.0 - anchor.0 + wx, y: camY + $0.1 - anchor.1 + wy, z: 0)
        }
        return HandTrackingManager.makeHandData(landmarks: landmarks)
    }
}

private final class DemoLinkTarget: NSObject {
    let callback: () -> Void
    init(_ callback: @escaping () -> Void) { self.callback = callback }
    @objc func fire() { callback() }
}
#endif
